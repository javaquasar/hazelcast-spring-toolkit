package direct;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastIMapNearCacheMetricsBinder;

import java.util.List;

final class MapCall {
    static HazelcastIMapNearCacheMetricsBinder create(HazelcastInstance instance) {
        return new HazelcastIMapNearCacheMetricsBinder(instance, List.of(), List.of());
    }
}
