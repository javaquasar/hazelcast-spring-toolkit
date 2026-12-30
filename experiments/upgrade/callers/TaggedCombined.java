package upgrade.callers;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;

import javax.cache.CacheManager;
import java.util.List;

public final class TaggedCombined {
    static HazelcastNearCacheMetricsBinder direct(Probe.Fixture f, String alias) {
        return new HazelcastNearCacheMetricsBinder(f.manager, f.instance, Probe.INCLUDE, Probe.EXCLUDE, alias);
    }

    static HazelcastNearCacheMetricsBinder reference(Probe.Fixture f, String alias) {
        Probe.TaggedCombined<HazelcastNearCacheMetricsBinder> make = HazelcastNearCacheMetricsBinder::new;
        return make.create(f.manager, f.instance, Probe.INCLUDE, Probe.EXCLUDE, alias);
    }

    static HazelcastNearCacheMetricsBinder literalNulls() {
        return new HazelcastNearCacheMetricsBinder(null, null, null, null, null);
    }

    static HazelcastNearCacheMetricsBinder typedNulls() {
        return new HazelcastNearCacheMetricsBinder((CacheManager) null, (HazelcastInstance) null,
                (List<String>) null, (List<String>) null, (String) null);
    }

    public static void main(String[] args) throws Exception {
        Probe.run(args, TaggedCombined.class, HazelcastNearCacheMetricsBinder.class, true, true,
                TaggedCombined::direct, TaggedCombined::reference);
    }
}
