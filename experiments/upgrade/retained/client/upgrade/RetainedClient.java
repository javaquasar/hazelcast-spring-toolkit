package upgrade;

import com.hazelcast.cache.HazelcastCacheManager;
import com.hazelcast.cache.ICache;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.cache.impl.HazelcastClientCachingProvider;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.client.impl.clientside.HazelcastClientProxy;
import com.hazelcast.config.InMemoryFormat;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.cache.jcache.JCacheCacheManager;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import upgrade.model.RetainedSerializer;
import upgrade.model.RetainedValue;

import javax.cache.Cache;
import javax.cache.CacheManager;
import javax.cache.configuration.CompleteConfiguration;
import javax.cache.configuration.MutableConfiguration;
import javax.cache.expiry.EternalExpiryPolicy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

public final class RetainedClient {
    private RetainedClient() {
    }

    public static void main(String[] args) throws Exception {
        check(Runtime.version().feature() == 17, "Expected Java 17");
        if (args.length != 10 || !args[0].matches("[234]") || !args[3].matches("baseline|candidate|rollback")
                || !args[4].matches("[0-9a-f]{32}") || !args[5].matches("[0-9a-f]{64}")
                || !args[9].matches("true|false")) {
            throw new IllegalArgumentException("Invalid retained client arguments");
        }
        String boot = args[0];
        String run = token(args[1]);
        String phase = args[3];
        String sequence = args[4];
        String challenge = args[5];
        String cluster = token(args[6]);
        int port = Integer.parseInt(args[7]);
        check(port >= 1 && port <= 65535, "Invalid member port");
        UUID member = UUID.fromString(args[8]);
        boolean control = Boolean.parseBoolean(args[9]);
        boolean baseline = phase.equals("baseline");
        boolean candidate = phase.equals("candidate");
        boolean missingB = control && phase.equals("rollback");
        String baselineWriter = baseline ? run : token(System.getProperty("writer.baseline"));
        String candidateWriter = candidate ? run : baseline ? null : token(System.getProperty("writer.candidate"));
        check(baseline || !run.equals(baselineWriter), "Reused baseline run");
        check(candidateWriter == null || (!baselineWriter.equals(candidateWriter)
                && (candidate || !run.equals(candidateWriter))), "Reused candidate run");

        var evidence = new TreeMap<>(Origins.verify(args[0], "upgrade.RetainedClient"));
        String cacheName = "retained-" + sequence;
        String dataKey = "data-" + sequence;
        String controlKey = "control-" + sequence;
        var a = RetainedValue.expected(sequence, challenge, baselineWriter, "A");
        var b = baseline ? null : RetainedValue.expected(sequence, challenge, candidateWriter, "B");
        var c = RetainedValue.expected(sequence, challenge, baselineWriter, "C");
        var operations = new Operations(evidence);

        String address = "127.0.0.1:" + port;
        HazelcastInstance client;
        CacheManager manager;
        Cache<Object, Object> raw;
        UUID clientId;
        try (var context = new AnnotationConfigApplicationContext()) {
            configure(context, boot, cluster, address, "jcache");
            context.refresh();

            var settings = context.getBean(HzToolkitProperties.class);
            check(settings.getInstance().getMode().name().equals("CLIENT"), "Unexpected instance mode");
            check(settings.getSpringCache().getMode().name().equals("JCACHE"), "Unexpected Spring Cache mode");
            client = onlyBean(context, HazelcastInstance.class);
            manager = onlyBean(context, CacheManager.class);
            var springManager = onlyBean(context, org.springframework.cache.CacheManager.class);
            check(manager instanceof HazelcastCacheManager hz && hz.getHazelcastInstance() == client,
                    "Raw manager does not own the starter client");
            check(manager.getCachingProvider().getClass() == HazelcastClientCachingProvider.class,
                    "Unexpected raw cache provider");
            check(springManager instanceof JCacheCacheManager jcache && jcache.getCacheManager() == manager,
                    "Spring does not delegate to the raw manager");
            check(client instanceof HazelcastClientProxy, "Expected a Hazelcast client proxy");
            var config = ((HazelcastClientProxy) client).getClientConfig();
            check(config.getClusterName().equals(cluster) && config.getNetworkConfig().getAddresses().equals(List.of(address))
                            && !config.getNetworkConfig().getAutoDetectionConfig().isEnabled()
                            && config.getNearCacheConfigMap().isEmpty()
                            && config.getConnectionStrategyConfig().getReconnectMode() == ReconnectMode.OFF,
                    "Unexpected client address, Near Cache or reconnect mode");
            clientId = verifyClient(client, member, port);

            raw = manager.getCache(cacheName);
            if (baseline) {
                check(raw == null, "Retained cache already exists");
                raw = manager.createCache(cacheName, new MutableConfiguration<>()
                        .setReadThrough(false).setWriteThrough(false).setStoreByValue(true).setStatisticsEnabled(true)
                        .setExpiryPolicyFactory(EternalExpiryPolicy.factoryOf()));
            }
            check(raw != null && !raw.isClosed() && raw.getCacheManager() == manager,
                    "Missing retained cache or wrong owner");
            verifyCacheConfiguration(raw);
            var spring = springManager.getCache(cacheName);
            check(spring != null && spring.getNativeCache() == raw && spring.getName().equals(cacheName),
                    "Spring and raw JCache use different native caches");

            Cache<Object, Object> cache = raw;
            if (baseline) {
                operations.read("raw.get:data", () -> cache.get(dataKey), null);
                operations.read("raw.get:control", () -> cache.get(controlKey), null);
                operations.write("raw.put:data", () -> cache.put(dataKey, a), a);
                operations.write("raw.put:control", () -> cache.put(controlKey, c), c);
                operations.read("spring.get:data", () -> springValue(spring, dataKey), a);
                operations.read("spring.get:control", () -> springValue(spring, controlKey), c);
            } else {
                RetainedValue data = candidate ? a : missingB ? null : b;
                operations.read("raw.get:data", () -> cache.get(dataKey), data);
                operations.read("raw.get:control", () -> cache.get(controlKey), c);
                operations.read("spring.get:data", () -> springValue(spring, dataKey), data);
                operations.read("spring.get:control", () -> springValue(spring, controlKey), c);
                if (candidate) {
                    operations.write("spring.put:data", () -> spring.put(dataKey, b), b);
                    operations.read("raw.get:data", () -> cache.get(dataKey), b);
                }
            }
            check(manager.getCache(cacheName) == raw && springManager.getCache(cacheName) == spring
                            && spring.getNativeCache() == raw && !raw.isClosed(), "Retained cache changed");
            check(onlyBean(context, CacheManager.class) == manager
                            && onlyBean(context, org.springframework.cache.CacheManager.class) == springManager,
                    "Cache manager changed");
            check(clientId.equals(verifyClient(client, member, port)), "Client identity changed");
            evidence.put("provider", manager.getCachingProvider().getClass().getName());
        }
        check(manager.isClosed() && raw.isClosed() && !client.getLifecycleService().isRunning()
                        && HazelcastClient.getAllHazelcastClients().isEmpty(), "Client or cache manager leaked");

        if (candidate && !control) {
            rejectInvalidMigration(boot, cluster, address);
            evidence.put("failedMigration", "invalid-cache-mode:rejected:closed");
        }
        evidence.put("boot", boot);
        evidence.put("run", run);
        evidence.put("phase", phase);
        evidence.put("sequence", sequence);
        evidence.put("challenge", challenge);
        evidence.put("java", System.getProperty("java.version"));
        evidence.put("control", Boolean.toString(control));
        evidence.put("cluster", cluster);
        evidence.put("port", Integer.toString(port));
        evidence.put("member", member.toString());
        evidence.put("client", clientId.toString());
        evidence.put("pid", Long.toString(ProcessHandle.current().pid()));
        evidence.put("cache", cacheName);
        evidence.put("dataKey", dataKey);
        evidence.put("controlKey", controlKey);
        evidence.put("mode", "client");
        evidence.put("springMode", "jcache");
        evidence.put("jcacheOwner", "client");
        evidence.put("cacheSharing", "raw-spring");
        evidence.put("shutdown", "verified");
        evidence.put("result", missingB ? "missing-B" : "ok");
        evidence.put("ops", String.join(",", operations.order));
        try (var writer = Files.newBufferedWriter(Path.of(args[2]), StandardCharsets.UTF_8)) {
            for (var entry : evidence.entrySet()) {
                writer.write(entry.getKey() + "=" + entry.getValue());
                writer.newLine();
            }
        }
    }

