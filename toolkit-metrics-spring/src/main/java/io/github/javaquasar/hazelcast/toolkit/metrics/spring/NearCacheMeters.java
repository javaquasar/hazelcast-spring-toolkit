package io.github.javaquasar.hazelcast.toolkit.metrics.spring;

import com.hazelcast.core.DistributedObject;
import com.hazelcast.core.DistributedObjectEvent;
import com.hazelcast.core.DistributedObjectListener;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.nearcache.NearCacheStats;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import org.springframework.util.PatternMatchUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/** Shared discovery and ownership. Optional cache types stay in the combined binder. */
class NearCacheMeters {
    private static final String METRIC_PREFIX = "hazelcast.toolkit.near.cache";

    private final HazelcastInstance hazelcastInstance;
    private final Predicate<String> nameFilter;
    private final Set<MeterRegistry> registries = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Key, Target> targets = new HashMap<>();
    private UUID listenerId;
    private DistributedObjectListener listener;
    private boolean closed;

    NearCacheMeters(HazelcastInstance hazelcastInstance, List<String> include, List<String> exclude) {
        this.hazelcastInstance = hazelcastInstance;
        String[] included = include.toArray(String[]::new);
        String[] excluded = exclude.toArray(String[]::new);
        this.nameFilter = name -> (included.length == 0 || PatternMatchUtils.simpleMatch(included, name))
                && !PatternMatchUtils.simpleMatch(excluded, name);
    }

    void bindTo(MeterRegistry registry) {
        UUID failedListener = null;
        try {
            synchronized (this) {
                if (closed) {
                    return;
                }
                if (registries.contains(registry)) {
                    // Retry only targets that failed during a dynamic creation event.
                    targets.forEach((key, target) -> {
                        if (!target.meters.containsKey(registry)) {
                            target.bind(key, registry, existingMeters(registry));
                        }
                    });
                    return;
                }
                try {
                    if (listenerId == null) {
                        discover();
                    }
                    Set<Meter> existing = existingMeters(registry);
                    targets.forEach((key, target) -> target.bind(key, registry, existing));
                    registries.add(registry);
                } catch (RuntimeException failure) {
                    for (Target target : targets.values()) {
                        target.removeFrom(registry, failure);
                    }
                    if (registries.isEmpty()) {
                        failedListener = listenerId;
                        listenerId = null;
                        listener = null;
                        targets.clear();
                    }
                    throw failure;
                }
            }
        } catch (RuntimeException failure) {
            if (failedListener != null) {
                detach(failedListener, failure);
            }
            throw failure;
        }
    }

    private void discover() {
        listener = new DistributedObjectListener() {
            @Override
            public void distributedObjectCreated(DistributedObjectEvent event) {
                synchronized (NearCacheMeters.this) {
                    if (listener == this) {
                        register(event.getDistributedObject());
                    }
                }
            }

            @Override
            public void distributedObjectDestroyed(DistributedObjectEvent event) {
                synchronized (NearCacheMeters.this) {
                    if (listener == this) {
                        unregister(event.getServiceName(), event.getObjectName().toString());
                    }
                }
            }
        };
        listenerId = hazelcastInstance.addDistributedObjectListener(listener);
        for (DistributedObject object : hazelcastInstance.getDistributedObjects()) {
            register(object);
        }
        discoverCaches();
    }

    void discoverCaches() {
        // Only the combined binder discovers caches through a manager.
    }

    void registerOther(DistributedObject object, String name, String service) {
        // Ignore non-map objects unless the combined binder recognizes them.
    }

    final boolean needsCache(String name) {
        return nameFilter.test(name) && !targets.containsKey(new Key("jcache", name));
    }

    final void installCache(String name, String service, String wireName, Object source, Supplier<NearCacheStats> stats) {
        install(new Key("jcache", name), new Target(service, wireName, source, stats));
    }

    private static Set<Meter> existingMeters(MeterRegistry registry) {
        Set<Meter> existing = Collections.newSetFromMap(new IdentityHashMap<>());
        registry.forEachMeter(meter -> {
            if (meter.getId().getName().startsWith(METRIC_PREFIX + ".")) {
                existing.add(meter);
            }
        });
        return existing;
    }

    private void register(DistributedObject object) {
        if (closed || !nameFilter.test(object.getName())) {
            return;
        }
        String name = object.getName();
        String service = object.getServiceName();
        if (object instanceof IMap<?, ?> map) {
            install(new Key("imap", name), new Target(service, name, map,
                    () -> map.getLocalMapStats().getNearCacheStats()));
        } else {
            registerOther(object, name, service);
        }
    }

