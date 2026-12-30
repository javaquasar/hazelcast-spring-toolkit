package upgrade.callers;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastIMapNearCacheMetricsBinder;

import java.util.List;

public final class TaggedIMap {
    static HazelcastIMapNearCacheMetricsBinder direct(Probe.Fixture f, String alias) {
        return new HazelcastIMapNearCacheMetricsBinder(f.instance, Probe.INCLUDE, Probe.EXCLUDE, alias);
    }

    static HazelcastIMapNearCacheMetricsBinder reference(Probe.Fixture f, String alias) {
        Probe.TaggedMapOnly<HazelcastIMapNearCacheMetricsBinder> make = HazelcastIMapNearCacheMetricsBinder::new;
        return make.create(f.instance, Probe.INCLUDE, Probe.EXCLUDE, alias);
    }

    static HazelcastIMapNearCacheMetricsBinder literalNulls() {
        return new HazelcastIMapNearCacheMetricsBinder(null, null, null, null);
    }

    static HazelcastIMapNearCacheMetricsBinder typedNulls() {
        return new HazelcastIMapNearCacheMetricsBinder((HazelcastInstance) null, (List<String>) null,
                (List<String>) null, (String) null);
    }

    public static void main(String[] args) throws Exception {
        Probe.run(args, TaggedIMap.class, HazelcastIMapNearCacheMetricsBinder.class, true, true,
                TaggedIMap::direct, TaggedIMap::reference);
    }
}
