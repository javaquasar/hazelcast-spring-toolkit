package upgrade.callers;

import com.hazelcast.core.DistributedObjectListener;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.map.LocalMapStats;
import com.hazelcast.nearcache.NearCacheStats;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.util.PatternMatchUtils;

import javax.cache.CacheManager;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;

import static upgrade.callers.Evidence.equal;

final class Probe {
    static final List<String> INCLUDE = List.of("orders-*");
    static final List<String> EXCLUDE = List.of("orders-skip");
    static final String ALIAS = "west-1";
    private static final String PREFIX = "hazelcast.toolkit.near.cache.";
    private static final Set<String> METERS = Set.of("enabled", "hits", "misses", "invalidations",
            "evictions", "expirations", "owned.entries", "owned.entry.memory.bytes");

    @FunctionalInterface
    interface Combined<T> {
        T create(CacheManager c, HazelcastInstance h, List<String> include, List<String> exclude);
    }

    @FunctionalInterface
    interface TaggedCombined<T> {
        T create(CacheManager c, HazelcastInstance h, List<String> include, List<String> exclude, String alias);
    }

    @FunctionalInterface
    interface MapOnly<T> {
        T create(HazelcastInstance h, List<String> include, List<String> exclude);
    }

    @FunctionalInterface
    interface TaggedMapOnly<T> {
        T create(HazelcastInstance h, List<String> include, List<String> exclude, String alias);
    }

    static void run(String[] args, Class<?> entry, Class<?> owner, boolean filtered, boolean tagged,
                    BiFunction<Fixture, String, MeterBinder> direct,
                    BiFunction<Fixture, String, MeterBinder> reference) throws Exception {
        var evidence = new Evidence(args, entry);
        for (Class<?> type : List.of(owner, Probe.class, HazelcastInstance.class, IMap.class, NearCacheStats.class,
                MeterBinder.class, SimpleMeterRegistry.class, CacheManager.class, DisposableBean.class,
                PatternMatchUtils.class)) {
            evidence.origin(type);
        }
        String alias = tagged ? ALIAS : null;
        exercise(evidence, "direct", owner, filtered, alias, direct);
        exercise(evidence, "reference", owner, filtered, alias, reference);
        if (tagged) {
            reject(evidence, "direct.nullAlias", direct, null);
            reject(evidence, "direct.malformedAlias", direct, "West_1");
            reject(evidence, "reference.nullAlias", reference, null);
            reject(evidence, "reference.malformedAlias", reference, "West_1");
        }
        evidence.write(args);
    }

    private static void reject(Evidence evidence, String key, BiFunction<Fixture, String, MeterBinder> call,
                               String alias) throws Exception {
        var fixture = new Fixture();
        MeterBinder binder;
        try {
            binder = call.apply(fixture, alias);
        } catch (IllegalArgumentException rejected) {
            // Only exceptions thrown by construction count; cleanup is not an alias check.
            equal(0, fixture.added, "invalid alias listener registration");
            if (rejected.getClass() != IllegalArgumentException.class) {
                throw rejected;
            }
            evidence.put(key, rejected.getClass().getSimpleName());
            return;
        }
        ((DisposableBean) binder).destroy();
        throw new AssertionError("Accepted invalid alias: " + key);
    }

