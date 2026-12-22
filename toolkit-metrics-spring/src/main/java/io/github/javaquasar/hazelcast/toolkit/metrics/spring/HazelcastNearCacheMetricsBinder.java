package io.github.javaquasar.hazelcast.toolkit.metrics.spring;

import com.hazelcast.cache.ICache;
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
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.util.PatternMatchUtils;

import javax.cache.Cache;
import javax.cache.CacheManager;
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

/**
 * Micrometer binder exposing Hazelcast near-cache metrics for both {@link IMap}
 * and JCache / {@link ICache} data structures.
 *
 * <p>The binder registers meters for already existing distributed objects at startup
 * and listens for new distributed objects so runtime-created maps and caches are
 * instrumented automatically.
 *
 * <p>The exported metrics are intentionally primitive counters and gauges rather than
 * precomputed ratios:
 * <ul>
 *   <li>{@code hazelcast.toolkit.near.cache.enabled}</li>
 *   <li>{@code hazelcast.toolkit.near.cache.hits}</li>
 *   <li>{@code hazelcast.toolkit.near.cache.misses}</li>
 *   <li>{@code hazelcast.toolkit.near.cache.invalidations}</li>
 *   <li>{@code hazelcast.toolkit.near.cache.evictions}</li>
 *   <li>{@code hazelcast.toolkit.near.cache.expirations}</li>
 *   <li>{@code hazelcast.toolkit.near.cache.owned.entries}</li>
 *   <li>{@code hazelcast.toolkit.near.cache.owned.entry.memory.bytes}</li>
 * </ul>
 *
 * <p>Tags:
 * <ul>
 *   <li>{@code cache}</li>
 *   <li>{@code kind} = {@code imap} or {@code jcache}</li>
 * </ul>
 */
public class HazelcastNearCacheMetricsBinder implements MeterBinder, DisposableBean {

    private static final String METRIC_PREFIX = "hazelcast.toolkit.near.cache";

    private final CacheManager cacheManager;
    private final HazelcastInstance hazelcastInstance;
    private final Predicate<String> nameFilter;
    private final Set<MeterRegistry> registries = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Key, Target> targets = new HashMap<>();
    private UUID listenerId;
    private boolean closed;

    public HazelcastNearCacheMetricsBinder(CacheManager cacheManager, HazelcastInstance hazelcastInstance) {
        this(cacheManager, hazelcastInstance, List.of(), List.of());
    }

    public HazelcastNearCacheMetricsBinder(CacheManager cacheManager, HazelcastInstance hazelcastInstance,
                                           List<String> include, List<String> exclude) {
        this.cacheManager = cacheManager;
        this.hazelcastInstance = hazelcastInstance;
        String[] included = include.toArray(String[]::new);
        String[] excluded = exclude.toArray(String[]::new);
        this.nameFilter = name -> (included.length == 0 || PatternMatchUtils.simpleMatch(included, name))
                && !PatternMatchUtils.simpleMatch(excluded, name);
    }

    @Override
    public synchronized void bindTo(MeterRegistry registry) {
        if (closed || registries.contains(registry)) {
            return;
        }
        if (listenerId == null) {
            listenerId = hazelcastInstance.addDistributedObjectListener(new DistributedObjectListener() {
                @Override
                public void distributedObjectCreated(DistributedObjectEvent event) {
                    register(event.getDistributedObject());
                }

                @Override
                public void distributedObjectDestroyed(DistributedObjectEvent event) {
                    unregister(event.getServiceName(), event.getObjectName().toString());
                }
            });
            for (DistributedObject object : hazelcastInstance.getDistributedObjects()) {
                register(object);
            }
            for (String name : cacheManager.getCacheNames()) {
                if (nameFilter.test(name) && !targets.containsKey(new Key("jcache", name))) {
                    registerCache(name, null, name, cacheManager.getCache(name));
                }
            }
        }
        Set<Meter> existing = existingMeters(registry);
        registries.add(registry);
        targets.forEach((key, target) -> target.bind(key, registry, existing));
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

    private synchronized void register(DistributedObject object) {
        if (closed || !nameFilter.test(object.getName())) {
            return;
        }
        String name = object.getName();
        String service = object.getServiceName();
        if (object instanceof IMap<?, ?> map) {
            install(new Key("imap", name), new Target(service, name, map,
                    () -> map.getLocalMapStats().getNearCacheStats()));
        } else if (object instanceof ICache<?, ?> || service != null && service.toLowerCase(Locale.ROOT).contains("cache")) {
            if (object instanceof ICache<?, ?> cache) {
                registerCache(name, service, cache.getPrefixedName(), cache);
            } else {
                registerCache(name, service, name, cacheManager.getCache(name));
            }
        }
    }

    private void registerCache(String name, String service, String wireName, Cache<?, ?> cache) {
        install(new Key("jcache", name), new Target(service, wireName, cache, () -> cacheStats(cache)));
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
        registries.forEach(registry -> target.bind(key, registry, existingMeters(registry)));
    }

    private synchronized void unregister(String service, String objectName) {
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

    @Override
    public void destroy() {
        UUID id;
        synchronized (this) {
            closed = true;
            id = listenerId;
            listenerId = null;
            registries.forEach(registry -> {
                Set<Meter> current = existingMeters(registry);
                targets.values().forEach(target -> target.removeFrom(registry, current));
            });
            targets.clear();
            registries.clear();
        }
        if (id != null) {
            hazelcastInstance.removeDistributedObjectListener(id);
        }
    }

    private static NearCacheStats cacheStats(Cache<?, ?> cache) {
        if (cache == null || cache.isClosed()) {
            return null;
        }
        var stats = (cache instanceof ICache<?, ?> hz ? hz : cache.unwrap(ICache.class)).getLocalCacheStatistics();
        return stats == null ? null : stats.getNearCacheStatistics();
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
            meters.put(registry, owned);
            owned.add(gauge(registry, tags, "enabled", ignored -> 1));
            owned.add(counter(registry, tags, "hits", NearCacheStats::getHits));
            owned.add(counter(registry, tags, "misses", NearCacheStats::getMisses));
            owned.add(counter(registry, tags, "invalidations", NearCacheStats::getInvalidations));
            owned.add(counter(registry, tags, "evictions", NearCacheStats::getEvictions));
            owned.add(counter(registry, tags, "expirations", NearCacheStats::getExpirations));
            owned.add(gauge(registry, tags, "owned.entries", NearCacheStats::getOwnedEntryCount));
            owned.add(gauge(registry, tags, "owned.entry.memory.bytes", NearCacheStats::getOwnedEntryMemoryCost));
            owned.removeIf(existing::contains);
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
            meters.keySet().forEach(registry -> removeFrom(registry, existingMeters(registry)));
            meters.clear();
        }

        void removeFrom(MeterRegistry registry, Set<Meter> current) {
            meters.get(registry).stream().filter(current::contains).forEach(registry::remove);
        }
    }
}
