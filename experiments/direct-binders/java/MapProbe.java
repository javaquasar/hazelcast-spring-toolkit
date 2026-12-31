package direct;

import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastIMapNearCacheMetricsBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import java.util.List;

import static direct.Evidence.require;
import static direct.NearCacheSupport.MAP;

public final class MapProbe {
    public static void main(String[] args) throws Exception {
        Evidence.origins(HazelcastIMapNearCacheMetricsBinder.class, args, false, false);
        String cluster = "direct-imap-" + args[0];
        String hits;
        var member = NearCacheSupport.member(cluster);
        try {
            member.getMap(MAP).put("key", "value");
            var client = NearCacheSupport.client(member, cluster);
            var registry = new SimpleMeterRegistry();
            try (AutoCloseable closeRegistry = registry::close) {
                var map = client.<String, String>getMap(MAP);
                var listener = new NearCacheSupport.ListenerCheck();
                var binder = new HazelcastIMapNearCacheMetricsBinder(listener.watch(client), List.of(), List.of());
                try {
                    binder.bindTo(registry);
                    require(registry.getMeters().size() == 8, "Unexpected IMap meter inventory");
                    hits = NearCacheSupport.measure(registry, MAP, "imap", () -> map.getLocalMapStats().getNearCacheStats().getHits(),
                            () -> require("value".equals(map.get("key")), "Unexpected IMap value"));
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
        System.out.println("DIRECT_BINDER_OK " + args[0] + " MapProbe " + hits);
    }
}
