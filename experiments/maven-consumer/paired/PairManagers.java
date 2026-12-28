package smoke;

import com.hazelcast.cache.HazelcastCacheManager;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.spring.cache.HazelcastJCacheManagerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import smoke.PairProbe.Side;

import javax.cache.CacheManager;
import javax.cache.configuration.MutableConfiguration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static smoke.StarterProbe.require;
import static smoke.StarterProbe.verifyOrigin;

class PairManagers implements PairProbe.Caches {
    static final String CACHE = "shared-cache";
    final Map<String, CacheManager> managers = new HashMap<>();

    @Override
    public void configure(SpringApplication app, List<Side> sides) throws Exception {
        verifyOrigin("cache-api", CacheManager.class, MutableConfiguration.class);
        verifyOrigin("hazelcast", HazelcastCacheManager.class);
        verifyOrigin("hazelcast-toolkit-runtime", Mode.class);
        verifyOrigin("hazelcast-toolkit-spring-common", HazelcastJCacheManagerFactory.class);
        verifyOrigin("hazelcast-toolkit-metrics-spring", HazelcastNearCacheMetricsBinder.class);
        for (var side : sides) {
            var manager = HazelcastJCacheManagerFactory.create(side.client, Mode.CLIENT);
            managers.put(side.id, manager);
            manager.createCache(CACHE, new MutableConfiguration<String, String>());
            app.addInitializers(context -> ((GenericApplicationContext) context)
                    .registerBean(side.id + "JCache", CacheManager.class, () -> manager,
                            bean -> bean.setDestroyMethodName("")));
        }
    }

    @Override
    public void verify(ConfigurableApplicationContext context, List<Side> sides) {
        require(context.getBeansOfType(CacheManager.class).size() == 2, "Unexpected JCache managers");
        for (var side : sides) {
            var manager = context.getBean(side.id + "JCache", HazelcastCacheManager.class);
            require(manager == managers.get(side.id) && manager.getHazelcastInstance() == side.client,
                    "Wrong borrowed manager for " + side.id);
        }
    }

    @Override
    public void borrowed(String key, List<Side> sides) {
        for (var side : sides) {
            var manager = managers.get(side.id);
            require(!manager.isClosed(), "Borrowed manager closed for " + side.id);
            manager.getCache(CACHE).put(key, side.id);
        }
        for (var side : sides) {
            require(side.id.equals(side.member.getCacheManager().getCache(CACHE).get(key)),
                    "Wrong JCache value on " + side.id + " at " + key);
        }
    }

    @Override
    public void close() {
        try (var orders = managers.get("orders"); var catalog = managers.get("catalog")) {
            // Both are application-owned, including on partial startup.
        }
    }
}
