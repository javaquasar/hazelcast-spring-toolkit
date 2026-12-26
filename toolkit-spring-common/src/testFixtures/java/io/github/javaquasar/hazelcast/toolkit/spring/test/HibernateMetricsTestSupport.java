package io.github.javaquasar.hazelcast.toolkit.spring.test;

import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Hibernate.L2.RegionFactoryType;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HibernateL2MetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.metrics.test.MeterContract;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class HibernateMetricsTestSupport {

    private static final String PREFIX = "hazelcast.toolkit.hibernate.";

    private HibernateMetricsTestSupport() {
    }

    public static void assertReflectiveStatisticsContracts() {
        assertReflectiveStatisticsContract(RegionFactoryType.JCACHE, "JCACHE");
        assertReflectiveStatisticsContract(RegionFactoryType.HAZELCAST_LOCAL, "HAZELCAST_LOCAL");
        assertReflectiveStatisticsContract(RegionFactoryType.HAZELCAST, "HAZELCAST");
    }

    private static void assertReflectiveStatisticsContract(RegionFactoryType factory, String label) {
        var properties = new HzToolkitProperties();
        properties.getHibernate().getL2().setRegionFactory(factory);
        var source = new StatisticsSource();
        var binder = new HibernateL2MetricsBinder(source, properties);

        var first = new SimpleMeterRegistry();
        var second = new SimpleMeterRegistry();
        try {
            binder.bindTo(first);
            assertControlledReadings(first, label, 0, true);

            binder.bindTo(first);
            assertEquals(1, source.unwraps);
            assertControlledReadings(first, label, 0, true);

            binder.bindTo(second);
            assertEquals(2, source.unwraps);
            assertControlledReadings(second, label, 0, true);

            source.offset = 100;
            source.enabled = false;
            assertControlledReadings(first, label, 100, false);
            assertControlledReadings(second, label, 100, false);
        } finally {
            try {
                second.close();
            } finally {
                first.close();
            }
        }
    }

    private static void assertControlledReadings(MeterRegistry registry, String label, int offset, boolean enabled) {
        MeterContract.assertInventory(registry, null, null, label);
        assertEquals(11.0 + offset, count(registry, "l2.hit.count", label));
        assertEquals(23.0 + offset, count(registry, "l2.miss.count", label));
        assertEquals(37.0 + offset, count(registry, "l2.put.count", label));
        assertEquals(41.0 + offset, count(registry, "query.cache.hit.count", label));
        assertEquals(59.0 + offset, count(registry, "query.cache.miss.count", label));
        assertEquals(67.0 + offset, count(registry, "query.cache.put.count", label));
        assertEquals(enabled ? 1.0 : 0.0, enabled(registry, label));
    }

    public static void assertLiveReadings(MeterRegistry registry, Statistics statistics, long hitsBeforeRead) {
        MeterContract.assertHibernate(registry, "JCACHE");
        assertTrue(statistics.isStatisticsEnabled());
        assertEquals(1.0, enabled(registry, "JCACHE"));
        long hits = statistics.getSecondLevelCacheHitCount();
        assertTrue(hits > hitsBeforeRead, "Repeated entity reads must hit the second-level cache");
        assertEquals((double) hits, count(registry, "l2.hit.count", "JCACHE"));
    }

    private static double count(MeterRegistry registry, String suffix, String label) {
        return registry.get(PREFIX + suffix).tag("regionFactory", label).functionCounter().count();
    }

    private static double enabled(MeterRegistry registry, String label) {
        return registry.get(PREFIX + "statistics.enabled").tag("regionFactory", label).gauge().value();
    }

    // Keep unwrap public for the binder; the proxies implement the loaded Hibernate interfaces.
    public static final class StatisticsSource {
        private int unwraps;
        private long offset;
        private boolean enabled = true;

        private final Statistics statistics = (Statistics) Proxy.newProxyInstance(
                Statistics.class.getClassLoader(), new Class<?>[]{Statistics.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSecondLevelCacheHitCount" -> 11L + offset;
                    case "getSecondLevelCacheMissCount" -> 23L + offset;
                    case "getSecondLevelCachePutCount" -> 37L + offset;
                    case "getQueryCacheHitCount" -> 41L + offset;
                    case "getQueryCacheMissCount" -> 59L + offset;
                    case "getQueryCachePutCount" -> 67L + offset;
                    case "isStatisticsEnabled" -> enabled;
                    default -> throw new AssertionError("Unexpected statistics method: " + method.getName());
                });

        private final SessionFactory sessionFactory = (SessionFactory) Proxy.newProxyInstance(
                SessionFactory.class.getClassLoader(), new Class<?>[]{SessionFactory.class},
                (proxy, method, args) -> {
                    assertEquals("getStatistics", method.getName());
                    return statistics;
                });

        public <T> T unwrap(Class<T> type) {
            assertEquals(SessionFactory.class, type);
            unwraps++;
            return type.cast(sessionFactory);
        }
    }
}
