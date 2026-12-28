package smoke;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.HazelcastClientOfflineException;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.config.Config;
import com.hazelcast.config.NearCacheConfig;
import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.EntryAddedListener;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastIMapNearCacheMetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.HazelcastClientRegistry;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings.Binding;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.cache.CacheManager;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.util.ClassUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static smoke.StarterProbe.require;
import static smoke.StarterProbe.verifyOrigin;

public final class PairProbe {
    private static final String STARTER = "hazelcast-toolkit-spring-boot3";
    private static final String MAP = "shared-map";
    private static final String KEY = "shared-key";
    private static final String TOPIC = "shared-topic";
    private static final String PREFIX = "hazelcast.toolkit.near.cache.";

    // Keep optional types out of the API-free compilation and class loading path.
    interface Caches extends AutoCloseable {
        default void configure(SpringApplication app, List<Side> sides) throws Exception {}
        default void verify(ConfigurableApplicationContext context, List<Side> sides) {}
        default void borrowed(String key, List<Side> sides) {}
        default void close() {}
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 3 && args[0].equals("3") && args[1].matches("[^\\s\\p{Cntrl}]+")
                        && args[2].matches("pair-(free|api|adapter)"),
                "Usage: smoke.PairProbe 3 <nonce> <pair-free|pair-api|pair-adapter>");
        String mode = args[2];
        boolean free = mode.equals("pair-free");
        var loader = PairProbe.class.getClassLoader();
        require(ClassUtils.isPresent("javax.cache.CacheManager", loader) == !free
                        && ClassUtils.isPresent("org.springframework.cache.jcache.JCacheCacheManager", loader)
                        == mode.equals("pair-adapter"), "Wrong cache graph for " + mode);
        verifyOrigin(STARTER, MultiClientBindings.class, Binding.class, HazelcastClientRegistry.class);
        verifyOrigin("spring-boot", SpringApplication.class);
        verifyOrigin("hazelcast", HazelcastInstance.class, HazelcastClient.class);
        verifyOrigin("hazelcast-toolkit-core", HzIMapListener.class, HzTopicListener.class);
        verifyOrigin("micrometer-core", SimpleMeterRegistry.class, MeterBinder.class, FunctionCounter.class);
        verifyOrigin("hazelcast-toolkit-metrics-spring", HazelcastIMapNearCacheMetricsBinder.class);

