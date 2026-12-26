package io.github.javaquasar.hazelcast.toolkit.spring.test;

import com.hazelcast.cache.ICache;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.NearCacheConfig;
import com.hazelcast.map.IMap;
import com.hazelcast.nearcache.NearCacheStats;
import io.github.javaquasar.hazelcast.toolkit.metrics.test.MeterContract;
import io.micrometer.core.instrument.MeterRegistry;

import javax.cache.Cache;
import javax.cache.configuration.MutableConfiguration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class NearCacheMetricsTestSupport {

    public static final String RUNTIME_MAP = "metrics-runtime-map";
    public static final String RUNTIME_CACHE = "metrics-runtime-cache";

    private NearCacheMetricsTestSupport() {
    }

    public static void configureRuntimeNearCaches(ClientConfig config) {
        config.addNearCacheConfig(new NearCacheConfig(RUNTIME_MAP));
        config.addNearCacheConfig(new NearCacheConfig(RUNTIME_CACHE));
    }

    public static MutableConfiguration<String, String> runtimeCacheConfiguration() {
        return new MutableConfiguration<String, String>()
                .setTypes(String.class, String.class)
                .setStatisticsEnabled(true);
    }

    public static void assertRuntimeReadings(MeterRegistry registry, IMap<String, String> map,
                                             Cache<String, String> cache) {
        MeterContract.assertNearCache(registry, RUNTIME_MAP, "imap");
        MeterContract.assertNearCache(registry, RUNTIME_CACHE, "jcache");
        assertEquals("value", map.get("key"));
        assertEquals("value", cache.get("key"));
        assertLiveReadings(registry, RUNTIME_MAP, "imap", map.getLocalMapStats().getNearCacheStats());
        assertLiveReadings(registry, RUNTIME_CACHE, "jcache",
                cache.unwrap(ICache.class).getLocalCacheStatistics().getNearCacheStatistics());
    }

    private static void assertLiveReadings(MeterRegistry registry, String cache, String kind, NearCacheStats stats) {
        assertNotNull(stats, () -> "Missing Near Cache statistics for " + cache);
        assertEquals(1.0, registry.get("hazelcast.toolkit.near.cache.enabled")
                .tags("cache", cache, "kind", kind).gauge().value());
        long hits = stats.getHits();
        assertTrue(hits > 0, () -> "No Near Cache hits for " + cache);
        assertEquals((double) hits, registry.get("hazelcast.toolkit.near.cache.hits")
                .tags("cache", cache, "kind", kind).functionCounter().count());
    }
}
