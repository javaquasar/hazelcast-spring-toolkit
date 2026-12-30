package upgrade.callers;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;

import javax.cache.CacheManager;
import java.util.function.BiFunction;

public final class LegacyTwo {
    static HazelcastNearCacheMetricsBinder direct(Probe.Fixture f, String unused) {
        return new HazelcastNearCacheMetricsBinder(f.manager, f.instance);
    }

    static HazelcastNearCacheMetricsBinder reference(Probe.Fixture f, String unused) {
        BiFunction<CacheManager, HazelcastInstance, HazelcastNearCacheMetricsBinder> make =
                HazelcastNearCacheMetricsBinder::new;
        return make.apply(f.manager, f.instance);
    }

    // Selection only; these arguments are never passed to a running binder.
    static HazelcastNearCacheMetricsBinder literalNulls() {
        return new HazelcastNearCacheMetricsBinder(null, null);
    }

    static HazelcastNearCacheMetricsBinder typedNulls() {
        return new HazelcastNearCacheMetricsBinder((CacheManager) null, (HazelcastInstance) null);
    }

    public static void main(String[] args) throws Exception {
        Probe.run(args, LegacyTwo.class, HazelcastNearCacheMetricsBinder.class, false, false,
                LegacyTwo::direct, LegacyTwo::reference);
    }
}
