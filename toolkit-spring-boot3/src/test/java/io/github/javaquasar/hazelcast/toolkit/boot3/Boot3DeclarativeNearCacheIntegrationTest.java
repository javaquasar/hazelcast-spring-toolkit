package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.cache.ICache;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.config.MapConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.nearcache.NearCacheStats;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastJCacheAutoConfiguration;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.cache.CacheManager;
import javax.cache.configuration.MutableConfiguration;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class Boot3DeclarativeNearCacheIntegrationTest {

    private static final String INVALIDATION_MAP = "near-cache-invalidation";
    private static final String TTL_MAP = "near-cache-ttl";
    private static final String IDLE_MAP = "near-cache-idle";
    private static final String LOCAL_ONLY_MAP = "near-cache-local-only";
    private static final List<String> POLICY_MAPS = List.of("policy-lfu", "policy-none", "policy-random");
    private static final String KEY = "key";
    private static final String ACTIVE_KEY = "active";
    private static final String ORIGINAL = "original";
    private static final String UPDATED = "updated";

    @Test
    void defaultClientAppliesDeclarativeNearCacheSettings() {
        String clusterName = "boot3-declarative-near-cache-" + UUID.randomUUID();
        HazelcastInstance member = startMember(clusterName);
        try {
            int port = member.getCluster().getLocalMember().getAddress().getPort();
            String address = "127.0.0.1:" + port;
            ClientConfig writerConfig = new ClientConfig().setClusterName(clusterName);
            writerConfig.getNetworkConfig().addAddress(address);
            writerConfig.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
            HazelcastInstance writer = HazelcastClient.newHazelcastClient(writerConfig);
            try {
                IMap<String, String> writerMap = writer.getMap(INVALIDATION_MAP);
                writerMap.put(KEY, ORIGINAL);
                writer.getMap(TTL_MAP).put(KEY, ORIGINAL);
                writer.getMap(IDLE_MAP).put(KEY, ORIGINAL);
                writer.getMap(IDLE_MAP).put(ACTIVE_KEY, ORIGINAL);
                IMap<String, String> uncachedMap = writer.getMap(LOCAL_ONLY_MAP);
                uncachedMap.put(KEY, ORIGINAL);
                // Seed before the reader subscribes: a late invalidation can evict the first read.
                for (String name : POLICY_MAPS) {
                    writer.getMap(name).put(KEY, ORIGINAL);
                }

                contextRunner(clusterName, address).run(context -> {
                    assertThat(context).hasSingleBean(HazelcastInstance.class);
                    HazelcastInstance reader = context.getBean(HazelcastInstance.class);
                    SimpleMeterRegistry registry = context.getBean(SimpleMeterRegistry.class);
                    context.getBean(HazelcastNearCacheMetricsBinder.class).bindTo(registry);

                    assertHitsAndInvalidation(reader.getMap(INVALIDATION_MAP), writerMap, registry);
                    assertTtlExpiration(reader.getMap(TTL_MAP), writer.getMap(TTL_MAP));
                    assertIdleExpiration(reader.getMap(IDLE_MAP), writer.getMap(IDLE_MAP));
                    assertLocalOnlyExpiration(reader.getMap(LOCAL_ONLY_MAP), uncachedMap, member);
                    assertSharedNameMatching(context.getBean(CacheManager.class));
                    for (String name : POLICY_MAPS) {
                        warm(reader.getMap(name), KEY);
                    }
                });
            } finally {
                writer.shutdown();
            }
        } finally {
            member.shutdown();
        }
    }

    private static ApplicationContextRunner contextRunner(String clusterName, String address) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class,
                        HazelcastJCacheAutoConfiguration.class))
                .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
                .withBean(HazelcastClientConfigCustomizer.class, () -> config ->
                        config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000))
                .withPropertyValues(
                        "hazelcast.client.cluster-name=" + clusterName,
                        "hazelcast.client.network.cluster-members[0]=" + address,
                        "hazelcast.toolkit.metrics.enabled=true",
                        "hazelcast.toolkit.near-cache.enabled=true",
                        mapProperty(INVALIDATION_MAP, "time-to-live-seconds=0"),
                        mapProperty(INVALIDATION_MAP, "max-idle-seconds=0"),
                        mapProperty(INVALIDATION_MAP, "invalidate-on-change=true"),
                        mapProperty(INVALIDATION_MAP, "eviction.size=100"),
                        mapProperty(INVALIDATION_MAP, "eviction.policy=LRU"),
                        mapProperty("policy-lfu", "eviction.policy=LFU"),
                        mapProperty("policy-none", "eviction.policy=NONE"),
                        mapProperty("policy-random", "eviction.policy=RANDOM"),
                        mapProperty(TTL_MAP, "time-to-live-seconds=3"),
                        mapProperty(TTL_MAP, "invalidate-on-change=false"),
                        mapProperty(TTL_MAP, "max-idle-seconds=0"),
                        mapProperty(IDLE_MAP, "time-to-live-seconds=0"),
                        mapProperty(IDLE_MAP, "invalidate-on-change=false"),
                        mapProperty(IDLE_MAP, "max-idle-seconds=3"),
                        mapProperty(LOCAL_ONLY_MAP, "time-to-live-seconds=3"),
                        mapProperty(LOCAL_ONLY_MAP, "max-idle-seconds=0"),
                        mapProperty(LOCAL_ONLY_MAP, "invalidate-on-change=false"));
    }

    private static void assertSharedNameMatching(CacheManager manager) {
        // Hazelcast resolves client Near Cache rules by name, not by data structure.
        var cache = manager.createCache(INVALIDATION_MAP, new MutableConfiguration<String, String>()
                .setTypes(String.class, String.class).setStatisticsEnabled(true));
        cache.put("cache-key", ORIGINAL);
        assertThat(cache.get("cache-key")).isEqualTo(ORIGINAL);
        var stats = cache.unwrap(ICache.class).getLocalCacheStatistics().getNearCacheStatistics();
        assertThat(stats).isNotNull();
        long hits = stats.getHits();
        assertThat(cache.get("cache-key")).isEqualTo(ORIGINAL);
        assertThat(stats.getHits()).isGreaterThan(hits);
    }

    private static String mapProperty(String name, String setting) {
        return "hazelcast.toolkit.near-cache.maps." + name + "." + setting;
    }

    private static HazelcastInstance startMember(String clusterName) {
        Config config = new Config().setClusterName(clusterName).setInstanceName(clusterName);
        config.addMapConfig(new MapConfig(LOCAL_ONLY_MAP).setTimeToLiveSeconds(0).setMaxIdleSeconds(0));
        // Send invalidations immediately so seed writes cannot leave a deferred batch.
        config.setProperty("hazelcast.map.invalidation.batch.enabled", "false");
        var network = config.getNetworkConfig().setPort(0);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        return Hazelcast.newHazelcastInstance(config);
    }

    private static void assertHitsAndInvalidation(IMap<String, String> reader, IMap<String, String> writer,
                                                  SimpleMeterRegistry registry) {
        NearCacheStats stats = warm(reader, KEY);
        eventually("same-map Micrometer hits").untilAsserted(() -> {
            var hits = registry.find("hazelcast.toolkit.near.cache.hits")
                    .tags("cache", reader.getName(), "kind", "imap").functionCounter();
            assertThat(hits).isNotNull();
            assertThat(hits.count()).isEqualTo((double) stats.getHits());
        });

        assertThat(stats.getOwnedEntryCount()).isEqualTo(1);
        long invalidations = stats.getInvalidations();
        long misses = stats.getMisses();
        writer.put(KEY, UPDATED);
        eventually("writer invalidates the reader's cached entry").untilAsserted(() -> {
            assertThat(stats.getInvalidations()).isGreaterThan(invalidations);
            assertThat(stats.getOwnedEntryCount()).isZero();
        });
        assertThat(reader.get(KEY)).isEqualTo(UPDATED);
        assertThat(stats.getMisses()).isEqualTo(misses + 1);
    }

    private static void assertTtlExpiration(IMap<String, String> reader, IMap<String, String> writer) {
        NearCacheStats stats = warm(reader, KEY);
        long expirations = stats.getExpirations();
        writer.put(KEY, UPDATED);
        assertThat(reader.get(KEY)).isEqualTo(ORIGINAL);
        // Keep reading so an idle timeout cannot satisfy the TTL assertion.
        eventually("TTL expires despite continued reads").untilAsserted(() -> {
            assertThat(reader.get(KEY)).isEqualTo(UPDATED);
            assertThat(stats.getExpirations()).isGreaterThan(expirations);
        });
    }

    private static void assertIdleExpiration(IMap<String, String> reader, IMap<String, String> writer) {
        NearCacheStats stats = warm(reader, ACTIVE_KEY);
        warm(reader, KEY);
        long expirations = stats.getExpirations();
        writer.put(KEY, UPDATED);
        writer.put(ACTIVE_KEY, UPDATED);
        assertThat(reader.get(KEY)).isEqualTo(ORIGINAL);
        // Keep only ACTIVE_KEY warm for longer than the configured idle period.
        eventually("active key stays cached").during(Duration.ofSeconds(4))
                .untilAsserted(() -> assertThat(reader.get(ACTIVE_KEY)).isEqualTo(ORIGINAL));
        assertThat(reader.get(KEY)).isEqualTo(UPDATED);
        assertThat(stats.getExpirations()).isEqualTo(expirations + 1);
    }

    private static void assertLocalOnlyExpiration(IMap<String, String> cached, IMap<String, String> uncached,
                                                  HazelcastInstance member) {
        MapConfig before = member.getConfig().findMapConfig(LOCAL_ONLY_MAP);
        assertThat(before.getTimeToLiveSeconds()).isZero();
        assertThat(before.getMaxIdleSeconds()).isZero();
        assertThat(uncached.get(KEY)).isEqualTo(ORIGINAL);
        assertThat(uncached.getLocalMapStats().getNearCacheStats()).isNull();

        NearCacheStats stats = warm(cached, KEY);
        long expirations = stats.getExpirations();
        // Expiration during a read increments expirations, not necessarily misses.
        eventually("a local expiration forces a fresh read without expiring the member entry").untilAsserted(() -> {
            assertThat(cached.get(KEY)).isEqualTo(ORIGINAL);
            assertThat(stats.getExpirations()).isGreaterThan(expirations);
        });

        assertThat(member.<String, String>getMap(LOCAL_ONLY_MAP).get(KEY)).isEqualTo(ORIGINAL);
        assertThat(uncached.get(KEY)).isEqualTo(ORIGINAL);
        assertThat(member.getConfig().findMapConfig(LOCAL_ONLY_MAP)).isEqualTo(before);
    }

    private static NearCacheStats warm(IMap<String, String> reader, String key) {
        assertThat(reader.get(key)).isEqualTo(ORIGINAL);
        NearCacheStats stats = reader.getLocalMapStats().getNearCacheStats();
        assertThat(stats).as("Near Cache stats for %s", reader.getName()).isNotNull();
        long hits = stats.getHits();
        assertThat(reader.get(key)).isEqualTo(ORIGINAL);
        assertThat(stats.getHits()).isEqualTo(hits + 1);
        return stats;
    }

    private static ConditionFactory eventually(String alias) {
        return await(alias).pollInterval(Duration.ofMillis(100)).atMost(Duration.ofSeconds(15));
    }
}
