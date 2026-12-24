package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.cache.HazelcastCacheManager;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientNameBuilder;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.NearCacheProperties;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import io.github.javaquasar.hazelcast.toolkit.spring.actuator.HazelcastToolkitDiagnostics;
import io.github.javaquasar.hazelcast.toolkit.spring.cache.HazelcastJCacheManagerFactory;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.cache.jcache.JCacheCacheManager;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

import javax.cache.CacheManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Test-only explicit wiring. The context owns the clients it creates, never the loopback members. */
final class MultiClusterFixture implements AutoCloseable {
    private static final Set<String> IDS = Set.of("orders", "catalog");
    private record Listener(String id, Object bean) {}
    private final String run = UUID.randomUUID().toString();
    private final Map<String, HazelcastInstance> members = new HashMap<>();
    private final Map<String, Integer> ports = new HashMap<>();
    private final List<Listener> listeners = new ArrayList<>();
    private final Map<String, HazelcastInstance> borrowed = new HashMap<>();
    private final Map<String, CacheManager> suppliedManagers = new HashMap<>();
    final Map<String, DefaultListableBeanFactory> views = new HashMap<>();
    final Map<String, ClientConfig> configs = new HashMap<>();
    private GenericApplicationContext context;
    private final List<String> ids;
    private final Function<Config, HazelcastInstance> startMember;
    private boolean closed;

    MultiClusterFixture() {
        this(false);
    }

    MultiClusterFixture(boolean catalogFirst) {
        this(catalogFirst, Hazelcast::newHazelcastInstance);
    }

    MultiClusterFixture(boolean catalogFirst, Function<Config, HazelcastInstance> startMember) {
        ids = catalogFirst ? List.of("catalog", "orders") : List.of("orders", "catalog");
        this.startMember = startMember;
    }

    static void validate(List<String> ids, List<String> defaults, List<String> bases) {
        if (ids.size() != 2 || !Set.copyOf(ids).equals(IDS) ||
                defaults.size() != 1 || !IDS.contains(defaults.get(0)) ||
                bases.size() != 2 || bases.stream().map(base -> HazelcastClientNameBuilder.build(base, "shop"))
                        .distinct().count() != 2) {
            throw new IllegalArgumentException("Invalid client IDs, default or effective names");
        }
    }

    void listen(String id, Object listener) {
        listeners.add(new Listener(id, listener));
    }

    void borrow(String id, HazelcastInstance client, CacheManager manager) {
        if (!IDS.contains(id) || !member(id).getCluster().getLocalMember().getUuid().equals(
                client.getCluster().getMembers().iterator().next().getUuid()) ||
                (manager != null && (!(manager instanceof HazelcastCacheManager hz) ||
                        hz.getHazelcastInstance() != client))) {
            throw new IllegalArgumentException("Supplied resources do not match target");
        }
        borrowed.put(id, client);
        if (manager != null) suppliedManagers.put(id, manager);
    }

    HazelcastInstance member(String id) {
        if (!IDS.contains(id)) throw new IllegalArgumentException("Unknown client");
        int port;
        synchronized (members) {
            if (closed) throw new IllegalStateException("Fixture closed");
            if (members.containsKey(id)) return members.get(id);
            port = ports.getOrDefault(id, 0);
        }
        var config = new Config().setClusterName(id + "-" + run);
        config.setProperty("hazelcast.shutdownhook.enabled", "false");
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        config.setProperty("hazelcast.graceful.shutdown.max.wait", "3");
        config.setProperty("hazelcast.map.invalidation.batch.enabled", "false");
        var network = config.getNetworkConfig().setPort(port).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        // A timed-out startup may finish after close has taken its shutdown snapshot.
        var instance = startMember.apply(config);
        synchronized (members) {
            if (!closed && members.putIfAbsent(id, instance) == null) {
                ports.put(id, instance.getCluster().getLocalMember().getAddress().getPort());
                return instance;
            }
        }
        instance.shutdown();
        throw new IllegalStateException("Member start superseded or fixture closed");
    }

    void stop(String id) {
        HazelcastInstance instance;
        synchronized (members) {
            instance = members.get(id);
        }
        instance.shutdown();
        synchronized (members) {
            members.remove(id, instance);
        }
    }

    void restart(String id) {
        member(id);
    }

