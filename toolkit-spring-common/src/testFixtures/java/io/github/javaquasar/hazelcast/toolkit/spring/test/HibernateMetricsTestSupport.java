package io.github.javaquasar.hazelcast.toolkit.spring.test;

import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Hibernate.L2.RegionFactoryType;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HibernateL2MetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.metrics.test.MeterContract;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
            assertEquals(1, source.unwraps.get());
            assertControlledReadings(first, label, 0, true);

            binder.bindTo(second);
            assertEquals(2, source.unwraps.get());
            assertControlledReadings(second, label, 0, true);

            source.readings.offset = 100;
            source.readings.enabled = false;
            assertControlledReadings(first, label, 100, false);
            assertControlledReadings(second, label, 100, false);
        } finally {
            closeRegistries(first, second);
        }
    }

    public static void assertRetryAfterUnwrapFailure() {
        var source = new StatisticsSource();
        var binder = new HibernateL2MetricsBinder(source, new HzToolkitProperties());
        var failure = new IllegalStateException("Transient unwrap failure");
        source.unwrapFailure.set(failure);
        var registry = new SimpleMeterRegistry();
        try {
            var reported = assertThrows(IllegalStateException.class, () -> binder.bindTo(registry));
            assertSame(failure, reported.getCause().getCause());
            MeterContract.assertInventory(registry, null, null, null);

            source.readings.offset = 100;
            binder.bindTo(registry);
            assertControlledReadings(registry, "JCACHE", 100, true);
            source.readings.offset = 200;
            source.readings.enabled = false;
            binder.bindTo(registry);
            assertEquals(2, source.unwraps.get());
            assertControlledReadings(registry, "JCACHE", 200, false);
        } finally {
            registry.close();
        }
    }

    public static void assertRetryAfterPartialRegistration() {
        var source = new StatisticsSource();
        var binder = new HibernateL2MetricsBinder(source, new HzToolkitProperties());
        var original = source.readings;
        var failure = new AtomicReference<>(new IllegalStateException("Transient meter-added failure"));
        var healthy = new SimpleMeterRegistry();
        var registry = new SimpleMeterRegistry();
        try {
            binder.bindTo(healthy);
            var preexisting = registry.counter("application.preexisting");
            preexisting.increment(3);
            registry.config().onMeterAdded(meter -> {
                if ((PREFIX + "query.cache.hit.count").equals(meter.getId().getName())) {
                    var injected = failure.getAndSet(null);
                    if (injected != null) {
                        registry.counter("application.added.during.bind").increment(5);
                        throw injected;
                    }
                }
            });

            var expected = failure.get();
            assertSame(expected, assertThrows(IllegalStateException.class, () -> binder.bindTo(registry)));
            assertSame(preexisting, registry.get("application.preexisting").counter());
            var addedDuringBind = registry.get("application.added.during.bind").counter();

            var replacement = new Readings();
            replacement.offset = 100;
            replacement.enabled = false;
            source.readings = replacement;
            binder.bindTo(registry);
            MeterContract.assertHibernate(registry, "JCACHE");
            assertReadings(registry, "JCACHE", 100, false);

            original.offset = 50;
            original.enabled = false;
            replacement.offset = 200;
            replacement.enabled = true;
            binder.bindTo(registry);
            assertEquals(3, source.unwraps.get());
            assertControlledReadings(healthy, "JCACHE", 50, false);
            MeterContract.assertHibernate(registry, "JCACHE");
            assertReadings(registry, "JCACHE", 200, true);
            assertSame(preexisting, registry.get("application.preexisting").counter());
            assertEquals(3.0, preexisting.count());
            assertSame(addedDuringBind, registry.get("application.added.during.bind").counter());
            assertEquals(5.0, addedDuringBind.count());
            assertEquals(9, registry.getMeters().size());
        } finally {
            closeRegistries(healthy, registry);
        }
    }

    public static void assertPreexistingCounterConflict() {
        var source = new StatisticsSource();
        var binder = new HibernateL2MetricsBinder(source, new HzToolkitProperties());
        var registry = new SimpleMeterRegistry();
        try {
            var value = new AtomicInteger(801);
            String name = PREFIX + "l2.miss.count";
            var external = FunctionCounter.builder(name, value, AtomicInteger::doubleValue)
                    .tag("regionFactory", "JCACHE").register(registry);
            var conflict = assertThrows(IllegalStateException.class, () -> binder.bindTo(registry));
            assertTrue(conflict.getMessage().contains(name), conflict::getMessage);
            assertSame(external, registry.get(name).tag("regionFactory", "JCACHE").functionCounter());
            value.incrementAndGet();
            assertEquals(802.0, count(registry, "l2.miss.count", "JCACHE"));

            // Only the application that owns the conflicting meter can resolve the conflict.
            assertSame(external, registry.remove(external));
            source.readings = new Readings();
            source.readings.offset = 100;
            binder.bindTo(registry);
            binder.bindTo(registry);
            assertControlledReadings(registry, "JCACHE", 100, true);
        } finally {
            registry.close();
        }
    }

    public static void assertFilteredRegistration() {
        var source = new StatisticsSource();
        var binder = new HibernateL2MetricsBinder(source, new HzToolkitProperties());
        var registry = new SimpleMeterRegistry();
        try {
            registry.config().commonTags("service", "orders")
                    .meterFilter(MeterFilter.deny(id -> id.getName().equals(PREFIX + "l2.miss.count")))
                    .meterFilter(MeterFilter.replaceTagValues("regionFactory", ignored -> "mapped"));
            binder.bindTo(registry);
            binder.bindTo(registry);
            assertEquals(1, source.unwraps.get());
            assertEquals(6, registry.getMeters().size());
            assertNull(registry.find(PREFIX + "l2.miss.count").meter());
            source.readings.offset = 100;
            assertEquals(111.0, registry.get(PREFIX + "l2.hit.count")
                    .tags("service", "orders", "regionFactory", "mapped").functionCounter().count());
        } finally {
            registry.close();
        }
    }

    private static void assertOverlapRejected(HibernateL2MetricsBinder binder, MeterRegistry registry) {
        var failure = assertThrows(IllegalStateException.class, () -> binder.bindTo(registry));
        assertTrue(failure.getMessage().contains("in progress"), failure::getMessage);
    }

    public static void assertConcurrentRegistration() throws Exception {
        var source = new StatisticsSource();
        var binder = new HibernateL2MetricsBinder(source, new HzToolkitProperties());
        var callbackEntered = new CountDownLatch(1);
        var initialUnwrapped = new CountDownLatch(1);
        var tryOverlap = new CountDownLatch(1);
        source.afterFirstUnwrap = initialUnwrapped::countDown;
        var workers = Executors.newFixedThreadPool(3, task -> {
            var thread = new Thread(task, "hibernate-metrics-contract");
            thread.setDaemon(true);
            return thread;
        });
        var first = new SimpleMeterRegistry();
        var second = new SimpleMeterRegistry();
        try {
            first.config().onMeterAdded(meter -> {
                if ("application.unrelated".equals(meter.getId().getName())) {
                    // This callback holds the registry lock needed by the first bind.
                    callbackEntered.countDown();
                    try {
                        assertTrue(tryOverlap.await(15, SECONDS), "Callback was not released");
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(ex);
                    }
                    assertOverlapRejected(binder, first);
                } else if ((PREFIX + "statistics.enabled").equals(meter.getId().getName())) {
                    assertOverlapRejected(binder, first);
                }
            });
            try {
                var original = source.readings;
                var unrelated = workers.submit(() -> first.counter("application.unrelated"));
                assertTrue(callbackEntered.await(5, SECONDS), "Unrelated callback did not start");
                var initial = workers.submit(() -> binder.bindTo(first));
                assertTrue(initialUnwrapped.await(5, SECONDS), "First bind never obtained statistics");
                var replacement = new Readings();
                replacement.offset = 100;
                replacement.enabled = false;
                source.readings = replacement;
                workers.submit(() -> binder.bindTo(second)).get(5, SECONDS);
                assertControlledReadings(second, "JCACHE", 100, false);

                tryOverlap.countDown();
                var external = unrelated.get(3, SECONDS);
                initial.get(5, SECONDS);
                binder.bindTo(first);
                assertSame(external, first.get("application.unrelated").counter());
                original.offset = 50;
                replacement.offset = 200;
                assertEquals(2, source.unwraps.get());
                MeterContract.assertHibernate(first, "JCACHE");
                assertReadings(first, "JCACHE", 50, true);
                assertControlledReadings(second, "JCACHE", 200, false);
            } finally {
                tryOverlap.countDown();
                workers.shutdownNow();
                assertTrue(workers.awaitTermination(5, SECONDS), "Bind workers did not terminate");
            }
        } finally {
            closeRegistries(first, second);
        }
    }

    private static void closeRegistries(MeterRegistry first, MeterRegistry second) {
        try {
            second.close();
        } finally {
            first.close();
        }
    }

    private static void assertControlledReadings(MeterRegistry registry, String label, int offset, boolean enabled) {
        MeterContract.assertInventory(registry, null, null, label);
        assertReadings(registry, label, offset, enabled);
    }

    private static void assertReadings(MeterRegistry registry, String label, int offset, boolean enabled) {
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
        private final AtomicInteger unwraps = new AtomicInteger();
        private final AtomicReference<RuntimeException> unwrapFailure = new AtomicReference<>();
        private volatile Readings readings = new Readings();
        private Runnable afterFirstUnwrap = () -> {};

        private final SessionFactory sessionFactory = (SessionFactory) Proxy.newProxyInstance(
                SessionFactory.class.getClassLoader(), new Class<?>[]{SessionFactory.class},
                (proxy, method, args) -> {
                    assertEquals("getStatistics", method.getName());
                    var statistics = readings.statistics;
                    if (unwraps.get() == 1) {
                        afterFirstUnwrap.run();
                    }
                    return statistics;
                });

        public <T> T unwrap(Class<T> type) {
            assertEquals(SessionFactory.class, type);
            unwraps.incrementAndGet();
            var failure = unwrapFailure.getAndSet(null);
            if (failure != null) {
                throw failure;
            }
            return type.cast(sessionFactory);
        }
    }

    private static final class Readings {
        private volatile long offset;
        private volatile boolean enabled = true;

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
    }
}
