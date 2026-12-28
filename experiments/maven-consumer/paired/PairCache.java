package smoke;

import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringApplication;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.jcache.JCacheCacheManager;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.GenericApplicationContext;
import smoke.PairProbe.Side;

import java.util.List;
import java.util.Set;

import static smoke.StarterProbe.require;
import static smoke.StarterProbe.verifyOrigin;

final class PairCache extends PairManagers {
    @Override
    public void configure(SpringApplication app, List<Side> sides) throws Exception {
        verifyOrigin("spring-context-support", JCacheCacheManager.class);
        super.configure(app, sides);
        for (var side : sides) {
            app.addInitializers(context -> ((GenericApplicationContext) context)
                    .registerBean(side.id + "Cache", JCacheCacheManager.class,
                            () -> new JCacheCacheManager(managers.get(side.id))));
        }
        app.addPrimarySources(Set.of(CacheConfiguration.class));
    }

    @Override
    public void verify(ConfigurableApplicationContext context, List<Side> sides) {
        super.verify(context, sides);
        for (var side : sides) {
            var wrapper = context.getBean(side.id + "Cache", JCacheCacheManager.class);
            require(wrapper.getCacheManager() == managers.get(side.id), "Wrong wrapper for " + side.id);
        }
        var lookup = context.getBean(Lookup.class);
        require(AopUtils.isAopProxy(lookup), "Spring caching is not active");
        String key = "same-key";
        require("orders".equals(lookup.byDefault(key, "orders"))
                        && "catalog".equals(lookup.byCatalog(key, "catalog"))
                        && "orders".equals(lookup.byDefault(key, "miss"))
                        && "catalog".equals(lookup.byCatalog(key, "miss")), "Wrong Spring cache route");
        for (var side : sides) {
            require(side.id.equals(side.member.getCacheManager().getCache(CACHE).get(key)),
                    "Spring cache write missed " + side.id);
        }
        var orders = context.getBean("ordersCache", JCacheCacheManager.class).getCache(CACHE);
        orders.evict(key);
        require(managers.get("orders").getCache(CACHE).get(key) == null
                        && "catalog".equals(lookup.byCatalog(key, "miss")), "Eviction crossed clusters");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableCaching
    static class CacheConfiguration implements CachingConfigurer {
        private final JCacheCacheManager orders;

        CacheConfiguration(@Qualifier("ordersCache") JCacheCacheManager orders) {
            this.orders = orders;
        }

        @Override
        public JCacheCacheManager cacheManager() { return orders; }

        @Bean
        Lookup lookup() { return new Lookup(); }
    }

    static class Lookup {
        @Cacheable(cacheNames = CACHE, key = "#p0")
        public String byDefault(String key, String value) { return value; }

        @Cacheable(cacheNames = CACHE, key = "#p0", cacheManager = "catalogCache")
        public String byCatalog(String key, String value) { return value; }
    }
}