    HazelcastInstance createClient(String id) {
        var target = member(id);
        String cluster = target.getConfig().getClusterName();
        var properties = new HzToolkitProperties();
        properties.getClient().setReconnectMode(ReconnectMode.ASYNC);
        var retry = properties.getClient().getRetry();
        retry.setClusterConnectTimeoutMillis(30_000L);
        retry.setInitialBackoffMillis(id.equals("orders") ? 100 : 200);
        retry.setMaxBackoffMillis(500);
        properties.getNearCache().setEnabled(true);
        var maps = properties.getNearCache().getMaps();
        maps.put("shared-map", new NearCacheProperties.MapSettings());
        maps.put(id + "-only", new NearCacheProperties.MapSettings());

        HazelcastClientConfigCustomizer shared = config -> {
            config.setProperty("hazelcast.client.invocation.timeout.seconds", "5");
            config.getNetworkConfig().setConnectionTimeout(1_000);
            config.addLabel("shop");
        };
        HazelcastClientConfigCustomizer local = config -> {
            if (!config.getLabels().contains("shop")) throw new IllegalStateException("Missing shared customizer");
            config.addLabel(id);
            configs.put(id, config);
        };
        var factory = new HazelcastClientFactory(new ReflectionsClassScanner(), properties, List.of(shared, local));
        return factory.createClient(id + "-" + run, "shop", cluster,
                List.of("127.0.0.1:" + target.getCluster().getLocalMember().getAddress().getPort()), true, null);
    }

    AnnotationConfigApplicationContext open(String defaultId, Class<?>... configurations) {
        var app = new AnnotationConfigApplicationContext();
        configure(app, defaultId);
        if (configurations.length > 0) app.register(configurations);
        app.refresh();
        return app;
    }

    void configure(GenericApplicationContext app, String defaultId) {
        validate(ids, defaultId == null ? List.of() : List.of(defaultId),
                ids.stream().map(id -> id + "-" + run).toList());
        if (listeners.stream().anyMatch(l -> l.id != null && !IDS.contains(l.id))) {
            throw new IllegalArgumentException("Unbound listener target");
        }
        context = app;
        for (String id : ids) {
            // A restricted view over selected singletons, not a second application context.
            var view = new DefaultListableBeanFactory();
            views.put(id, view);
            for (var listener : listeners) {
                if (id.equals(listener.id == null ? defaultId : listener.id)) {
                    String name = id + "Listener" + view.getSingletonCount();
                    app.getBeanFactory().registerSingleton(name, listener.bean);
                    view.registerSingleton(name, listener.bean);
                }
            }
            app.registerBean(id, HazelcastInstance.class,
                    () -> borrowed.containsKey(id) ? borrowed.get(id) : createClient(id),
                    bean -> bean.setDestroyMethodName(borrowed.containsKey(id) ? "" : "shutdown"));
            app.registerBean(id + "JCache", CacheManager.class, () -> {
                var manager = suppliedManagers.get(id);
                return manager != null ? manager : HazelcastJCacheManagerFactory.create(client(id), Mode.CLIENT);
            }, bean -> {
                bean.setDependsOn(id);
                bean.setDestroyMethodName(suppliedManagers.containsKey(id) ? "" : "close");
            });
            app.registerBean(id + "Cache", JCacheCacheManager.class, () -> new JCacheCacheManager(manager(id)),
                    bean -> bean.setDependsOn(id + "JCache"));
            app.registerBean(id + "Registrar", HzListenersAutoRegistrar.class,
                    () -> new HzListenersAutoRegistrar(client(id), view), bean -> bean.setDependsOn(id + "Cache"));
            app.registerBean(id + "Diagnostics", HazelcastToolkitDiagnostics.class, () -> {
                view.registerSingleton("manager", manager(id));
                view.registerSingleton("registrar", app.getBean(id + "Registrar"));
                return new HazelcastToolkitDiagnostics(client(id), view, new HzToolkitProperties());
            }, bean -> {
                bean.setDependsOn(id + "Registrar");
                bean.setDestroyMethodName("close");
            });
        }
    }

    HazelcastInstance client(String id) {
        return context.getBean(id, HazelcastInstance.class);
    }

    CacheManager manager(String id) {
        return context.getBean(id + "JCache", CacheManager.class);
    }

    HazelcastToolkitDiagnostics diagnostics(String id) {
        return context.getBean(id + "Diagnostics", HazelcastToolkitDiagnostics.class);
    }

    boolean ready() {
        return IDS.stream().allMatch(id -> "UP".equals(diagnostics(id).read().get("status")));
    }

    @Override
    public void close() {
        List<HazelcastInstance> snapshot;
        synchronized (members) {
            if (closed) return;
            closed = true;
            snapshot = List.copyOf(members.values());
        }
        try {
            if (context != null && context.isActive()) {
                assertTimeoutPreemptively(Duration.ofSeconds(10), context::close);
            }
        } finally {
            assertAll(snapshot.stream().map(member ->
                    () -> assertTimeoutPreemptively(Duration.ofSeconds(10), member::shutdown)));
        }
    }
}
