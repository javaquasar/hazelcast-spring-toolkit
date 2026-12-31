package direct;

import com.hazelcast.cache.ICache;
import com.hazelcast.client.cache.impl.HazelcastClientCachingProvider;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import javax.cache.CacheManager;
import javax.cache.configuration.MutableConfiguration;

import static direct.Evidence.require;
import static direct.NearCacheSupport.CACHE;
import static direct.NearCacheSupport.MAP;

public final class CombinedProbe {
    public static void main(String[] args) throws Exception {
        Evidence.origins(HazelcastNearCacheMetricsBinder.class, args, false, true);
        String cluster = "direct-combined-" + args[0];
        String mapHits;
        String cacheHits;
        var member = NearCacheSupport.member(cluster);
        try {
            member.getMap(MAP).put("key", "value");
            var client = NearCacheSupport.client(member, cluster);
            var registry = new SimpleMeterRegistry();
            try (AutoCloseable closeRegistry = registry::close;
                 var provider = new HazelcastClientCachingProvider(client);
                 CacheManager manager = provider.getCacheManager()) {
                var map = client.<String, String>getMap(MAP);
                var cache = manager.createCache(CACHE, new MutableConfiguration<String, String>()
                        .setTypes(String.class, String.class).setStatisticsEnabled(true));
                cache.put("key", "value");
                var listener = new NearCacheSupport.ListenerCheck();
                var binder = new HazelcastNearCacheMetricsBinder(manager, listener.watch(client));
                try {
                    binder.bindTo(registry);
                    require(registry.getMeters().size() == 16, "Unexpected combined meter inventory");
                    mapHits = NearCacheSupport.measure(registry, MAP, "imap", () -> map.getLocalMapStats().getNearCacheStats().getHits(),
                            () -> require("value".equals(map.get("key")), "Unexpected IMap value"));
                    var hazelcastCache = cache.unwrap(ICache.class);
                    cacheHits = NearCacheSupport.measure(registry, CACHE, "jcache",
                            () -> hazelcastCache.getLocalCacheStatistics().getNearCacheStatistics().getHits(),
                            () -> require("value".equals(cache.get("key")), "Unexpected JCache value"));
                } finally {
                    binder.destroy();
                }
                listener.verify(registry);
            } finally {
                client.shutdown();
            }
        } finally {
            member.shutdown();
        }
        System.out.println("DIRECT_BINDER_OK " + args[0] + " CombinedProbe " + mapHits + " " + cacheHits);
    }
}
