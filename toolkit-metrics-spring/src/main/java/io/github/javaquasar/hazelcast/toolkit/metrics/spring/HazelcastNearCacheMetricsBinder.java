package io.github.javaquasar.hazelcast.toolkit.metrics.spring;

import com.hazelcast.cache.ICache;
import com.hazelcast.core.DistributedObject;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.nearcache.NearCacheStats;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.DisposableBean;

import javax.cache.Cache;
import javax.cache.CacheManager;
import java.util.List;
import java.util.Locale;

/**
 * Micrometer binder exposing Hazelcast near-cache metrics for both {@link IMap}
 * and JCache / {@link ICache} data structures.
 *
 * <p>The binder registers meters for already existing distributed objects at startup
 * and listens for new distributed objects so runtime-created maps and caches are
 * instrumented automatically.
 *
 * <p>Cleanup preserves meters already replaced by the application. Do not replace a
 * meter with the same ID concurrently with cleanup: Micrometer removes by ID and
 * cannot atomically check identity and remove the meter.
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
 *   <li>{@code client} only when a logical client ID is supplied</li>
 * </ul>
 */
public class HazelcastNearCacheMetricsBinder implements MeterBinder, DisposableBean {

    private final NearCacheMeters meters;

    public HazelcastNearCacheMetricsBinder(CacheManager cacheManager, HazelcastInstance hazelcastInstance) {
        this(cacheManager, hazelcastInstance, List.of(), List.of());
    }

    public HazelcastNearCacheMetricsBinder(CacheManager cacheManager, HazelcastInstance hazelcastInstance,
                                           List<String> include, List<String> exclude) {
        meters = new CombinedMeters(hazelcastInstance, include, exclude, cacheManager, null);
    }

    /**
     * Adds the {@code client} tag. The logical ID must match {@code [a-z][a-z0-9-]{0,31}}
     * and be unique among Near Cache bindings in each registry.
     */
    public HazelcastNearCacheMetricsBinder(CacheManager cacheManager, HazelcastInstance hazelcastInstance,
                                           List<String> include, List<String> exclude, String clientAlias) {
        meters = new CombinedMeters(hazelcastInstance, include, exclude, cacheManager,
                NearCacheMeters.validateAlias(clientAlias));
    }

    private static final class CombinedMeters extends NearCacheMeters {
        private final CacheManager manager;

        CombinedMeters(HazelcastInstance instance, List<String> include, List<String> exclude, CacheManager manager,
                       String clientAlias) {
            super(instance, include, exclude, clientAlias);
            this.manager = manager;
        }

        @Override
        void discoverCaches() {
            for (String name : manager.getCacheNames()) {
                if (needsCache(name)) {
                    registerCache(name, null, name, manager.getCache(name));
                }
            }
        }

        @Override
        void registerOther(DistributedObject object, String name, String service) {
            if (object instanceof ICache<?, ?> cache) {
                registerCache(name, service, cache.getPrefixedName(), cache);
            } else if (service != null && service.toLowerCase(Locale.ROOT).contains("cache")) {
                registerCache(name, service, name, manager.getCache(name));
            }
        }

        private void registerCache(String name, String service, String wireName, Cache<?, ?> cache) {
            installCache(name, service, wireName, cache, () -> cacheStats(cache));
        }
    }

    private static NearCacheStats cacheStats(Cache<?, ?> cache) {
        if (cache == null || cache.isClosed()) {
            return null;
        }
        var stats = (cache instanceof ICache<?, ?> hz ? hz : cache.unwrap(ICache.class)).getLocalCacheStatistics();
        return stats == null ? null : stats.getNearCacheStatistics();
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        meters.bindTo(registry);
    }

    @Override
    public void destroy() {
        meters.destroy();
    }
}
