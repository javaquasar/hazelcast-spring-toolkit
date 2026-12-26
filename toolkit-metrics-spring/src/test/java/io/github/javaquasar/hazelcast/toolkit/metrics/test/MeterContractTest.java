package io.github.javaquasar.hazelcast.toolkit.metrics.test;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.github.javaquasar.hazelcast.toolkit.metrics.test.MeterContract.Row;
import static io.github.javaquasar.hazelcast.toolkit.metrics.test.MeterContract.assertRows;
import static io.github.javaquasar.hazelcast.toolkit.metrics.test.MeterContract.capture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MeterContractTest {
    private static final String MEMORY = "hazelcast.toolkit.near.cache.owned.entry.memory.bytes";
    private static final String HITS = "hazelcast.toolkit.hibernate.l2.hit.count";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @AfterEach
    void closeRegistry() {
        registry.close();
    }

    @Test
    void renamePreservesCountButBreaksQueries() {
        Gauge.builder(MEMORY, () -> 9).tags("kind", "imap", "cache", "orders").register(registry);
        var before = capture(registry);
        Row memory = before.get(0);
        var renamed = List.of(new Row(MEMORY.replace("entry.", ""), memory.tags(),
                memory.type(), memory.instrument()));
        assertEquals(before.size(), renamed.size());
        var error = assertThrows(AssertionError.class, () -> assertRows(before, renamed));
        assertTrue(error.getMessage().contains(MEMORY));
        assertTrue(error.getMessage().contains(renamed.get(0).name()));
    }

    @Test
    void ignoresOrderButRejectsChangedTagsAndMultiplicity() {
        Gauge.builder(MEMORY, () -> 9).tags("kind", "imap", "cache", "orders").register(registry);
        FunctionCounter.builder(HITS, 3L, Long::doubleValue).tag("regionFactory", "JCACHE").register(registry);
        var actual = capture(registry);
        var gauge = new Row(MEMORY, Map.of("cache", "orders", "kind", "imap"), Meter.Type.GAUGE, Gauge.class);
        var counter = new Row(HITS, Map.of("regionFactory", "JCACHE"), Meter.Type.COUNTER, FunctionCounter.class);
        assertRows(List.of(gauge, counter), actual);
        assertRows(List.of(counter, gauge), actual);
        assertThrows(AssertionError.class, () -> assertRows(actual, List.of(gauge)));
        assertThrows(AssertionError.class, () -> assertRows(actual, List.of(gauge, counter, counter)));
        for (var tags : List.of(Map.of("cache", "orders", "kind", "imap", "node", "extra"),
                Map.of("cache", "orders", "type", "imap"), Map.of("cache", "orders", "kind", "jcache"))) {
            var changed = new Row(MEMORY, tags, gauge.type(), gauge.instrument());
            assertThrows(AssertionError.class, () -> assertRows(actual, List.of(changed, counter)));
        }
        var other = new Row(HITS, Map.of("regionFactory", "HAZELCAST"), counter.type(), counter.instrument());
        assertThrows(AssertionError.class, () -> assertRows(actual, List.of(gauge, other)));
    }

    @Test
    void liveTargetRejectsAnExtraKindAndInvalidGauge() {
        String prefix = "hazelcast.toolkit.near.cache.";
        String[] tags = {"cache", "orders", "kind", "imap"};
        var enabled = new java.util.concurrent.atomic.AtomicReference<>(1.0);
        Gauge.builder(prefix + "enabled", enabled::get).tags(tags).register(registry);
        Gauge.builder(prefix + "owned.entries", () -> 1).tags(tags).register(registry);
        Gauge.builder(MEMORY, () -> 1).tags(tags).register(registry);
        for (String suffix : List.of("hits", "misses", "invalidations", "evictions", "expirations")) {
            FunctionCounter.builder(prefix + suffix, 1L, Long::doubleValue).tags(tags).register(registry);
        }
        MeterContract.assertNearCache(registry, "orders", "imap");
        var extra = Gauge.builder(MEMORY, () -> 1).tags("cache", "orders", "kind", "wrong").register(registry);
        assertThrows(AssertionError.class, () -> MeterContract.assertNearCache(registry, "orders", "imap"));
        registry.remove(extra);
        enabled.set(Double.NaN);
        assertThrows(AssertionError.class, () -> MeterContract.assertNearCache(registry, "orders", "imap"));
    }

    @Test
    void distinguishesGaugesAndBothKindsOfCounter() {
        var expected = new Row(HITS, Map.of(), Meter.Type.COUNTER, FunctionCounter.class);
        Counter.builder(HITS).register(registry);
        assertEquals(expected.type(), capture(registry).get(0).type());
        assertThrows(AssertionError.class, () -> assertRows(List.of(expected), capture(registry)));
        registry.clear();
        Gauge.builder(HITS, () -> 3).register(registry);
        assertThrows(AssertionError.class, () -> assertRows(List.of(expected), capture(registry)));
    }
}