        String proof;
        try (var orders = new Side("orders"); var catalog = new Side("catalog"); var caches = caches(mode)) {
            var sides = List.of(orders, catalog);
            for (var side : sides) side.connect(args[1]);
            var app = new SpringApplication(StarterProbe.Application.class);
            app.setBannerMode(Banner.Mode.OFF);
            app.setWebApplicationType(WebApplicationType.NONE);
            app.setLogStartupInfo(false);
            var bindings = new MultiClientBindings("catalog", List.of(
                    new Binding("orders", "hazelcastInstance", free ? null : "ordersJCache", List.of("ordersListener")),
                    new Binding("catalog", "catalogHz", free ? null : "catalogJCache", List.of())));
            app.addInitializers(context -> {
                var beans = (GenericApplicationContext) context;
                beans.registerBean("bindings", MultiClientBindings.class, () -> bindings);
                beans.registerBean("hazelcastInstance", HazelcastInstance.class, () -> orders.client,
                        bean -> bean.setDestroyMethodName(""));
                beans.registerBean("catalogHz", HazelcastInstance.class, () -> catalog.client,
                        bean -> bean.setDestroyMethodName(""));
                beans.registerBean("ordersListener", MessageListener.class,
                        () -> (MessageListener<?>) new ProxyFactory(orders.listener).getProxy());
                beans.registerBean("defaultListener", Listener.class, () -> catalog.listener);
                beans.registerBean("sharedRegistry", SimpleMeterRegistry.class, () -> new SimpleMeterRegistry());
            });
            caches.configure(app, sides);
            try (var context = app.run("--hazelcast.toolkit.multi-client.enabled=true",
                    "--hazelcast.toolkit.metrics.enabled=true", "--hazelcast.toolkit.metrics.near-cache-include[0]=" + MAP,
                    "--management.metrics.use-global-registry=false", "--logging.level.root=OFF")) {
                var routes = context.getBean(HazelcastClientRegistry.class);
                require(context.getBeansOfType(HazelcastInstance.class).size() == 2, "Unexpected Hazelcast instances");
                require(context.getBeansOfType(CacheManager.class).size() == (mode.equals("pair-adapter") ? 2 : 0),
                        "Unexpected Spring cache managers");
                var meters = context.getBean(MeterRegistry.class);
                require(context.getBeansOfType(MeterRegistry.class).size() == 1
                        && meters == context.getBean("sharedRegistry"), "Expected one shared registry");
                var binder = context.getBean("multiClientNearCacheMetrics", MeterBinder.class);
                verifyOrigin(STARTER, binder.getClass());
                // This minimal Maven application has no Actuator registry post-processor.
                binder.bindTo(meters);
                connected(routes, sides);
                caches.verify(context, sides);
                caches.borrowed("initial", sides);
                var initial = publish(sides, sides, sides);
                for (var side : sides) require(side.value.equals(side.memberMap().get(KEY)), "Wrong initial map value");
                orders.map.put(KEY, "updated");
                require("updated".equals(orders.memberMap().get(KEY)) && orders.map.evict(KEY)
                                && orders.memberMap().get(KEY) == null && catalog.value.equals(catalog.memberMap().get(KEY)),
                        "Update or eviction crossed clusters");
                orders.map.put(KEY, orders.value);
                String hits = measure(meters, orders, catalog);
                int outages = 0;
                if (free) {
                    for (var lost : sides) {
                        outage(routes, sides, lost, lost == orders ? catalog : orders);
                        measure(meters, orders, catalog);
                        outages++;
                    }
                }
                routes.detach("orders");
                require(!routes.ready() && "DOWN".equals(routes.status("orders")) && catalog.up(routes),
                        "Detach changed the peer or left orders ready");
                int detached = inventory(meters, catalog);
                publish(sides, sides, List.of(catalog));
                caches.borrowed("detached", sides);
                routes.close();
                routes.close();
                publish(sides, sides, List.of());
                int closed = inventory(meters);
                initial.forEach(Delivery::check);
                proof = hits + " " + initial.get(0).count() + " " + initial.get(1).count()
                        + " " + outages + " " + detached + " " + closed;
            }
            caches.borrowed("closed", sides);
            for (var side : sides) side.map.put("closed", side.id);
            for (var side : sides) require(side.id.equals(side.memberMap().get("closed")), "Borrowed client closed");
        }
        System.out.println("PAIR_OK 3 " + args[1] + " " + mode + " " + proof);
    }

    private static Caches caches(String mode) throws ReflectiveOperationException {
        if (mode.equals("pair-free")) return new Caches() {};
        String helper = mode.equals("pair-api") ? "smoke.PairManagers" : "smoke.PairCache";
        return Class.forName(helper).asSubclass(Caches.class).getDeclaredConstructor().newInstance();
    }

    private static void connected(HazelcastClientRegistry routes, List<Side> sides) throws InterruptedException {
        await("both original clients ready", () -> routes.ready() && sides.stream().allMatch(side -> side.up(routes)));
    }

    private static void outage(HazelcastClientRegistry routes, List<Side> sides, Side lost, Side peer)
            throws InterruptedException {
        var original = lost.member.getCluster().getLocalMember();
        lost.member.shutdown();
        await(lost.id + " down", () -> !routes.ready() && "DOWN".equals(routes.status(lost.id)) && peer.up(routes));
        require(routes.client(lost.id) == lost.client, "Offline client replaced");
        String marker = "offline-" + lost.id;
        long start = System.nanoTime();
        try {
            lost.map.put(marker, lost.id);
            throw new IllegalStateException("Offline write succeeded");
        } catch (HazelcastClientOfflineException expected) {
            require(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5), "Offline invocation exceeded 5s");
        }
        publish(sides, List.of(peer), List.of(peer));
        require(!routes.ready() && "DOWN".equals(routes.status(lost.id)) && peer.up(routes)
                && peer.memberMap().get(marker) == null, "Offline route failed over");
        lost.start(original.getAddress().getPort());
        var replacement = lost.member.getCluster().getLocalMember();
        require(original.getAddress().equals(replacement.getAddress()) && !original.getUuid().equals(replacement.getUuid()),
                "Expected replacement member on original address");
        lost.value = lost.id + "-replacement";
        lost.memberMap().put(KEY, lost.value);
        connected(routes, sides);
        lost.read();
        require(lost.memberMap().get(marker) == null && peer.memberMap().get(marker) == null, "Offline write replayed");

        // Listener restoration may trail readiness. Retry only a separate, unmeasured token.
        String probe = "probe-" + lost.id;
        await(lost.id + " listeners restored", () -> {
            if (lost.listener.maps.contains(probe) && lost.listener.topics.contains(probe)) return true;
            lost.memberMap().put(UUID.randomUUID().toString(), probe);
            lost.member.getTopic(TOPIC).publish(probe);
            return false;
        });
        publish(sides, sides, sides);
    }

    private static String measure(MeterRegistry meters, Side orders, Side catalog) throws InterruptedException {
        inventory(meters, orders, catalog);
        for (var side : List.of(orders, catalog)) {
            long cold = side.localHits();
            await(side.id + " warm", () -> {
                side.read();
                return side.localHits() > cold;
            });
        }
        long ob = orders.hits(meters);
        long cb = catalog.hits(meters);
        for (int i = 0; i < 3; i++) orders.read();
        long oa = orders.hits(meters);
        require(oa - ob == 3 && catalog.hits(meters) == cb, "Wrong orders delta or catalog drift");
        for (int i = 0; i < 7; i++) catalog.read();
        long ca = catalog.hits(meters);
        require(ca - cb == 7 && orders.hits(meters) == oa, "Wrong catalog delta or orders drift");
        return ob + " " + oa + " " + cb + " " + ca;
    }

    private static int inventory(MeterRegistry meters, Side... sides) {
        int count = (int) meters.getMeters().stream().filter(m -> m.getId().getName().startsWith(PREFIX)).count();
        require(count == 8 * sides.length, "Unexpected Near Cache inventory: " + count);
        for (var side : sides) {
            var tags = Tags.of("client", side.id, "cache", MAP, "kind", "imap");
            for (String name : List.of("enabled", "owned.entries", "owned.entry.memory.bytes")) {
                var gauge = meters.get(PREFIX + name).tags(tags).gauge();
                require(gauge.getId().getTags().size() == 3, "Unexpected tags: " + gauge.getId());
            }
            for (String name : List.of("hits", "misses", "invalidations", "evictions", "expirations")) {
                var counter = meters.get(PREFIX + name).tags(tags).functionCounter();
                require(counter.getId().getTags().size() == 3, "Unexpected tags: " + counter.getId());
                if (name.equals("hits")) {
                    require(side.counter == null || side.counter == counter, "Replaced hit counter for " + side.id);
                    side.counter = counter;
                }
            }
        }
        return count;
    }

    private static List<Delivery> publish(List<Side> sides, List<Side> sources, List<Side> active)
            throws InterruptedException {
        var deliveries = new ArrayList<Delivery>();
        for (var side : sources) {
            String token = side.id + "-" + UUID.randomUUID();
            side.map.put(token, token);
            require(token.equals(side.map.get(token)) && token.equals(side.memberMap().get(token)), "Wrong map route");
            side.client.getTopic(TOPIC).publish(token);
            deliveries.add(new Delivery(side, token, active.contains(side), sides));
        }
        for (var delivery : deliveries) {
            if (delivery.active) await(delivery.token, () -> delivery.count() > 0
                    && delivery.source.listener.maps.contains(delivery.token));
        }
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
        do {
            deliveries.forEach(Delivery::check);
            Thread.sleep(25);
        } while (System.nanoTime() < until);
        deliveries.forEach(Delivery::check);
        return deliveries;
    }

    private record Delivery(Side source, String token, boolean active, List<Side> sides) {
        int count() {
            return Collections.frequency(source.listener.topics, token);
        }

        void check() {
            for (var side : sides) {
                int expected = active && side == source ? 1 : 0;
                require(Collections.frequency(side.listener.maps, token) == expected
                        && Collections.frequency(side.listener.topics, token) == expected,
                        "Wrong map/topic delivery for " + token + " on " + side.id);
            }
        }
    }

    @HzIMapListener(map = MAP)
    @HzTopicListener(topic = TOPIC)
    static final class Listener implements EntryAddedListener<String, String>, MessageListener<String> {
        final List<String> maps = new CopyOnWriteArrayList<>();
        final List<String> topics = new CopyOnWriteArrayList<>();

        public void entryAdded(EntryEvent<String, String> event) { maps.add(event.getValue()); }
        public void onMessage(Message<String> message) { topics.add(message.getMessageObject()); }
    }

    private static void await(String description, BooleanSupplier observed) throws InterruptedException {
        long start = System.nanoTime();
        while (!observed.getAsBoolean()) {
            require(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(20), "Timed out: " + description);
            Thread.sleep(50);
        }
    }

    static final class Side implements AutoCloseable {
        final String id;
        final Listener listener = new Listener();
        String cluster;
        String value;
        HazelcastInstance member;
        HazelcastInstance client;
        IMap<String, String> map;
        FunctionCounter counter;

        Side(String id) { this.id = id; }

        void start(int port) {
            var config = new Config().setClusterName(cluster);
            config.setProperty("hazelcast.logging.type", "none");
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
            member = Hazelcast.newHazelcastInstance(config);
        }

        void connect(String nonce) {
            cluster = "pair-" + nonce + "-" + id;
            start(0);
            var config = new ClientConfig().setClusterName(cluster);
            config.setProperty("hazelcast.logging.type", "none");
            config.setProperty("hazelcast.client.invocation.timeout.seconds", "5");
            config.getNetworkConfig().setConnectionTimeout(1000)
                    .addAddress("127.0.0.1:" + member.getCluster().getLocalMember().getAddress().getPort());
            config.getConnectionStrategyConfig().setReconnectMode(ReconnectMode.ASYNC);
            var retry = config.getConnectionStrategyConfig().getConnectionRetryConfig();
            retry.setInitialBackoffMillis(100);
            retry.setMaxBackoffMillis(500);
            retry.setClusterConnectTimeoutMillis(10_000);
            config.addNearCacheConfig(new NearCacheConfig().setName(MAP));
            client = HazelcastClient.newHazelcastClient(config);
            map = client.getMap(MAP);
            value = id + "-original";
            map.put(KEY, value);
        }

        IMap<String, String> memberMap() { return member.getMap(MAP); }

        boolean up(HazelcastClientRegistry routes) {
            var members = client.getCluster().getMembers();
            var clients = member.getClientService().getConnectedClients();
            return routes.client(id) == client && "UP".equals(routes.status(id))
                    && members.size() == 1 && clients.size() == 1
                    && members.iterator().next().getUuid().equals(member.getCluster().getLocalMember().getUuid())
                    && clients.iterator().next().getUuid().equals(client.getLocalEndpoint().getUuid());
        }

        void read() { require(value.equals(map.get(KEY)), "Stale or misrouted value on " + id); }

        long localHits() { return map.getLocalMapStats().getNearCacheStats().getHits(); }

        long hits(MeterRegistry meters) {
            long raw = localHits();
            require(counter == meters.get(PREFIX + "hits").tag("client", id).functionCounter()
                    && counter.count() == raw, "Wrong hit counter on " + id);
            return raw;
        }

        public void close() {
            try {
                if (client != null) client.shutdown();
            } finally {
                if (member != null) member.shutdown();
            }
        }
    }
}
