package direct;

import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.function.LongSupplier;

final class Evidence {
    static final String PROPERTIES = "io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties";

    static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    static void origin(Class<?> type, String expected) throws Exception {
        var source = type.getProtectionDomain().getCodeSource();
        require(source != null && Path.of(source.getLocation().toURI()).toRealPath().equals(Path.of(expected).toRealPath()),
                "Unexpected code source for " + type.getName() + ": " + source);
    }

    static void origins(Class<?> binder, String[] args, boolean runtime, boolean jcache) throws Exception {
        origin(binder, args[1]);
        origin(HzCompact.class, args[2]);
        if (runtime) {
            origin(Class.forName(PROPERTIES), args[3]);
            origin(Class.forName("io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner"), args[4]);
        } else {
            absent(PROPERTIES);
        }
        if (jcache) {
            origin(Class.forName("javax.cache.CacheManager"), args[runtime ? 5 : 3]);
        } else {
            absent("javax.cache.CacheManager");
        }
    }

    private static void absent(String name) throws Exception {
        try {
            Class.forName(name, false, Evidence.class.getClassLoader());
            throw new AssertionError("Unexpected class: " + name);
        } catch (ClassNotFoundException expected) {
            // Deliberately absent, not a linkage failure inside a present class.
        }
    }

    static void meters(MeterRegistry registry, String prefix, Tags tags, Set<String> gauges, Set<String> counters) {
        var missing = new HashSet<>(gauges);
        missing.addAll(counters);
        for (Meter meter : registry.getMeters()) {
            var id = meter.getId();
            if (!Tags.of(id.getTags()).equals(tags)) continue;
            require(id.getName().startsWith(prefix), "Unexpected meter: " + id);
            String suffix = id.getName().substring(prefix.length());
            require(missing.remove(suffix), "Unexpected or duplicate meter: " + id);
            require(gauges.contains(suffix) ? meter instanceof Gauge : meter instanceof FunctionCounter,
                    "Unexpected meter type: " + id);
        }
        require(missing.isEmpty(), "Missing meter names/tags: " + missing + " / " + tags);
    }

    static String hits(FunctionCounter counter, LongSupplier statistics, Runnable read) {
        long before = statistics.getAsLong();
        require(before >= 0 && counter.count() == before, "Meter did not match initial provider hits");
        read.run();
        long after = statistics.getAsLong();
        require(after > before && counter.count() == after, "Meter did not match increased provider hits");
        return before + " " + after;
    }
}
