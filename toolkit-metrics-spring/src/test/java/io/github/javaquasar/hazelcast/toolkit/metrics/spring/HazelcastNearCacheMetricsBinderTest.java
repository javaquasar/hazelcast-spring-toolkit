package io.github.javaquasar.hazelcast.toolkit.metrics.spring;

import com.hazelcast.cache.CacheStatistics;
import com.hazelcast.cache.ICache;
import com.hazelcast.core.DistributedObject;
import com.hazelcast.core.DistributedObjectEvent;
import com.hazelcast.core.DistributedObjectListener;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.map.LocalMapStats;
import com.hazelcast.nearcache.NearCacheStats;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.search.RequiredSearch;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.cache.Cache;
import javax.cache.CacheManager;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.github.javaquasar.hazelcast.toolkit.metrics.test.MeterContract.assertInventory;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HazelcastNearCacheMetricsBinderTest {

    private static final String PREFIX = "hazelcast.toolkit.near.cache.";
    private static final String METRIC_NAME = PREFIX + "enabled";
    private static final String CACHE_NAME = "test-cache";
    private static final String MAP_NAME = "test-map";
    private static final String MAX_LENGTH_CLIENT_ID = "a-" + "0".repeat(30);
    private static final Readings ZERO = new Readings(0, 0, 0, 0, 0, 0, 0);

    private final List<SimpleMeterRegistry> registriesToClose = new ArrayList<>();

    private SimpleMeterRegistry newRegistry() {
        var registry = new SimpleMeterRegistry();
        registriesToClose.add(registry);
        return registry;
    }

    @AfterEach
    void closeRegistries() {
        registriesToClose.forEach(SimpleMeterRegistry::close);
    }

    @ParameterizedTest(name = "invalidClientId[{0}]")
    @MethodSource("invalidClientIds")
    void taggedConstructorsRequireLogicalIds(String label, String alias) {
        var instance = hazelcastInstance(new AtomicReference<>(), List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of(), alias));
        assertThrows(IllegalArgumentException.class, () -> new HazelcastNearCacheMetricsBinder(
                cacheManager(List::of), instance, List.of(), List.of(), alias));
    }

    private static Stream<Arguments> invalidClientIds() {
        return Stream.of(
                Arguments.of("null", null),
                Arguments.of("empty", ""),
                Arguments.of("leading-space", " orders"),
                Arguments.of("trailing-space", "orders "),
                Arguments.of("uppercase", "Orders"),
                Arguments.of("leading-digit", "1a"),
                Arguments.of("underscore", "a_b"),
                Arguments.of("dot", "a.b"),
                Arguments.of("33-characters", MAX_LENGTH_CLIENT_ID + "0"));
    }

    @Test
    void taggedConstructorsAccept32CharacterClientId() {
        var registry = newRegistry();
        var instance = hazelcastInstance(new AtomicReference<>(), List.of(distributedMap("shared-map", 3)));
        var mapOnly = new HazelcastIMapNearCacheMetricsBinder(
                instance, List.of(), List.of(), MAX_LENGTH_CLIENT_ID);
        var combined = new HazelcastNearCacheMetricsBinder(
                cacheManager(List::of), instance, List.of(), List.of(), MAX_LENGTH_CLIENT_ID);

        mapOnly.bindTo(registry);
        assertTaggedTarget(registry, MAX_LENGTH_CLIENT_ID, "imap", 3);
        mapOnly.destroy();
        assertTrue(registry.getMeters().isEmpty());

        combined.bindTo(registry);
        assertTaggedTarget(registry, MAX_LENGTH_CLIENT_ID, "imap", 3);
        combined.destroy();
        assertTrue(registry.getMeters().isEmpty());
    }

    @Test
    void emptyBindingsReserveAliasAndSchemaBeforeListenerOrDiscovery() {
        var registry = newRegistry();
        var other = newRegistry();
        var scans = new AtomicInteger();
        var listener = new AtomicReference<DistributedObjectListener>();
        var instance = hazelcastInstance(listener, () -> {
            scans.incrementAndGet();
            return List.of();
        });
        var orders = new HazelcastIMapNearCacheMetricsBinder(
                hazelcastInstance(new AtomicReference<>(), List.of()), List.of(), List.of(), "orders");
        var duplicate = new HazelcastNearCacheMetricsBinder(
                cacheManager(List::of), instance, List.of(), List.of(), "orders");
        var legacy = new HazelcastNearCacheMetricsBinder(cacheManager(List::of), instance);
        orders.bindTo(registry);
        orders.bindTo(registry);
        assertThrows(IllegalStateException.class, () -> duplicate.bindTo(registry));
        assertThrows(IllegalStateException.class, () -> legacy.bindTo(registry));
        assertEquals(0, scans.get());
        assertNull(listener.get());
        duplicate.bindTo(other);
        orders.destroy();
        duplicate.bindTo(registry);
        duplicate.destroy();
        legacy.bindTo(registry);
        var next = new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of(), "new-1");
        assertThrows(IllegalStateException.class, () -> next.bindTo(registry));
        assertEquals(2, scans.get());
        legacy.destroy();
        next.bindTo(registry);
        next.destroy();
        assertNull(listener.get());
    }

    @Test
    void preexistingApplicationSchemaIsCheckedBeforeDiscovery() {
        var registry = newRegistry();
        var listener = new AtomicReference<DistributedObjectListener>();
        var instance = hazelcastInstance(listener, () -> {
            throw new AssertionError("conflicting schema must fail before discovery");
        });
        var tagged = new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of(), "orders");
        var legacy = new HazelcastNearCacheMetricsBinder(cacheManager(List::of), instance);
        var tags = Tags.of("cache", MAP_NAME, "kind", "imap");
        var untagged = Gauge.builder(METRIC_NAME, () -> 9).tags(tags).register(registry);
        assertThrows(IllegalStateException.class, () -> tagged.bindTo(registry));
        assertOnlyMeter(registry, untagged);
        registry.remove(untagged);
        var external = Gauge.builder(METRIC_NAME, () -> 9).tags(tags.and("client", "orders")).register(registry);
        assertThrows(IllegalStateException.class, () -> legacy.bindTo(registry));
        assertThrows(IllegalStateException.class, () -> tagged.bindTo(registry));
        assertOnlyMeter(registry, external);
        assertNull(listener.get());
        tagged.destroy();
        legacy.destroy();
    }

    @Test
    void twoLegacyBindingsStillShareEightIdsAndBothBlockTaggedBinding() {
        var registry = newRegistry();
        var first = new HazelcastIMapNearCacheMetricsBinder(hazelcastInstance(new AtomicReference<>(),
                List.of(distributedMap(MAP_NAME, 3))), List.of(), List.of());
        var second = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(new AtomicReference<>(), List.of(distributedMap(MAP_NAME, 7))));
        var tagged = new HazelcastIMapNearCacheMetricsBinder(
                hazelcastInstance(new AtomicReference<>(), List.of()), List.of(), List.of(), "orders");
        first.bindTo(registry);
        second.bindTo(registry);
        assertInventory(registry, MAP_NAME, null, null);
        assertEquals(3, meter(registry, MAP_NAME, "imap", "hits").functionCounter().count());
        second.destroy();
        assertThrows(IllegalStateException.class, () -> tagged.bindTo(registry));
        first.destroy();
        tagged.bindTo(registry);
        tagged.destroy();
        assertTrue(registry.getMeters().isEmpty());
    }

    @ParameterizedTest(name = "taggedRegistration[{0}]")
    @CsvSource({"orders-first,true", "catalog-first,false"})
    void taggedClientsIsolateSameNameKindsAndLateCallbacks(String label, boolean ordersFirst) {
        var registry = newRegistry();
        var scans = new AtomicInteger();
        var listener = new AtomicReference<DistributedObjectListener>();
        var ordersStats = new AtomicReference<>(nearCacheStats(new Readings(11, 0, 0, 0, 0, 0, 0)));
        var map = distributedMap("shared-map", ordersStats::get);
        var orders = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(listener, () -> {
                    scans.incrementAndGet();
                    return List.of(map, distributedMap("shared-hidden", 1), distributedMap("other", 2));
                }), List.of("shared-*"), List.of("*hidden"), "orders");
        var catalog = new HazelcastIMapNearCacheMetricsBinder(hazelcastInstance(new AtomicReference<>(),
                List.of(distributedMap("shared-map", 23))), List.of(), List.of(), "catalog");
        if (ordersFirst) {
            orders.bindTo(registry);
            catalog.bindTo(registry);
        } else {
            catalog.bindTo(registry);
            orders.bindTo(registry);
        }
        var events = listener.get();
        var peer = registry.getMeters().stream().filter(m -> "catalog".equals(m.getId().getTag("client"))).toList();
        assertEquals(16, registry.getMeters().size());
        assertEquals(16, registry.getMeters().stream().map(Meter::getId).distinct().count());
        assertTaggedTarget(registry, "orders", "imap", 11);
        assertTaggedTarget(registry, "catalog", "imap", 23);
        ordersStats.set(nearCacheStats(new Readings(19, 0, 0, 0, 0, 0, 0)));
        assertTaggedTarget(registry, "orders", "imap", 19);
        assertTaggedTarget(registry, "catalog", "imap", 23);
        assertEquals(1, scans.get());
        for (int i = 0; i < 10; i++) {
            var hidden = distributedMap("shared-" + i + "-hidden", i);
            events.distributedObjectCreated(createdEvent(hidden));
            events.distributedObjectDestroyed(destroyedEvent(hidden));
        }
        var cache = distributedTarget("jcache", "shared-map", 31);
        events.distributedObjectCreated(createdEvent(cache));
        assertEquals(24, registry.getMeters().size());
        assertTaggedTarget(registry, "orders", "jcache", 31);
        events.distributedObjectDestroyed(destroyedEvent(map));
        assertEquals(16, registry.getMeters().size());
        assertTaggedTarget(registry, "orders", "jcache", 31);
        events.distributedObjectCreated(createdEvent(distributedMap("shared-map", 47)));
        events.distributedObjectDestroyed(destroyedEvent(cache));
        assertTaggedTarget(registry, "orders", "imap", 47);
        orders.destroy();
        orders.destroy();
        events.distributedObjectCreated(createdEvent(map));
        events.distributedObjectDestroyed(destroyedEvent(map));
        assertNull(listener.get());
        assertEquals(8, registry.getMeters().size());
        for (var meter : peer) {
            assertSame(meter, registry.get(meter.getId().getName()).tags(meter.getId().getTags()).meter());
        }
        assertTaggedTarget(registry, "catalog", "imap", 23);
        catalog.destroy();
        assertTrue(registry.getMeters().isEmpty());
    }

    @Test
    void filterMergingClientIdsCannotBorrowOrRemovePeerMeters() {
        var registry = newRegistry();
        registry.config().meterFilter(MeterFilter.replaceTagValues("client", ignored -> "orders"));
        var orders = new HazelcastIMapNearCacheMetricsBinder(hazelcastInstance(new AtomicReference<>(),
                List.of(distributedMap("shared-map", 3))), List.of(), List.of(), "orders");
        var listener = new AtomicReference<DistributedObjectListener>();
        var catalog = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(listener, List.of(distributedMap("shared-map", 9))),
                List.of(), List.of(), "catalog");
        orders.bindTo(registry);
        var peer = registry.getMeters();
        assertThrows(IllegalStateException.class, () -> catalog.bindTo(registry));
        assertNull(listener.get());
        catalog.destroy();
        assertEquals(8, registry.getMeters().size());
        for (var meter : peer) {
            assertSame(meter, registry.get(meter.getId().getName()).tags(meter.getId().getTags()).meter());
        }
        assertTaggedTarget(registry, "orders", "imap", 3);
        orders.destroy();
        assertTrue(registry.getMeters().isEmpty());
    }

    @Test
    void strippedAndDeniedInstrumentsRollbackAndReleaseReservation() {
        for (var filter : List.of(MeterFilter.ignoreTags("client"),
                MeterFilter.deny(id -> id.getName().equals(PREFIX + "misses")))) {
            var registry = newRegistry();
            registry.config().meterFilter(filter);
            var external = registry.counter("unrelated");
            var listener = new AtomicReference<DistributedObjectListener>();
            var instance = hazelcastInstance(listener, List.of(distributedMap("shared-map", 1)));
            var binder = new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of(), "orders");
            assertThrows(IllegalStateException.class, () -> binder.bindTo(registry));
            assertNull(listener.get());
            assertOnlyMeter(registry, external);
            var legacy = new HazelcastIMapNearCacheMetricsBinder(instance, List.of("other"), List.of());
            legacy.bindTo(registry);
            legacy.destroy();
            binder.destroy();
        }
    }

    @Test
    void applicationMeterAddedDuringRegistrationDoesNotBecomeBinderProperty() {
        var registry = newRegistry();
        var external = new AtomicReference<Gauge>();
        registry.config().onMeterAdded(meter -> {
            if (METRIC_NAME.equals(meter.getId().getName())) {
                external.set(Gauge.builder(PREFIX + "owned.entries", () -> 9)
                        .tags(meter.getId().getTags()).register(registry));
            }
        });
        var binder = new HazelcastIMapNearCacheMetricsBinder(hazelcastInstance(new AtomicReference<>(),
                List.of(distributedMap("shared-map", 3))), List.of(), List.of(), "orders");
        assertThrows(IllegalStateException.class, () -> binder.bindTo(registry));
        binder.destroy();
        assertOnlyMeter(registry, external.get());
    }

    @Test
    void meterAddedErrorRollsBackListenerMetersAndAliasBeforeRetry() {
        var registry = newRegistry();
        var listener = new AtomicReference<DistributedObjectListener>();
        var instance = hazelcastInstance(listener, List.of(distributedMap("shared-map", 7)));
        var binder = new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of(), "orders");
        var failure = new AssertionError("second instrument");
        var additions = new AtomicInteger();
        registry.config().onMeterAdded(meter -> {
            if (additions.incrementAndGet() == 2) {
                throw failure;
            }
        });

        assertSame(failure, assertThrows(AssertionError.class, () -> binder.bindTo(registry)));
        assertTrue(registry.getMeters().isEmpty());
        assertNull(listener.get());
        binder.bindTo(registry);
        assertTaggedTarget(registry, "orders", "imap", 7);
        binder.destroy();
        assertTrue(registry.getMeters().isEmpty());
        assertNull(listener.get());
    }

    @Test
    void destroyDuringListenerInstallationDetachesReturnedIdBeforeDiscovery() {
        var registry = newRegistry();
        var listener = new AtomicReference<DistributedObjectListener>();
        var owner = new AtomicReference<HazelcastIMapNearCacheMetricsBinder>();
        var instance = hazelcastInstance(listener, () -> {
            throw new AssertionError("closed binder must not scan");
        }, () -> owner.get().destroy());
        var binder = new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of(), "orders");
        owner.set(binder);

        assertThrows(IllegalStateException.class, () -> binder.bindTo(registry));
        assertNull(listener.get());
        binder.destroy();
        var next = new HazelcastIMapNearCacheMetricsBinder(
                hazelcastInstance(listener, List.of()), List.of(), List.of(), "orders");
        next.bindTo(registry);
        next.destroy();
    }

    @Test
    void destroyDuringMeterRegistrationRollsBackAndAllowsNewOwner() {
        var registry = newRegistry();
        var listener = new AtomicReference<DistributedObjectListener>();
        var instance = hazelcastInstance(listener, List.of(distributedMap("shared-map", 7)));
        var binder = new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of(), "orders");
        registry.config().onMeterAdded(meter -> {
            if (meter.getId().getName().equals(PREFIX + "hits")) {
                binder.destroy();
            }
        });
        assertThrows(IllegalStateException.class, () -> binder.bindTo(registry));
        assertNull(listener.get());
        assertTrue(registry.getMeters().isEmpty());
        var next = new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of(), "orders");
        next.bindTo(registry);
        assertTaggedTarget(registry, "orders", "imap", 7);
        next.destroy();
    }

    @Test
    void taggedRetryAfterSameTypeConflictKeepsHealthyRegistryAndProtectsReplacements() {
        var healthy = newRegistry();
        var conflict = newRegistry();
        var listener = new AtomicReference<DistributedObjectListener>();
        var map = distributedMap("shared-map", 17);
        var binder = new HazelcastIMapNearCacheMetricsBinder(
                hazelcastInstance(listener, List.of(map)), List.of(), List.of(), "orders");
        var tags = Tags.of("cache", "shared-map", "kind", "imap", "client", "orders");
        var external = Gauge.builder(PREFIX + "owned.entries", () -> 9).tags(tags).register(conflict);
        binder.bindTo(healthy);
        var hits = healthy.get(PREFIX + "hits").functionCounter();
        assertThrows(IllegalStateException.class, () -> binder.bindTo(conflict));
        assertOnlyMeter(conflict, external);
        assertNotNull(listener.get());
        conflict.remove(external);
        binder.bindTo(conflict);
        assertTaggedTarget(conflict, "orders", "imap", 17);
        assertSame(hits, healthy.get(PREFIX + "hits").functionCounter());
        assertNotSame(hits, conflict.get(PREFIX + "hits").functionCounter());
        var owned = conflict.get(METRIC_NAME).gauge();
        conflict.remove(owned);
        var replacement = Gauge.builder(METRIC_NAME, () -> 5).tags(tags).register(conflict);
        listener.get().distributedObjectDestroyed(destroyedEvent(map));
        assertOnlyMeter(conflict, replacement);
        assertTrue(healthy.getMeters().isEmpty());
        assertThrows(IllegalStateException.class, () -> listener.get().distributedObjectCreated(createdEvent(map)));
        assertOnlyMeter(conflict, replacement);
        assertTaggedTarget(healthy, "orders", "imap", 17);
        conflict.remove(replacement);
        binder.bindTo(conflict);
        assertTaggedTarget(conflict, "orders", "imap", 17);
        binder.destroy();
        assertTrue(healthy.getMeters().isEmpty());
        assertTrue(conflict.getMeters().isEmpty());
    }

    private static void assertTaggedTarget(MeterRegistry registry, String alias, String kind, int hits) {
        var tags = Tags.of("cache", "shared-map", "kind", kind, "client", alias);
        for (String suffix : List.of("enabled", "owned.entries", "owned.entry.memory.bytes")) {
            var gauge = registry.get(PREFIX + suffix).tags(tags).gauge();
            assertEquals(tags, gauge.getId().getTagsAsIterable());
            assertEquals(Meter.Type.GAUGE, gauge.getId().getType());
        }
        for (String suffix : List.of("hits", "misses", "invalidations", "evictions", "expirations")) {
            var counter = registry.get(PREFIX + suffix).tags(tags).functionCounter();
            assertEquals(tags, counter.getId().getTagsAsIterable());
            assertEquals(Meter.Type.COUNTER, counter.getId().getType());
            assertEquals("hits".equals(suffix) ? hits : 0, counter.count());
        }
    }

    @Test
    void mapOnlyBinderIgnoresOtherObjectsAndOwnsItsListener() {
        var listener = new AtomicReference<DistributedObjectListener>();
        var first = newRegistry();
        var second = newRegistry();
        var map = distributedMap("app-orders", 12);
        var instance = hazelcastInstance(listener, List.of(map, distributedTarget("jcache", "app-users", 1),
                distributedMap("app-hidden", 1), distributedMap("other", 2)));
        var binder = new HazelcastIMapNearCacheMetricsBinder(instance, List.of("app-*"), List.of("*hidden"));
        binder.bindTo(first);
        binder.bindTo(first);
        binder.bindTo(second);
        var events = listener.get();
        for (var registry : List.of(first, second)) {
            assertInventory(registry, "app-orders", null, null);
            assertEquals(12, meter(registry, "app-orders", "imap", "hits").functionCounter().count());
        }
        events.distributedObjectDestroyed(destroyedEvent(map));
        events.distributedObjectCreated(createdEvent(distributedMap("app-new", 5)));
        events.distributedObjectCreated(createdEvent(distributedTarget("jcache", "app-new", 1)));
        assertInventory(first, "app-new", null, null);
        assertInventory(second, "app-new", null, null);
        binder.destroy();
        binder.destroy();
        assertNull(listener.get());
        assertInventory(first, null, null, null);
        assertInventory(second, null, null, null);
    }

    @Test
    void ignoresStaleCallbacksAfterRetryAndRollsBackFailedDynamicRegistration() {
        var listener = new AtomicReference<DistributedObjectListener>();
        var stale = new AtomicReference<DistributedObjectListener>();
        var instance = hazelcastInstance(listener, () -> {
            if (stale.compareAndSet(null, listener.get())) {
                throw new IllegalStateException("scan failed");
            }
            return List.of();
        });
        var binder = new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of());
        var registry = newRegistry();
        assertThrows(IllegalStateException.class, () -> binder.bindTo(registry));
        binder.bindTo(registry);
        var map = distributedMap(MAP_NAME, 3);
        stale.get().distributedObjectCreated(createdEvent(map));
        assertInventory(registry, null, null, null);
        var healthy = newRegistry();
        binder.bindTo(healthy);
        var conflict = registry.counter(PREFIX + "hits", "cache", MAP_NAME, "kind", "imap");
        assertThrows(IllegalArgumentException.class, () -> listener.get().distributedObjectCreated(createdEvent(map)));
        assertOnlyMeter(registry, conflict);
        assertInventory(healthy, MAP_NAME, null, null);
        registry.remove(conflict);
        binder.bindTo(registry);
        stale.get().distributedObjectDestroyed(destroyedEvent(map));
        assertInventory(registry, MAP_NAME, null, null);
        binder.destroy();
    }

    @Test
    void failingRemovalCallbackDoesNotStrandListenerOrHideOriginalFailure() {
        var listener = new AtomicReference<DistributedObjectListener>();
        var instance = hazelcastInstance(listener, List.of(distributedMap(MAP_NAME, 3)));
        var binder = new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of());
        var registry = newRegistry();
        var conflict = registry.counter(PREFIX + "hits", "cache", MAP_NAME, "kind", "imap");
        registry.config().onMeterRemoved(meter -> {
            if (METRIC_NAME.equals(meter.getId().getName())) {
                throw new IllegalStateException("application callback failed");
            }
        });
        var error = assertThrows(IllegalArgumentException.class, () -> binder.bindTo(registry));
        assertEquals(1, error.getSuppressed().length);
        assertOnlyMeter(registry, conflict);
        assertNull(listener.get());
        registry.remove(conflict);
        binder.bindTo(registry);
        assertThrows(IllegalStateException.class, binder::destroy);
        assertNull(listener.get());
        assertInventory(registry, null, null, null);
        binder.destroy();
    }

    @ParameterizedTest(name = "replacement[{0}]")
    @ValueSource(booleans = {true, false})
    void replacementDuringShutdownBelongsToApplication(boolean tagged) {
        var instance = hazelcastInstance(new AtomicReference<>(), List.of(distributedMap(MAP_NAME, 3)));
        var binder = tagged
                ? new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of(), "orders")
                : new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of());
        var registry = newRegistry();
        binder.bindTo(registry);
        var entries = meter(registry, MAP_NAME, "imap", "owned.entries").gauge();
        var replacement = new AtomicReference<Gauge>();
        registry.config().onMeterRemoved(meter -> {
            if (METRIC_NAME.equals(meter.getId().getName())) {
                registry.remove(entries);
                replacement.set(Gauge.builder(PREFIX + "owned.entries", () -> 9)
                        .tags(entries.getId().getTags()).register(registry));
            }
        });
        binder.destroy();
        assertOnlyMeter(registry, replacement.get());
    }

    @Test
    void failedRegistryBindingRollsBackOnlyNewMetersAndCanRetry() {
        var listener = new AtomicReference<DistributedObjectListener>();
        var instance = hazelcastInstance(listener, List.of(distributedMap(MAP_NAME, 3)));
        var binder = new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of());
        var registry = newRegistry();
        var conflict = registry.counter(PREFIX + "misses", "cache", MAP_NAME, "kind", "imap");
        assertThrows(IllegalArgumentException.class, () -> binder.bindTo(registry));
        assertOnlyMeter(registry, conflict);
        assertNull(listener.get());
        registry.remove(conflict);
        binder.bindTo(registry);
        assertInventory(registry, MAP_NAME, null, null);
        var other = newRegistry();
        var external = other.counter(PREFIX + "hits", "cache", MAP_NAME, "kind", "imap");
        assertThrows(IllegalArgumentException.class, () -> binder.bindTo(other));
        assertOnlyMeter(other, external);
        assertNotNull(listener.get());
        assertInventory(registry, MAP_NAME, null, null);
        binder.destroy();
        assertNull(listener.get());
        assertOnlyMeter(other, external);
    }

    @Test
    void reportsExactInventoryAndLiveReadingsForBothKinds() {
        var mapInitial = new Readings(11, 13, 17, 19, 23, 29, 3071);
        var cacheInitial = new Readings(31, 37, 41, 43, 47, 53, 6113);
        var mapUpdated = new Readings(59, 61, 67, 71, 73, 79, 10391);
        var cacheUpdated = new Readings(83, 89, 97, 101, 103, 107, 20483);
        var mapStats = new AtomicReference<>(nearCacheStats(mapInitial));
        var cacheStats = new AtomicReference<>(nearCacheStats(cacheInitial));
        var closed = new AtomicBoolean();
        var unavailable = new AtomicBoolean();
        var map = distributedMap(MAP_NAME, mapStats::get);
        var cache = distributedCache(CACHE_NAME, cacheStats::get, () -> {
            if (unavailable.get()) {
                throw new IllegalStateException("test cache proxy unavailable");
            }
            return closed.get();
        });
        var binder = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(new AtomicReference<>(), List.of(map, cache)));
        var registry = newRegistry();
        binder.bindTo(registry);

        assertInventory(registry, MAP_NAME, CACHE_NAME, null);
        assertReadings(registry, MAP_NAME, "imap", 1, mapInitial);
        assertReadings(registry, CACHE_NAME, "jcache", 1, cacheInitial);

        mapStats.set(nearCacheStats(mapUpdated));
        cacheStats.set(nearCacheStats(cacheUpdated));
        assertReadings(registry, MAP_NAME, "imap", 1, mapUpdated);
        assertReadings(registry, CACHE_NAME, "jcache", 1, cacheUpdated);

        mapStats.set(null);
        cacheStats.set(null);
        assertReadings(registry, MAP_NAME, "imap", 0, ZERO);
        assertReadings(registry, CACHE_NAME, "jcache", 0, ZERO);

        cacheStats.set(nearCacheStats(cacheUpdated));
        closed.set(true);
        assertReadings(registry, CACHE_NAME, "jcache", 0, ZERO);
        closed.set(false);
        unavailable.set(true);
        assertReadings(registry, CACHE_NAME, "jcache", 0, ZERO);
        assertInventory(registry, MAP_NAME, CACHE_NAME, null);
        unavailable.set(false);
        assertReadings(registry, CACHE_NAME, "jcache", 1, cacheUpdated);
        binder.destroy();
        assertInventory(registry, null, null, null);
    }

    @Test
    void swappingHitAndMissReadingsKeepsInventoryButFailsReadingContract() {
        var expected = new Readings(11, 13, 17, 19, 23, 29, 3071);
        var swapped = new Readings(expected.misses(), expected.hits(), expected.invalidations(),
                expected.evictions(), expected.expirations(), expected.entries(), expected.bytes());
        var map = distributedMap(MAP_NAME, () -> nearCacheStats(swapped));
        var binder = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(new AtomicReference<>(), List.of(map)));
        var registry = newRegistry();
        binder.bindTo(registry);

        assertInventory(registry, MAP_NAME, null, null);
        var failure = assertThrows(AssertionError.class,
                () -> assertReadings(registry, MAP_NAME, "imap", 1, expected));
        assertTrue(failure.getMessage().contains(PREFIX + "hits"), failure::getMessage);
        binder.destroy();
    }

    @ParameterizedTest(name = "scrape[{0}/{1}]")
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
        var registries = IntStream.range(0, registryCount).mapToObj(i -> newRegistry()).toList();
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

    @ParameterizedTest(name = "lateDestroy[{0}]")
    @ValueSource(strings = {"imap", "jcache"})
    void lateDestroyRetainsReplacementAndDuplicateCreationKeepsTheSameMeters(String kind) {
        var listener = new AtomicReference<DistributedObjectListener>();
        var live = new ArrayList<DistributedObject>();
        var binder = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(listener, live));
        var registries = List.of(newRegistry(), newRegistry());
        registries.forEach(binder::bindTo);
        var old = distributedTarget(kind, CACHE_NAME, 1);
        var next = distributedTarget(kind, CACHE_NAME, 2);
        listener.get().distributedObjectCreated(createdEvent(old));
        live.add(next);
        listener.get().distributedObjectCreated(createdEvent(next));
        var registered = registries.stream().map(MeterRegistry::getMeters).toList();
        listener.get().distributedObjectCreated(createdEvent(next));
        listener.get().distributedObjectDestroyed(destroyedEvent(old));
        for (int i = 0; i < registries.size(); i++) {
            var registry = registries.get(i);
            assertTargetInventory(registry, CACHE_NAME, kind);
            for (Meter meter : registered.get(i)) {
                assertSame(meter, registry.find(meter.getId().getName()).tags(meter.getId().getTags()).meter());
            }
            assertEquals(2, meter(registry, CACHE_NAME, kind, "hits").functionCounter().count());
        }
        live.clear();
        listener.get().distributedObjectDestroyed(destroyedEvent(next));
        registries.forEach(registry -> assertInventory(registry, null, null, null));
        binder.destroy();
    }

    @ParameterizedTest(name = "ownership[{0}/{1}]")
    @CsvSource({"imap,false", "imap,true", "jcache,false", "jcache,true"})
    void leavesApplicationMetersAloneOnTargetRemovalAndShutdown(String kind, boolean shutdown) {
        var listener = new AtomicReference<DistributedObjectListener>();
        var binder = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(listener, List.of()));
        var first = newRegistry();
        var second = newRegistry();
        binder.bindTo(first);
        binder.bindTo(second);
        var target = distributedTarget(kind, CACHE_NAME, 1);
        var external = Gauge.builder(METRIC_NAME, () -> 9)
                .tags("cache", CACHE_NAME, "kind", kind).register(first);
        listener.get().distributedObjectCreated(createdEvent(target));
        assertTargetInventory(first, CACHE_NAME, kind);
        assertTargetInventory(second, CACHE_NAME, kind);
        assertSame(external, meter(first, CACHE_NAME, kind, "enabled").gauge());
        second.remove(meter(second, CACHE_NAME, kind, "enabled").gauge());
        var replacement = Gauge.builder(METRIC_NAME, () -> 3)
                .tags("cache", CACHE_NAME, "kind", kind).register(second);

        if (!shutdown) {
            listener.get().distributedObjectDestroyed(destroyedEvent(target));
            assertOnlyMeter(first, external);
            assertOnlyMeter(second, replacement);
        }
        binder.destroy();
        assertOnlyMeter(first, external);
        assertOnlyMeter(second, replacement);
    }

    @Test
    void filtersExistingAndNewNamesWithExclusionsTakingPrecedence() {
        var listener = new AtomicReference<DistributedObjectListener>();
        var binder = new HazelcastNearCacheMetricsBinder(
                cacheManager(() -> List.of("app-users", "app-temp", "unrelated")),
                hazelcastInstance(listener, List.of(distributedMap("app-temp", 1), distributedMap("other", 1))),
                List.of("app-*"), List.of("*temp"));
        var registry = newRegistry();
        binder.bindTo(registry);
        assertInventory(registry, null, "app-users", null);
        listener.get().distributedObjectCreated(createdEvent(distributedMap("app-orders", 1)));
        for (String kind : List.of("imap", "jcache")) {
            listener.get().distributedObjectCreated(createdEvent(distributedTarget(kind, "app-temp", 1)));
            listener.get().distributedObjectCreated(createdEvent(distributedTarget(kind, "other", 1)));
        }
        assertInventory(registry, "app-orders", "app-users", null);
        binder.destroy();
    }

    @Test
    void removesDestroyedObjectsAndReadsFreshCountersOnRecreation() {
        var listener = new AtomicReference<DistributedObjectListener>();
        var binder = new HazelcastNearCacheMetricsBinder(cacheManager(List::of),
                hazelcastInstance(listener, List.of()));
        var first = newRegistry();
        var second = newRegistry();
        binder.bindTo(first);
        binder.bindTo(second);
        var registries = List.of(first, second);
        for (int i = 0; i < 10; i++) {
            var map = distributedMap(CACHE_NAME, i);
            var cache = distributedTarget("jcache", CACHE_NAME, 10 - i);
            listener.get().distributedObjectCreated(createdEvent(map));
            listener.get().distributedObjectCreated(createdEvent(cache));
            for (var registry : registries) {
                var hits = meter(registry, CACHE_NAME, "imap", "hits").functionCounter();
                var cacheHits = meter(registry, CACHE_NAME, "jcache", "hits").functionCounter();
                binder.bindTo(registry);
                assertInventory(registry, CACHE_NAME, CACHE_NAME, null);
                assertSame(hits, meter(registry, CACHE_NAME, "imap", "hits").functionCounter());
                assertSame(cacheHits, meter(registry, CACHE_NAME, "jcache", "hits").functionCounter());
                assertEquals(i, hits.count());
                assertEquals(10 - i, cacheHits.count());
            }
            listener.get().distributedObjectDestroyed(destroyedEvent(map));
            registries.forEach(registry -> assertInventory(registry, null, CACHE_NAME, null));
            listener.get().distributedObjectDestroyed(destroyedEvent(cache));
            registries.forEach(registry -> assertInventory(registry, null, null, null));
        }
        var callback = listener.get();
        for (String kind : List.of("imap", "jcache")) {
            callback.distributedObjectCreated(createdEvent(distributedTarget(kind, CACHE_NAME, 1)));
        }
        registries.forEach(registry -> assertInventory(registry, CACHE_NAME, CACHE_NAME, null));
        binder.destroy();
        assertNull(listener.get());
        for (String kind : List.of("imap", "jcache")) {
            callback.distributedObjectCreated(createdEvent(distributedTarget(kind, "late", 1)));
        }
        var lateRegistry = newRegistry();
        binder.bindTo(lateRegistry);
        assertNull(listener.get());
        for (var registry : List.of(first, second, lateRegistry)) {
            assertInventory(registry, null, null, null);
        }
    }

    private static DistributedObjectEvent destroyedEvent(DistributedObject object) {
        String wireName = object instanceof ICache<?, ?> cache ? cache.getPrefixedName() : object.getName();
        return new DistributedObjectEvent(DistributedObjectEvent.EventType.DESTROYED,
                object.getServiceName(), wireName, null, UUID.randomUUID());
    }

    private static DistributedObject distributedMap(String name, long hits) {
        var near = nearCacheStats(new Readings(hits, 0, 0, 0, 0, 0, 0));
        return distributedMap(name, () -> near);
    }

    private static DistributedObject distributedMap(String name, Supplier<NearCacheStats> near) {
        var stats = Proxy.newProxyInstance(LocalMapStats.class.getClassLoader(), new Class<?>[]{LocalMapStats.class},
                (proxy, method, args) -> method.getName().equals("getNearCacheStats") ? near.get() : null);
        return (DistributedObject) Proxy.newProxyInstance(IMap.class.getClassLoader(), new Class<?>[]{IMap.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getServiceName" -> "hz:impl:mapService";
                    case "getLocalMapStats" -> stats;
                    default -> defaultValue(method.getReturnType());
                });
    }

    @ParameterizedTest(name = "initialScan[{0}]")
    @ValueSource(strings = {"imap", "jcache"})
    void registersTargetCreatedDuringInitialScan(String kind) {
        AtomicReference<DistributedObjectListener> listener = new AtomicReference<>();
        DistributedObject target = distributedTarget(kind, CACHE_NAME, 1);
        HazelcastNearCacheMetricsBinder binder = new HazelcastNearCacheMetricsBinder(
                cacheManager(List::of),
                hazelcastInstance(listener, () -> {
                    DistributedObjectListener currentListener = listener.get();
                    assertNotNull(currentListener, "listener must be installed before discovery");
                    currentListener.distributedObjectCreated(createdEvent(target));
                    return List.of();
                })
        );
        SimpleMeterRegistry registry = newRegistry();

        binder.bindTo(registry);

        assertTargetInventory(registry, CACHE_NAME, kind);
        assertEquals(1, meter(registry, CACHE_NAME, kind, "hits").functionCounter().count());
        binder.destroy();
    }

    @Test
    void registersExistingCacheWithEveryBoundRegistry() {
        AtomicReference<DistributedObjectListener> listener = new AtomicReference<>();
        HazelcastNearCacheMetricsBinder binder = new HazelcastNearCacheMetricsBinder(
                cacheManager(() -> List.of(CACHE_NAME)),
                hazelcastInstance(listener, List.of())
        );
        SimpleMeterRegistry firstRegistry = newRegistry();
        SimpleMeterRegistry secondRegistry = newRegistry();

        binder.bindTo(firstRegistry);
        binder.bindTo(secondRegistry);

        for (var registry : List.of(firstRegistry, secondRegistry)) {
            assertInventory(registry, null, CACHE_NAME, null);
            assertReadings(registry, CACHE_NAME, "jcache", 0, ZERO);
        }
        binder.destroy();
    }

    private static void assertTargetInventory(MeterRegistry registry, String name, String kind) {
        assertInventory(registry, kind.equals("imap") ? name : null, kind.equals("jcache") ? name : null, null);
    }

    private static void assertOnlyMeter(MeterRegistry registry, Meter expected) {
        assertEquals(1, registry.getMeters().size());
        assertSame(expected, registry.getMeters().get(0));
    }

    private static void assertReadings(MeterRegistry registry, String name, String kind, int enabled, Readings values) {
        assertEquals(enabled, meter(registry, name, kind, "enabled").gauge().value(), PREFIX + "enabled");
        assertEquals(values.entries(), meter(registry, name, kind, "owned.entries").gauge().value(),
                PREFIX + "owned.entries");
        assertEquals(values.bytes(), meter(registry, name, kind, "owned.entry.memory.bytes").gauge().value(),
                PREFIX + "owned.entry.memory.bytes");
        assertCount(registry, name, kind, "hits", values.hits());
        assertCount(registry, name, kind, "misses", values.misses());
        assertCount(registry, name, kind, "invalidations", values.invalidations());
        assertCount(registry, name, kind, "evictions", values.evictions());
        assertCount(registry, name, kind, "expirations", values.expirations());
    }

    private static void assertCount(MeterRegistry registry, String name, String kind, String suffix, long expected) {
        assertEquals(expected, meter(registry, name, kind, suffix).functionCounter().count(), PREFIX + suffix);
    }

    private static RequiredSearch meter(MeterRegistry registry, String name, String kind, String suffix) {
        return registry.get(PREFIX + suffix).tags("cache", name, "kind", kind);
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

    private static DistributedObject distributedTarget(String kind, String name, long hits) {
        if (kind.equals("imap")) {
            return distributedMap(name, hits);
        }
        var stats = nearCacheStats(new Readings(hits, 0, 0, 0, 0, 0, 0));
        return distributedCache(name, () -> stats, () -> false);
    }

    private static DistributedObject distributedCache(String cacheName, Supplier<NearCacheStats> near,
                                                      BooleanSupplier closed) {
        var stats = Proxy.newProxyInstance(CacheStatistics.class.getClassLoader(), new Class<?>[]{CacheStatistics.class},
                (proxy, method, args) -> method.getName().equals("getNearCacheStatistics") ? near.get() : null);
        return (DistributedObject) Proxy.newProxyInstance(
                ICache.class.getClassLoader(),
                new Class<?>[]{ICache.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> cacheName;
                    case "getPrefixedName" -> "wire:" + cacheName;
                    case "getServiceName" -> "hz:impl:cacheService";
                    case "getLocalCacheStatistics" -> stats;
                    case "isClosed" -> closed.getAsBoolean();
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private static NearCacheStats nearCacheStats(Readings values) {
        return (NearCacheStats) Proxy.newProxyInstance(
                NearCacheStats.class.getClassLoader(), new Class<?>[]{NearCacheStats.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHits" -> values.hits();
                    case "getMisses" -> values.misses();
                    case "getInvalidations" -> values.invalidations();
                    case "getEvictions" -> values.evictions();
                    case "getExpirations" -> values.expirations();
                    case "getOwnedEntryCount" -> values.entries();
                    case "getOwnedEntryMemoryCost" -> values.bytes();
                    default -> throw new AssertionError("Unexpected Near Cache statistic: " + method.getName());
                });
    }

    private record Readings(long hits, long misses, long invalidations, long evictions, long expirations,
                            long entries, long bytes) {}

    private static HazelcastInstance hazelcastInstance(
            AtomicReference<DistributedObjectListener> listener,
            Collection<DistributedObject> distributedObjects) {
        return hazelcastInstance(listener, () -> distributedObjects);
    }

    private static HazelcastInstance hazelcastInstance(
            AtomicReference<DistributedObjectListener> listener,
            Supplier<Collection<DistributedObject>> distributedObjects) {
        return hazelcastInstance(listener, distributedObjects, () -> {});
    }

    private static HazelcastInstance hazelcastInstance(
            AtomicReference<DistributedObjectListener> listener,
            Supplier<Collection<DistributedObject>> distributedObjects, Runnable onListenerAdded) {
        UUID listenerId = UUID.randomUUID();
        return (HazelcastInstance) Proxy.newProxyInstance(
                HazelcastInstance.class.getClassLoader(),
                new Class<?>[]{HazelcastInstance.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "addDistributedObjectListener" -> {
                        assertTrue(listener.compareAndSet(null, (DistributedObjectListener) args[0]),
                                "listener already installed");
                        onListenerAdded.run();
                        yield listenerId;
                    }
                    case "getDistributedObjects" -> distributedObjects.get();
                    case "getMap", "getDistributedObject" ->
                            throw new AssertionError("metrics must not create distributed objects");
                    case "removeDistributedObjectListener" -> {
                        assertEquals(listenerId, args[0]);
                        assertNotNull(listener.getAndSet(null), "no listener installed");
                        yield true;
                    }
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
