package io.github.javaquasar.hazelcast.toolkit.metrics.test;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Raw Micrometer IDs, before exporter naming conventions or application filters. */
public final class MeterContract {
    private static final String NEAR = "hazelcast.toolkit.near.cache.";
    private static final String HIBERNATE = "hazelcast.toolkit.hibernate.";

    private MeterContract() {
    }

    record Row(String name, Map<String, String> tags, Meter.Type type, Class<?> instrument) {
        Row {
            tags = new TreeMap<>(tags);
        }

        static Row capture(Meter meter) {
            var id = meter.getId();
            var tags = id.getTags().stream().collect(Collectors.toMap(t -> t.getKey(), t -> t.getValue()));
            // Both Counter and FunctionCounter report COUNTER. Only the latter reads the source.
            Class<?> instrument = meter instanceof Gauge ? Gauge.class :
                    meter instanceof FunctionCounter ? FunctionCounter.class : meter.getClass();
            return new Row(id.getName(), tags, id.getType(), instrument);
        }
    }

    private static void near(List<Row> rows, String cache, String kind) {
        var tags = Map.of("cache", cache, "kind", kind);
        for (String suffix : List.of("enabled", "owned.entries", "owned.entry.memory.bytes")) {
            rows.add(new Row(NEAR + suffix, tags, Meter.Type.GAUGE, Gauge.class));
        }
        for (String suffix : List.of("hits", "misses", "invalidations", "evictions", "expirations")) {
            rows.add(new Row(NEAR + suffix, tags, Meter.Type.COUNTER, FunctionCounter.class));
        }
    }

    private static void hibernate(List<Row> rows, String factory) {
        var tags = Map.of("regionFactory", factory);
        for (String family : List.of("l2.", "query.cache.")) {
            for (String operation : List.of("hit", "miss", "put")) {
                rows.add(new Row(HIBERNATE + family + operation + ".count", tags,
                        Meter.Type.COUNTER, FunctionCounter.class));
            }
        }
        rows.add(new Row(HIBERNATE + "statistics.enabled", tags, Meter.Type.GAUGE, Gauge.class));
    }

    /** In a dedicated registry, null means that the entire family must be absent. */
    public static void assertInventory(MeterRegistry registry, String map, String jcache, String regionFactory) {
        List<Row> expected = new ArrayList<>();
        if (map != null) near(expected, map, "imap");
        if (jcache != null) near(expected, jcache, "jcache");
        if (regionFactory != null) hibernate(expected, regionFactory);
        assertRows(expected, capture(registry));
    }

    public static void assertNearCache(MeterRegistry registry, String cache, String kind) {
        List<Row> expected = new ArrayList<>();
        near(expected, cache, kind);
        // Live fixtures use distinct target names. Do not filter away an unexpected kind.
        assertRows(expected, capture(registry).stream()
                .filter(row -> row.name.startsWith(NEAR) && cache.equals(row.tags.get("cache"))).toList());
        double enabled = registry.get(NEAR + "enabled").tags("cache", cache, "kind", kind).gauge().value();
        if (enabled != 0.0 && enabled != 1.0) {
            throw new AssertionError("Expected a binary Near Cache enabled gauge");
        }
    }

    public static void assertHibernate(MeterRegistry registry, String regionFactory) {
        List<Row> expected = new ArrayList<>();
        hibernate(expected, regionFactory);
        assertRows(expected, capture(registry).stream().filter(row -> row.name.startsWith(HIBERNATE)).toList());
    }

    static List<Row> capture(MeterRegistry registry) {
        return registry.getMeters().stream().map(Row::capture).toList();
    }

    static void assertRows(List<Row> expected, List<Row> actual) {
        var missing = new ArrayList<>(expected);
        var unexpected = new ArrayList<Row>();
        for (Row row : actual) {
            if (!missing.remove(row)) unexpected.add(row);
        }
        if (!missing.isEmpty() || !unexpected.isEmpty()) {
            missing.sort(Comparator.comparing(Row::toString));
            unexpected.sort(Comparator.comparing(Row::toString));
            throw new AssertionError("Missing meters: " + missing + "; unexpected meters: " + unexpected);
        }
    }
}
