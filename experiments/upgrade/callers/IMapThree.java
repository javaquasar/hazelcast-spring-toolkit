package upgrade.callers;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastIMapNearCacheMetricsBinder;

import java.util.List;

public final class IMapThree {
    static HazelcastIMapNearCacheMetricsBinder direct(Probe.Fixture f, String unused) {
        return new HazelcastIMapNearCacheMetricsBinder(f.instance, Probe.INCLUDE, Probe.EXCLUDE);
    }

    static HazelcastIMapNearCacheMetricsBinder reference(Probe.Fixture f, String unused) {
        Probe.MapOnly<HazelcastIMapNearCacheMetricsBinder> make = HazelcastIMapNearCacheMetricsBinder::new;
        return make.create(f.instance, Probe.INCLUDE, Probe.EXCLUDE);
    }

    static HazelcastIMapNearCacheMetricsBinder literalNulls() {
        return new HazelcastIMapNearCacheMetricsBinder(null, null, null);
    }

    static HazelcastIMapNearCacheMetricsBinder typedNulls() {
        return new HazelcastIMapNearCacheMetricsBinder((HazelcastInstance) null, (List<String>) null, (List<String>) null);
    }

    public static void main(String[] args) throws Exception {
        Probe.run(args, IMapThree.class, HazelcastIMapNearCacheMetricsBinder.class, true, false,
                IMapThree::direct, IMapThree::reference);
    }
}
