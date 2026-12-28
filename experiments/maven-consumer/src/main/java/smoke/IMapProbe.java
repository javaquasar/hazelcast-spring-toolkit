package smoke;

import com.hazelcast.map.IMap;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static smoke.StarterProbe.loadClass;
import static smoke.StarterProbe.require;
import static smoke.StarterProbe.verifyOrigin;

// The same sources are compiled on the no-core and no-JCache classpaths.
final class IMapProbe {
    static final String MAP = "orders";
    static final String BEAN = "hazelcastNearCacheMetricsBinder";
    private static final String METRICS = "io.github.javaquasar.hazelcast.toolkit.metrics.spring.";
    private static final String COMBINED = METRICS + "HazelcastNearCacheMetricsBinder";
    private static final String IMAP_ONLY = METRICS + "HazelcastIMapNearCacheMetricsBinder";
    private static final String CORE = "io.micrometer.core.instrument.";
    private static final String PREFIX = "hazelcast.toolkit.near.cache.";

    private IMapProbe() {
    }

    static void read(IMap<String, String> map) {
        require("value".equals(map.get("key")), "Unexpected value from client IMap");
    }

    static String measure(ConfigurableApplicationContext context, String starter, boolean api,
                          IMap<String, String> map) throws Exception {
        Class<?> registryType = loadClass(StarterProbe.REGISTRY);
        Class<?> binderType = loadClass(StarterProbe.BINDER);
        require(context.getBeanNamesForType(registryType).length == 0, "Unexpected registry bean");
        var binders = context.getBeansOfType(binderType);
        Object binder = binders.get(BEAN);
        require(binder != null && binder.getClass().getName().equals(api ? COMBINED : IMAP_ONLY),
                "Expected " + BEAN + " for api=" + api + ", found " + binders);
        require(binders.values().stream().map(b -> b.getClass().getName())
                        .filter(name -> name.equals(COMBINED) || name.equals(IMAP_ONLY)).count() == 1,
                "Duplicate Near Cache binders: " + binders.keySet());
        verifyOrigin(starter, StarterProbe.factoryType(context, BEAN));
        verifyOrigin("hazelcast-toolkit-metrics-spring", binder.getClass());
        verifyOrigin("hazelcast", map.getClass());

        Class<?> simple = loadClass(CORE + "simple.SimpleMeterRegistry");
        Class<?> counter = loadClass(CORE + "FunctionCounter");
        verifyOrigin("micrometer-core", simple, counter);
        Object registry = simple.getConstructor().newInstance();
        try {
            binderType.getMethod("bindTo", registryType).invoke(binder, registry);
            var meters = registryType.getMethod("getMeters");
            Object hits = verifyMeters((List<?>) meters.invoke(registry), counter);
            var count = counter.getMethod("count");
            long before = map.getLocalMapStats().getNearCacheStats().getHits();
            double first = (double) count.invoke(hits);
            for (int i = 0; i < 5; i++) {
                read(map);
            }
            long after = map.getLocalMapStats().getNearCacheStats().getHits();
            double last = (double) count.invoke(hits);
            require(before >= 0 && after > before && first == before && last == after,
                    "IMap hits " + before + " -> " + after + ", counter " + first + " -> " + last);
            require(verifyMeters((List<?>) meters.invoke(registry), counter) == hits, "Hit counter replaced");
            return MAP + " imap FUNCTION_COUNTER " + before + " " + after + " " + first + " " + last;
        } finally {
            registryType.getMethod("close").invoke(registry);
        }
    }

    private static Object verifyMeters(List<?> meters, Class<?> counter) throws Exception {
        Class<?> meter = loadClass(CORE + "Meter");
        Class<?> idType = loadClass(CORE + "Meter$Id");
        Class<?> gauge = loadClass(CORE + "Gauge");
        verifyOrigin("micrometer-core", meter, idType, gauge);
        var getId = meter.getMethod("getId");
        var getTag = idType.getMethod("getTag", String.class);
        var gauges = Set.of("enabled", "owned.entries", "owned.entry.memory.bytes");
        var missing = new HashSet<>(Set.of("hits", "misses", "invalidations", "evictions", "expirations"));
        missing.addAll(gauges);
        Object hits = null;
        for (Object instrument : meters) {
            Object id = getId.invoke(instrument);
            String name = (String) idType.getMethod("getName").invoke(id);
            require(name.startsWith(PREFIX) && missing.remove(name.substring(PREFIX.length())),
                    "Unexpected or duplicate meter: " + id);
            require(((List<?>) idType.getMethod("getTags").invoke(id)).size() == 2
                            && MAP.equals(getTag.invoke(id, "cache")) && "imap".equals(getTag.invoke(id, "kind")),
                    "Wrong Near Cache tags: " + id);
            boolean isGauge = gauges.contains(name.substring(PREFIX.length()));
            String type = ((Enum<?>) idType.getMethod("getType").invoke(id)).name();
            require(type.equals(isGauge ? "GAUGE" : "COUNTER") && (isGauge ? gauge : counter).isInstance(instrument),
                    "Wrong instrument for " + id + ": " + instrument.getClass());
            if (name.equals(PREFIX + "hits")) {
                hits = instrument;
            }
        }
        require(missing.isEmpty(), "Missing Near Cache meters: " + missing);
        return hits;
    }
}