    private void install(Key key, Target target) {
        Target previous = targets.get(key);
        if (previous != null && previous.source == target.source) {
            return;
        }
        targets.put(key, target);
        if (previous != null) {
            target.replaced = true;
            previous.remove();
        }
        RuntimeException failure = null;
        for (MeterRegistry registry : registries) {
            try {
                target.bind(key, registry, existingMeters(registry));
            } catch (RuntimeException conflict) {
                failure = accumulate(failure, conflict);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private void unregister(String service, String objectName) {
        // Hazelcast throws if getDistributedObject() is called on a destroy event.
        boolean cache = service.toLowerCase(Locale.ROOT).contains("cache");
        Key key = new Key(cache ? "jcache" : "imap", objectName);
        Target target = targets.get(key);
        if (cache && target == null) {
            for (var entry : targets.entrySet()) {
                if (entry.getKey().kind.equals("jcache") && objectName.equals(entry.getValue().wireName)) {
                    key = entry.getKey();
                    target = entry.getValue();
                    break;
                }
            }
        }
        if (target != null && (target.service == null || service.equals(target.service))) {
            // Destroy events identify names only. Check a replacement against the
            // live view when its predecessor's destroy may have arrived late.
            if (target.replaced && hazelcastInstance.getDistributedObjects().stream().anyMatch(target::matches)) {
                return;
            }
            targets.remove(key);
            target.remove();
        }
    }

    void destroy() {
        UUID id;
        RuntimeException failure = null;
        synchronized (this) {
            closed = true;
            id = listenerId;
            listenerId = null;
            listener = null;
            for (Target target : targets.values()) {
                failure = target.removeAll(failure);
            }
            targets.clear();
            registries.clear();
        }
        if (id != null) {
            failure = detach(id, failure);
        }
        if (failure != null) {
            throw failure;
        }
    }

    private RuntimeException detach(UUID id, RuntimeException failure) {
        try {
            hazelcastInstance.removeDistributedObjectListener(id);
            return failure;
        } catch (RuntimeException cleanup) {
            return accumulate(failure, cleanup);
        }
    }

    private static RuntimeException accumulate(RuntimeException failure, RuntimeException next) {
        if (failure == null) {
            return next;
        }
        if (next != failure) {
            failure.addSuppressed(next);
        }
        return failure;
    }

    private record Key(String kind, String name) {}

    private static final class Target {
        private final String service;
        private final String wireName;
        private final Object source;
        private boolean replaced;
        private final Supplier<NearCacheStats> stats;
        private final Map<MeterRegistry, List<Meter>> meters = new IdentityHashMap<>();

        Target(String service, String wireName, Object source, Supplier<NearCacheStats> stats) {
            this.service = service;
            this.wireName = wireName;
            this.source = source;
            this.stats = stats;
        }

        boolean matches(DistributedObject object) {
            return object == source;
        }

        double read(ToLongFunction<NearCacheStats> extractor) {
            try {
                NearCacheStats current = stats.get();
                return current == null ? 0 : extractor.applyAsLong(current);
            } catch (RuntimeException unavailable) {
                // A concurrent destroy or cache manager shutdown can invalidate the proxy.
                return 0;
            }
        }

        void bind(Key key, MeterRegistry registry, Set<Meter> existing) {
            Tags tags = Tags.of("cache", key.name, "kind", key.kind);
            List<Meter> owned = new ArrayList<>(8);
            try {
                owned.add(gauge(registry, tags, "enabled", ignored -> 1));
                owned.add(counter(registry, tags, "hits", NearCacheStats::getHits));
                owned.add(counter(registry, tags, "misses", NearCacheStats::getMisses));
                owned.add(counter(registry, tags, "invalidations", NearCacheStats::getInvalidations));
                owned.add(counter(registry, tags, "evictions", NearCacheStats::getEvictions));
                owned.add(counter(registry, tags, "expirations", NearCacheStats::getExpirations));
                owned.add(gauge(registry, tags, "owned.entries", NearCacheStats::getOwnedEntryCount));
                owned.add(gauge(registry, tags, "owned.entry.memory.bytes", NearCacheStats::getOwnedEntryMemoryCost));
            } catch (RuntimeException failure) {
                owned.removeIf(existing::contains);
                meters.put(registry, owned);
                removeFrom(registry, failure);
                throw failure;
            }
            owned.removeIf(existing::contains);
            meters.put(registry, owned);
        }

        private Meter gauge(MeterRegistry registry, Tags tags, String suffix, ToLongFunction<NearCacheStats> read) {
            return Gauge.builder(METRIC_PREFIX + "." + suffix, this, target -> target.read(read))
                    .tags(tags).register(registry);
        }

        private Meter counter(MeterRegistry registry, Tags tags, String suffix, ToLongFunction<NearCacheStats> read) {
            return FunctionCounter.builder(METRIC_PREFIX + "." + suffix, this, target -> target.read(read))
                    .tags(tags).register(registry);
        }

        void remove() {
            RuntimeException failure = removeAll(null);
            if (failure != null) {
                throw failure;
            }
        }

        RuntimeException removeAll(RuntimeException failure) {
            for (MeterRegistry registry : List.copyOf(meters.keySet())) {
                failure = removeFrom(registry, failure);
            }
            return failure;
        }

        RuntimeException removeFrom(MeterRegistry registry, RuntimeException failure) {
            List<Meter> owned = meters.remove(registry);
            if (owned != null) {
                for (Meter meter : owned) {
                    try {
                        // Micrometer removes by ID. An earlier callback may have replaced this meter.
                        registry.forEachMeter(current -> {
                            if (current == meter) {
                                registry.remove(meter);
                            }
                        });
                    } catch (RuntimeException cleanup) {
                        failure = accumulate(failure, cleanup);
                    }
                }
            }
            return failure;
        }
    }
}