    private static final String MODE = "hazelcast.toolkit.spring-cache.mode";

    private static void configure(AnnotationConfigApplicationContext context, String boot, String cluster,
                                  String address, String mode) throws ClassNotFoundException {
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("retained", Map.of(
                "hazelcast.toolkit.instance.mode", "client", MODE, mode,
                "hazelcast.toolkit.compact.base-package", "upgrade.model",
                "hazelcast.client.cluster-name", cluster,
                "hazelcast.client.network.cluster-members[0]", address,
                "hazelcast.client.network.smart-routing", "false")));
        String starter = "io.github.javaquasar.hazelcast.toolkit.springboot" + boot + ".config.";
        context.register(Fixture.class, Class.forName(starter + "HazelcastToolkitAutoConfiguration"),
                Class.forName(starter + "HazelcastJCacheAutoConfiguration"));
    }

    private static void rejectInvalidMigration(String boot, String cluster, String address)
            throws ClassNotFoundException {
        var context = new AnnotationConfigApplicationContext();
        try (context) {
            configure(context, boot, cluster, address, "invalid-migration-mode");
            try {
                context.refresh();
                throw new AssertionError("Invalid cache mode was accepted");
            } catch (RuntimeException failure) {
                Throwable cause = failure;
                while (cause != null && !(cause instanceof BindException)) cause = cause.getCause();
                if (!(cause instanceof BindException bind) || !MODE.equals(bind.getName().toString())
                        || bind.getProperty() == null || !"invalid-migration-mode".equals(bind.getProperty().getValue())) {
                    throw failure;
                }
            }
        }
        check(!context.isActive() && HazelcastClient.getAllHazelcastClients().isEmpty()
                && Hazelcast.getAllHazelcastInstances().isEmpty(), "Failed migration leaked resources");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties
    static class Fixture {
        @Bean
        HazelcastClientConfigCustomizer retainedClientConfig() {
            return config -> {
                config.getNetworkConfig().getAutoDetectionConfig().setEnabled(false);
                config.getConnectionStrategyConfig().setReconnectMode(ReconnectMode.OFF);
                config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
                config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
            };
        }
    }

    private static <T> T onlyBean(AnnotationConfigApplicationContext context, Class<T> type) {
        var beans = context.getBeansOfType(type);
        check(beans.size() == 1, "Expected one bean of type " + type.getName());
        return beans.values().iterator().next();
    }

    private static UUID verifyClient(HazelcastInstance client, UUID member, int port) {
        check(client.getLifecycleService().isRunning() && Hazelcast.getAllHazelcastInstances().isEmpty()
                        && HazelcastClient.getAllHazelcastClients().size() == 1,
                "Expected exactly one running local client and no local member");
        var members = client.getCluster().getMembers();
        check(members.size() == 1, "Expected singleton cluster");
        var actual = members.iterator().next();
        check(member.equals(actual.getUuid()) && !actual.isLiteMember()
                        && actual.getAddress().getHost().equals("127.0.0.1") && actual.getAddress().getPort() == port,
                "Unexpected cluster member");
        UUID id = client.getLocalEndpoint().getUuid();
        check(id != null && !id.equals(member), "Invalid client identity");
        return id;
    }

    private static void verifyCacheConfiguration(Cache<Object, Object> raw) {
        var config = raw.getConfiguration(CompleteConfiguration.class);
        check(raw instanceof ICache<?, ?> && config.isStoreByValue() && !config.isReadThrough()
                        && !config.isWriteThrough() && config.getCacheLoaderFactory() == null
                        && config.getCacheWriterFactory() == null
                        && config.getExpiryPolicyFactory().create() instanceof EternalExpiryPolicy,
                "Unexpected retained cache configuration");
        var hazelcast = raw.getConfiguration(com.hazelcast.config.CacheConfig.class);
        check(hazelcast.getInMemoryFormat() == InMemoryFormat.BINARY, "Expected binary storage");
    }

    private static Object springValue(org.springframework.cache.Cache spring, String key) {
        var wrapper = spring.get(key);
        if (wrapper == null) return null;
        Object value = wrapper.get();
        check(value != null, "Unexpected cached Spring null");
        return value;
    }

    private static String token(String value) {
        if (value == null || !value.matches("[A-Za-z0-9._-]{1,128}")) {
            throw new IllegalArgumentException("Invalid retained identity token");
        }
        return value;
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static final class Operations {
        private final Map<String, String> evidence;
        private final List<String> order = new ArrayList<>();

        Operations(Map<String, String> evidence) {
            this.evidence = evidence;
        }

        void read(String name, Supplier<Object> get, RetainedValue expected) throws Exception {
            int beforeReads = RetainedSerializer.reads();
            int beforeWrites = RetainedSerializer.writes();
            Object value = get.get();
            int reads = RetainedSerializer.reads() - beforeReads;
            int writes = RetainedSerializer.writes() - beforeWrites;
            if (expected == null) {
                check(value == null && reads == 0 && writes == 0, "Expected miss: " + name);
                observe(name, "absent", reads, writes);
            } else {
                check(value instanceof RetainedValue actual && expected.sameFields(actual),
                        "Missing or wrong retained value: " + name);
                check(reads > 0 && writes == 0, "Expected explicit Compact reader: " + name);
                observe(name, ((RetainedValue) value).digest(), reads, writes);
            }
        }

        void write(String name, Runnable put, RetainedValue value) throws Exception {
            int beforeReads = RetainedSerializer.reads();
            int beforeWrites = RetainedSerializer.writes();
            put.run();
            int reads = RetainedSerializer.reads() - beforeReads;
            int writes = RetainedSerializer.writes() - beforeWrites;
            check(reads == 0 && writes > 0, "Expected explicit Compact writer: " + name);
            observe(name, value.digest(), reads, writes);
        }

        private void observe(String name, String digest, int reads, int writes) {
            order.add(name);
            String op = "op." + order.size();
            evidence.put(op, digest);
            evidence.put(op + ".reads", Integer.toString(reads));
            evidence.put(op + ".writes", Integer.toString(writes));
        }
    }
}
