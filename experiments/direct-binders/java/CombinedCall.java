package direct;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;

final class CombinedCall {
    static HazelcastNearCacheMetricsBinder create(HazelcastInstance instance) {
        return new HazelcastNearCacheMetricsBinder(requiredInput(), instance);
    }

    // Let javac infer the input type from the public constructor, not from an import.
    private static <T> T requiredInput() {
        throw new UnsupportedOperationException("Compile-only caller");
    }
}
