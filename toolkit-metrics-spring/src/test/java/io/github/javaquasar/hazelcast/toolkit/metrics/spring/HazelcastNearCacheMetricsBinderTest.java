package io.github.javaquasar.hazelcast.toolkit.metrics.spring;

import com.hazelcast.cache.ICache;
import com.hazelcast.core.DistributedObject;
import com.hazelcast.core.DistributedObjectEvent;
import com.hazelcast.core.DistributedObjectListener;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.map.LocalMapStats;
import com.hazelcast.nearcache.NearCacheStats;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import javax.cache.Cache;
import javax.cache.CacheManager;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HazelcastNearCacheMetricsBinderTest {

    private static final String METRIC_NAME = "hazelcast.toolkit.near.cache.enabled";
    private static final String CACHE_NAME = "test-cache";

    @ParameterizedTest
    @CsvSource({"100,1", "100,2", "1000,1", "1000,2"})
    void scrapesWithoutEnumeratingDistributedObjects(int size, int registryCount) {
        List<DistributedObject> maps = IntStream.range(0, size)
                .mapToObj(i -> distributedMap("map-" + i, i)).toList();
        AtomicInteger scans = new AtomicInteger();
        var binder = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(new AtomicReference<>(), () -> {
                    scans.incrementAndGet();
                    return maps;
                }));
        var registries = IntStream.range(0, registryCount).mapToObj(i -> new SimpleMeterRegistry()).toList();
        registries.forEach(binder::bindTo);
        scans.set(0);
        long start = System.nanoTime();
        for (var registry : registries) {
            assertEquals(size * 8, registry.getMeters().size());
            for (Meter meter : registry.getMeters()) {
                meter.measure().forEach(measurement -> measurement.getValue());
            }
        }
        System.out.printf("maps=%d registries=%d scans=%d scrapeMs=%.2f%n",
                size, registryCount, scans.get(), (System.nanoTime() - start) / 1e6);
        assertEquals(0, scans.get());
        binder.destroy();
        registries.forEach(registry -> assertTrue(registry.getMeters().isEmpty()));
    }

    @Test
    void lateDestroyRetainsReplacementAndDuplicateCreationKeepsTheSameMeter() {
        var listener = new AtomicReference<DistributedObjectListener>();
        var live = new java.util.ArrayList<DistributedObject>();
        var binder = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(listener, live));
        var registry = new SimpleMeterRegistry();
        binder.bindTo(registry);
        var old = distributedMap("orders", 1);
        var next = distributedMap("orders", 2);
        listener.get().distributedObjectCreated(createdEvent(old));
        live.add(next);
        listener.get().distributedObjectCreated(createdEvent(next));
        var gauge = registry.get(METRIC_NAME).gauge();
        listener.get().distributedObjectCreated(createdEvent(next));
        listener.get().distributedObjectDestroyed(destroyedEvent(old));
        assertSame(gauge, registry.get(METRIC_NAME).gauge());
        assertEquals(2, registry.get("hazelcast.toolkit.near.cache.hits").functionCounter().count());
        live.clear();
        listener.get().distributedObjectDestroyed(destroyedEvent(next));
        assertTrue(registry.getMeters().isEmpty());
    }

    @Test
    void leavesApplicationMetersAloneEvenWhenRegisteredAfterBinding() {
        var listener = new AtomicReference<DistributedObjectListener>();
        var binder = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(listener, List.of()));
        var registry = new SimpleMeterRegistry();
        binder.bindTo(registry);
        var map = distributedMap("orders", 1);
        var external = io.micrometer.core.instrument.Gauge.builder(METRIC_NAME, () -> 9)
                .tags("cache", "orders", "kind", "imap").register(registry);
        listener.get().distributedObjectCreated(createdEvent(map));
        listener.get().distributedObjectDestroyed(destroyedEvent(map));
        assertSame(external, registry.get(METRIC_NAME).gauge());
        registry.remove(external);
        listener.get().distributedObjectCreated(createdEvent(map));
        registry.remove(registry.get(METRIC_NAME).gauge());
        var replacement = io.micrometer.core.instrument.Gauge.builder(METRIC_NAME, () -> 3)
                .tags("cache", "orders", "kind", "imap").register(registry);
        binder.destroy();
        assertSame(replacement, registry.get(METRIC_NAME).gauge());
    }

    @Test
    void filtersExistingAndNewNamesWithExclusionsTakingPrecedence() {
        var listener = new AtomicReference<DistributedObjectListener>();
        var binder = new HazelcastNearCacheMetricsBinder(
                cacheManager(() -> List.of("app-users", "app-temp", "unrelated")),
                hazelcastInstance(listener, List.of()), List.of("app-*"), List.of("*temp"));
        var registry = new SimpleMeterRegistry();
        binder.bindTo(registry);
        listener.get().distributedObjectCreated(createdEvent(distributedMap("app-orders", 1)));
        listener.get().distributedObjectCreated(createdEvent(distributedMap("app-temp", 1)));
        listener.get().distributedObjectCreated(createdEvent(distributedMap("other", 1)));
        assertEquals(16, registry.getMeters().size());
        assertNotNull(registry.get(METRIC_NAME).tag("cache", "app-users").gauge());
        assertNotNull(registry.get(METRIC_NAME).tag("cache", "app-orders").gauge());
    }

    @Test
    void removesDestroyedObjectsAndReadsFreshCountersOnRecreation() {
        var listener = new AtomicReference<DistributedObjectListener>();
        var binder = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(listener, List.of()));
        var first = new SimpleMeterRegistry();
        var second = new SimpleMeterRegistry();
        binder.bindTo(first);
        binder.bindTo(first);
        binder.bindTo(second);
        for (int i = 0; i < 10; i++) {
            var map = distributedMap(CACHE_NAME, i);
            var cache = distributedCache(CACHE_NAME);
            listener.get().distributedObjectCreated(createdEvent(map));
            listener.get().distributedObjectCreated(createdEvent(map));
            listener.get().distributedObjectCreated(createdEvent(cache));
            for (var registry : List.of(first, second)) {
                assertEquals(16, registry.getMeters().size());
                assertEquals(i, registry.get("hazelcast.toolkit.near.cache.hits")
                        .tag("kind", "imap").functionCounter().count());
            }
            listener.get().distributedObjectDestroyed(destroyedEvent(map));
            assertGaugeRegistered(first);
            listener.get().distributedObjectDestroyed(destroyedEvent(cache));
            assertTrue(first.getMeters().isEmpty());
            assertTrue(second.getMeters().isEmpty());
        }
        binder.destroy();
        listener.get().distributedObjectCreated(createdEvent(distributedMap("late", 0)));
        assertTrue(first.getMeters().isEmpty());
    }

    private static DistributedObjectEvent destroyedEvent(DistributedObject object) {
        return new DistributedObjectEvent(DistributedObjectEvent.EventType.DESTROYED,
                object.getServiceName(), object.getName(), null, UUID.randomUUID());
    }

    private static DistributedObject distributedMap(String name, long hits) {
        var near = Proxy.newProxyInstance(NearCacheStats.class.getClassLoader(), new Class<?>[]{NearCacheStats.class},
                (proxy, method, args) -> method.getName().equals("getHits") ? hits : 0L);
        var stats = Proxy.newProxyInstance(LocalMapStats.class.getClassLoader(), new Class<?>[]{LocalMapStats.class},
                (proxy, method, args) -> method.getName().equals("getNearCacheStats") ? near : null);
        return (DistributedObject) Proxy.newProxyInstance(IMap.class.getClassLoader(), new Class<?>[]{IMap.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getServiceName" -> "hz:impl:mapService";
                    case "getLocalMapStats" -> stats;
                    default -> defaultValue(method.getReturnType());
                });
    }

    @Test
    void registersCacheCreatedDuringInitialScan() {
        AtomicReference<DistributedObjectListener> listener = new AtomicReference<>();
        DistributedObject cache = distributedCache(CACHE_NAME);
        AtomicBoolean eventPublished = new AtomicBoolean();
        CacheManager cacheManager = cacheManager(() -> {
            DistributedObjectListener currentListener = listener.get();
            if (currentListener != null && eventPublished.compareAndSet(false, true)) {
                currentListener.distributedObjectCreated(createdEvent(cache));
            }
            return List.of();
        });
        HazelcastNearCacheMetricsBinder binder = new HazelcastNearCacheMetricsBinder(
                cacheManager,
                hazelcastInstance(listener, List.of())
        );
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        binder.bindTo(registry);

        assertGaugeRegistered(registry);
    }

    @Test
    void registersExistingCacheWithEveryBoundRegistry() {
        AtomicReference<DistributedObjectListener> listener = new AtomicReference<>();
        HazelcastNearCacheMetricsBinder binder = new HazelcastNearCacheMetricsBinder(
                cacheManager(() -> List.of(CACHE_NAME)),
                hazelcastInstance(listener, List.of())
        );
        SimpleMeterRegistry firstRegistry = new SimpleMeterRegistry();
        SimpleMeterRegistry secondRegistry = new SimpleMeterRegistry();

        binder.bindTo(firstRegistry);
        binder.bindTo(secondRegistry);

        assertGaugeRegistered(firstRegistry);
        assertGaugeRegistered(secondRegistry);
    }

    @Test
    void registersRuntimeCacheWithEveryBoundRegistry() {
        AtomicReference<DistributedObjectListener> listener = new AtomicReference<>();
        HazelcastNearCacheMetricsBinder binder = new HazelcastNearCacheMetricsBinder(
                cacheManager(List::of),
                hazelcastInstance(listener, List.of())
        );
        SimpleMeterRegistry firstRegistry = new SimpleMeterRegistry();
        SimpleMeterRegistry secondRegistry = new SimpleMeterRegistry();
        binder.bindTo(firstRegistry);
        binder.bindTo(secondRegistry);

        listener.get().distributedObjectCreated(createdEvent(distributedCache(CACHE_NAME)));

        assertGaugeRegistered(firstRegistry);
        assertGaugeRegistered(secondRegistry);
    }

    private static void assertGaugeRegistered(MeterRegistry registry) {
        assertNotNull(registry.find(METRIC_NAME)
                .tags("cache", CACHE_NAME, "kind", "jcache")
                .gauge());
    }

    private static DistributedObjectEvent createdEvent(DistributedObject cache) {
        return new DistributedObjectEvent(
                DistributedObjectEvent.EventType.CREATED,
                cache.getServiceName(),
                cache.getName(),
                cache,
                UUID.randomUUID()
        );
    }

    @SuppressWarnings("unchecked")
    private static DistributedObject distributedCache(String cacheName) {
        return (ICache<Object, Object>) Proxy.newProxyInstance(
                ICache.class.getClassLoader(),
                new Class<?>[]{ICache.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> cacheName;
                    case "getServiceName" -> "hz:impl:cacheService";
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private static HazelcastInstance hazelcastInstance(
            AtomicReference<DistributedObjectListener> listener,
            Collection<DistributedObject> distributedObjects) {
        return hazelcastInstance(listener, () -> distributedObjects);
    }

    private static HazelcastInstance hazelcastInstance(
            AtomicReference<DistributedObjectListener> listener,
            Supplier<Collection<DistributedObject>> distributedObjects) {
        return (HazelcastInstance) Proxy.newProxyInstance(
                HazelcastInstance.class.getClassLoader(),
                new Class<?>[]{HazelcastInstance.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "addDistributedObjectListener" -> {
                        listener.set((DistributedObjectListener) args[0]);
                        yield UUID.randomUUID();
                    }
                    case "getDistributedObjects" -> distributedObjects.get();
                    case "removeDistributedObjectListener" -> true;
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    @SuppressWarnings("unchecked")
    private static CacheManager cacheManager(Supplier<Iterable<String>> cacheNames) {
        return (CacheManager) Proxy.newProxyInstance(
                CacheManager.class.getClassLoader(),
                new Class<?>[]{CacheManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getCacheNames" -> cacheNames.get();
                    case "getCache" -> (Cache<Object, Object>) null;
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private static Object defaultValue(Class<?> returnType) {
        if (!returnType.isPrimitive()) {
            return null;
        }
        if (returnType.equals(boolean.class)) {
            return false;
        }
        if (returnType.equals(char.class)) {
            return '\0';
        }
        return 0;
    }
}