    private static void exercise(Evidence evidence, String key, Class<?> owner, boolean filtered, String alias,
                                 BiFunction<Fixture, String, MeterBinder> call) throws Exception {
        var fixture = new Fixture();
        var registry = new SimpleMeterRegistry();
        try {
            var applicationMeter = registry.counter("upgrade.application");
            MeterBinder binder = call.apply(fixture, alias);
            equal(owner, binder.getClass(), "binder type");
            try {
                binder.bindTo(registry);
                var ids = new TreeMap<String, Set<String>>();
                for (Meter meter : registry.getMeters()) {
                    if (meter == applicationMeter) continue;
                    var id = meter.getId();
                    if (!id.getName().startsWith(PREFIX)) throw new AssertionError("Unexpected meter: " + id);
                    equal("imap", id.getTag("kind"), "meter kind");
                    equal(alias, id.getTag("client"), "client tag");
                    equal(alias == null ? 2 : 3, id.getTags().size(), "tag count");
                    if (!ids.computeIfAbsent(id.getTag("cache"), ignored -> new java.util.HashSet<>())
                            .add(id.getName().substring(PREFIX.length()))) {
                        throw new AssertionError("Duplicate meter: " + id);
                    }
                }
                equal(filtered ? Set.of("orders-keep") : Set.of("orders-keep", "orders-skip", "other"),
                        ids.keySet(), "selected maps");
                ids.values().forEach(names -> equal(METERS, names, "meter inventory"));
                var enabled = registry.get(PREFIX + "enabled").tag("cache", "orders-keep").gauge();
                var hits = registry.get(PREFIX + "hits").tag("cache", "orders-keep").functionCounter();
                equal(1.0, enabled.value(), "Near Cache enabled");
                double initial = hits.count();
                fixture.hits = 11L;
                double updated = hits.count();
                equal(7.0, initial, "initial map hits");
                equal(11.0, updated, "live map hits");
                evidence.put(key + ".maps", String.join(",", ids.keySet()));
                evidence.put(key + ".kind", enabled.getId().getTag("kind"));
                evidence.put(key + ".client", Objects.toString(enabled.getId().getTag("client"), "untagged"));
                evidence.put(key + ".meters", registry.getMeters().size() - 1);
                evidence.put(key + ".enabled", enabled.value());
                evidence.put(key + ".hits", initial + "," + updated);
            } finally {
                ((DisposableBean) binder).destroy();
            }
            // The pinned 0.17 implementation snapshots meter identities on destroy.
            // Check the shared owned-resource result, not the candidate's cleanup algorithm.
            equal(List.of(applicationMeter), registry.getMeters(), "owned meters removed");
            equal(1, fixture.added, "listener registrations");
            equal(1, fixture.removed, "listener removals");
            equal(null, fixture.listener, "listener released");
            evidence.put(key + ".remaining", registry.getMeters().get(0).getId().getName());
            evidence.put(key + ".listeners", fixture.added + "," + fixture.removed);
        } finally {
            registry.close();
        }
    }

    // Controlled Hazelcast interfaces keep the check synchronous and avoid member ports.
    // Only the binder and registry implement the behavior under test.
    static final class Fixture {
        private final UUID token = UUID.randomUUID();
        private DistributedObjectListener listener;
        private int added;
        private int removed;
        private long hits = 7L;
        private final List<IMap<?, ?>> maps = List.of(map("orders-keep"), map("orders-skip"), map("other"));

        final CacheManager manager = fixture(CacheManager.class, method -> switch (method) {
            case "getCacheNames" -> List.of();
            default -> throw new AssertionError("Unexpected cache manager call: " + method);
        });
        final HazelcastInstance instance = HazelcastInstance.class.cast(Proxy.newProxyInstance(
                HazelcastInstance.class.getClassLoader(), new Class<?>[]{HazelcastInstance.class}, (p, method, args) ->
                        switch (method.getName()) {
                            case "getDistributedObjects" -> maps;
                            case "addDistributedObjectListener" -> {
                                equal(null, listener, "duplicate listener");
                                listener = (DistributedObjectListener) Objects.requireNonNull(args[0]);
                                added++;
                                yield token;
                            }
                            case "removeDistributedObjectListener" -> {
                                equal(token, args[0], "listener token");
                                Objects.requireNonNull(listener);
                                listener = null;
                                removed++;
                                yield true;
                            }
                            default -> throw new AssertionError("Unexpected instance call: " + method);
                        }));

        private IMap<?, ?> map(String name) {
            var near = fixture(NearCacheStats.class, method -> switch (method) {
                case "getHits" -> hits;
                case "getMisses", "getInvalidations", "getEvictions", "getExpirations", "getOwnedEntryCount",
                     "getOwnedEntryMemoryCost" -> 0L;
                default -> throw new AssertionError("Unexpected Near Cache call: " + method);
            });
            var stats = fixture(LocalMapStats.class, method -> switch (method) {
                case "getNearCacheStats" -> near;
                default -> throw new AssertionError("Unexpected map statistics call: " + method);
            });
            return fixture(IMap.class, method -> switch (method) {
                case "getName" -> name;
                case "getServiceName" -> "hz:impl:mapService";
                case "getLocalMapStats" -> stats;
                default -> throw new AssertionError("Unexpected map call: " + method);
            });
        }
    }

    private static <T> T fixture(Class<T> type, Function<String, Object> methods) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> methods.apply(method.getName())));
    }
}
