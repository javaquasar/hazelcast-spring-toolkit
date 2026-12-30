package upgrade.callers;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;

import javax.cache.CacheManager;
import java.util.List;

public final class LegacyFour {
    static HazelcastNearCacheMetricsBinder direct(Probe.Fixture f, String unused) {
        return new HazelcastNearCacheMetricsBinder(f.manager, f.instance, Probe.INCLUDE, Probe.EXCLUDE);
    }

    static HazelcastNearCacheMetricsBinder reference(Probe.Fixture f, String unused) {
        Probe.Combined<HazelcastNearCacheMetricsBinder> make = HazelcastNearCacheMetricsBinder::new;
        return make.create(f.manager, f.instance, Probe.INCLUDE, Probe.EXCLUDE);
    }

    static HazelcastNearCacheMetricsBinder literalNulls() {
        return new HazelcastNearCacheMetricsBinder(null, null, null, null);
    }

    static HazelcastNearCacheMetricsBinder typedNulls() {
        return new HazelcastNearCacheMetricsBinder((CacheManager) null, (HazelcastInstance) null,
                (List<String>) null, (List<String>) null);
    }

    public static void main(String[] args) throws Exception {
        Probe.run(args, LegacyFour.class, HazelcastNearCacheMetricsBinder.class, true, false,
                LegacyFour::direct, LegacyFour::reference);
    }
}
