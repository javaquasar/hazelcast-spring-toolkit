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
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/** Shared discovery and ownership. Optional cache types stay in the combined binder. */
class NearCacheMeters {
    private static final String METRIC_PREFIX = "hazelcast.toolkit.near.cache.";
    private record Instrument(String suffix, Meter.Type type, ToLongFunction<NearCacheStats> read) {}
    private static final List<Instrument> INSTRUMENTS = List.of(
            new Instrument("enabled", Meter.Type.GAUGE, ignored -> 1),
            new Instrument("hits", Meter.Type.COUNTER, NearCacheStats::getHits),
            new Instrument("misses", Meter.Type.COUNTER, NearCacheStats::getMisses),
            new Instrument("invalidations", Meter.Type.COUNTER, NearCacheStats::getInvalidations),
            new Instrument("evictions", Meter.Type.COUNTER, NearCacheStats::getEvictions),
            new Instrument("expirations", Meter.Type.COUNTER, NearCacheStats::getExpirations),
            new Instrument("owned.entries", Meter.Type.GAUGE, NearCacheStats::getOwnedEntryCount),
            new Instrument("owned.entry.memory.bytes", Meter.Type.GAUGE, NearCacheStats::getOwnedEntryMemoryCost));

    private final HazelcastInstance hazelcastInstance;
    private final String clientAlias;
    private final Predicate<String> nameFilter;
    private final Map<MeterRegistry, NearCacheRegistry> registries = new IdentityHashMap<>();
    private final Map<Key, Target> targets = new HashMap<>();
    private UUID listenerId;
    private DistributedObjectListener listener;
    private boolean closed;

    static String validateAlias(String alias) {
        if (alias == null || !alias.matches("[a-z][a-z0-9-]{0,31}")) {
            throw new IllegalArgumentException("Near Cache client alias must match [a-z][a-z0-9-]{0,31}");
        }
        return alias;
    }

    NearCacheMeters(HazelcastInstance hazelcastInstance, List<String> include, List<String> exclude, String clientAlias) {
        this.hazelcastInstance = hazelcastInstance;
        this.clientAlias = clientAlias;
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
                if (registries.containsKey(registry)) {
                    // Retry only targets that failed during a dynamic creation event.
                    targets.forEach((key, target) -> {
                        if (!target.meters.containsKey(registry)) {
                            target.bind(key, registry);
                        }
                    });
                    return;
                }
                var reservation = NearCacheRegistry.reserve(registry, clientAlias);
                try {
                    checkExistingSchema(registry);
                    if (listenerId == null) {
                        discover();
                    }
                    targets.forEach((key, target) -> target.bind(key, registry));
                    if (closed) {
                        throw new IllegalStateException("Near Cache binder closed during discovery");
                    }
                    registries.put(registry, reservation);
                } catch (RuntimeException | Error failure) {
                    for (Target target : List.copyOf(targets.values())) {
                        target.removeFrom(registry, failure);
                    }
                    reservation.release(clientAlias);
                    if (registries.isEmpty()) {
                        failedListener = listenerId;
                        listenerId = null;
                        listener = null;
                        targets.clear();
                    }
                    throw failure;
                }
            }
        } catch (RuntimeException | Error failure) {
            if (failedListener != null) {
                detach(failedListener, failure);
            }
            throw failure;
        }
    }

    private void checkExistingSchema(MeterRegistry registry) {
        registry.forEachMeter(meter -> {
            Meter.Id id = meter.getId();
            if (!id.getName().startsWith(METRIC_PREFIX) || id.getTag("cache") == null || id.getTag("kind") == null) {
                return;
            }
            String suffix = id.getName().substring(METRIC_PREFIX.length());
            if (INSTRUMENTS.stream().noneMatch(instrument -> instrument.suffix.equals(suffix))) {
                return;
            }
            String existing = id.getTag("client");
            if ((existing == null) != (clientAlias == null)) {
                throw new IllegalStateException("Cannot mix tagged and untagged Near Cache meters in one registry");
            }
            if (existing != null && existing.equals(clientAlias)) {
                throw new IllegalStateException("Near Cache meters already exist for client: " + clientAlias);
            }
        });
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
        if (closed) {
            // A reentrant destroy could not detach the ID until registration returned.
            throw new IllegalStateException("Near Cache binder closed during listener installation");
        }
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
        Throwable failure = null;
        for (MeterRegistry registry : registries.keySet()) {
            try {
                target.bind(key, registry);
            } catch (RuntimeException conflict) {
                failure = accumulate(failure, conflict);
            }
        }
        rethrow(failure);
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
        Throwable failure = null;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            id = listenerId;
            listenerId = null;
            listener = null;
            for (Target target : targets.values()) {
                failure = target.removeAll(failure);
            }
            targets.clear();
            registries.values().forEach(reservation -> reservation.release(clientAlias));
            registries.clear();
        }
        if (id != null) {
            failure = detach(id, failure);
        }
        rethrow(failure);
    }

    private Throwable detach(UUID id, Throwable failure) {
        try {
            hazelcastInstance.removeDistributedObjectListener(id);
            return failure;
        } catch (RuntimeException | Error cleanup) {
            return accumulate(failure, cleanup);
        }
    }

    private static Throwable accumulate(Throwable failure, Throwable next) {
        if (failure == null) {
            return next;
        }
        if (next != failure) {
            failure.addSuppressed(next);
        }
        return failure;
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
    }

    private record Key(String kind, String name) {}

    private final class Target {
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

        void bind(Key key, MeterRegistry registry) {
            Tags base = Tags.of("cache", key.name, "kind", key.kind);
            Tags tags = clientAlias == null ? base : base.and("client", clientAlias);
            List<Meter> owned = new ArrayList<>(INSTRUMENTS.size());
            try {
                for (Instrument instrument : INSTRUMENTS) {
                    String name = METRIC_PREFIX + instrument.suffix;
                    Meter meter = NearCacheRegistry.registerNew(registry, () -> instrument.type == Meter.Type.GAUGE
                            ? Gauge.builder(name, this, t -> t.read(instrument.read)).tags(tags).register(registry)
                            : FunctionCounter.builder(name, this, t -> t.read(instrument.read)).tags(tags).register(registry));
                    if (meter != null) {
                        owned.add(meter);
                    }
                    if (clientAlias != null && (meter == null || !name.equals(meter.getId().getName())
                            || tags.stream().anyMatch(tag -> !tag.getValue().equals(meter.getId().getTag(tag.getKey()))))) {
                        throw new IllegalStateException("Near Cache meter already exists or was filtered: " + name);
                    }
                    if (closed || targets.get(key) != this) {
                        throw new IllegalStateException("Near Cache target detached during registration");
                    }
                }
            } catch (RuntimeException | Error failure) {
                meters.put(registry, owned);
                removeFrom(registry, failure);
                throw failure;
            }
            meters.put(registry, owned);
        }

        void remove() {
            rethrow(removeAll(null));
        }

        Throwable removeAll(Throwable failure) {
            for (MeterRegistry registry : List.copyOf(meters.keySet())) {
                failure = removeFrom(registry, failure);
            }
            return failure;
        }

        Throwable removeFrom(MeterRegistry registry, Throwable failure) {
            List<Meter> owned = meters.remove(registry);
            if (owned != null) {
                for (Meter meter : owned) {
                    try {
                        NearCacheRegistry.removeIfOwned(registry, meter);
                    } catch (RuntimeException | Error cleanup) {
                        failure = accumulate(failure, cleanup);
                    }
                }
            }
            return failure;
        }
    }
}
