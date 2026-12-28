package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.cache.HazelcastCacheManager;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import io.github.javaquasar.hazelcast.toolkit.spring.cache.HazelcastJCacheManagerFactory;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings.Binding;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.cache.jcache.JCacheCacheManager;

import javax.cache.CacheManager;
import javax.cache.configuration.MutableConfiguration;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class Boot3MultiClusterBindingsCacheTest extends Boot3MultiClusterBindingsSupport {
    private static final String CACHE = "shared-cache";

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void borrowsBothManagersWithAndWithoutApplicationSpringAdapters(boolean adapters) throws IOException {
        var bindings = IDS.stream().map(id -> new Binding(id, id, id + "JCache", List.of())).toList();
        try (var loader = new FilteredClassLoader("org.springframework.jdbc", "org.springframework.cache.jcache");
             var orders = HazelcastJCacheManagerFactory.create(clients.get("orders"), Mode.CLIENT);
             var catalog = HazelcastJCacheManagerFactory.create(clients.get("catalog"), Mode.CLIENT)) {
            var managers = Map.of("orders", orders, "catalog", catalog);
            var app = application("catalog", bindings, false);
            // CGLIB must define the proxy in the same loader as the package-private lookup.
            app = adapters ? app.withPropertyValues(
                    "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration")
                    : app.withClassLoader(loader);
            for (String id : IDS) {
                var manager = managers.get(id);
                manager.createCache(CACHE, new MutableConfiguration<String, String>());
                app = app.withBean(id + "JCache", CacheManager.class, () -> manager,
                        bean -> bean.setDestroyMethodName(""));
                if (adapters) {
                    app = app.withBean(id + "Cache", JCacheCacheManager.class, () -> new JCacheCacheManager(manager));
                }
            }
            if (adapters) {
                app = app.withUserConfiguration(Boot3MultiClusterIsolationTest.CacheConfig.class);
            }
            app.run(context -> {
                var registry = assertBindings(context);
                assertThat(context.getBeansOfType(CacheManager.class)).containsOnlyKeys("ordersJCache", "catalogJCache");
                for (String id : IDS) {
                    var manager = context.getBean(id + "JCache", HazelcastCacheManager.class);
                    assertThat(manager).isSameAs(managers.get(id));
                    assertThat(manager.getHazelcastInstance()).isSameAs(registry.client(id));
                    assertThat(registry.diagnostics(id))
                            .containsEntry("listeners", Map.of("map", 0, "topic", 0, "reliableTopic", 0))
                            .containsEntry("cacheProviders", List.of("JCACHE"));
                }
                checkBorrowedResources(managers, "initial");
                if (adapters) {
                    assertSpringRoutes(context, managers);
                } else {
                    assertThat(context).doesNotHaveBean(org.springframework.cache.CacheManager.class);
                }
                assertTimeoutPreemptively(LIFECYCLE, () -> registry.detach("catalog"));
                checkBorrowedResources(managers, "detached");
                assertTimeoutPreemptively(LIFECYCLE, context::close);
            });
            checkBorrowedResources(managers, "closed");
        }
    }

    private void assertSpringRoutes(AssertableApplicationContext context, Map<String, CacheManager> managers) {
        assertThat(context.getBeansOfType(org.springframework.cache.CacheManager.class))
                .containsOnlyKeys("ordersCache", "catalogCache");
        for (String id : IDS) {
            var wrapper = context.getBean(id + "Cache", JCacheCacheManager.class);
            assertThat(wrapper.getCacheManager()).isSameAs(managers.get(id));
            assertThat(wrapper.getCache(CACHE).get("initial", String.class)).isEqualTo(id);
        }

        // Spring's CachingConfigurer selects orders independently of the catalog listener default.
        var lookup = context.getBean(Boot3MultiClusterIsolationTest.CachedLookup.class);
        assertThat(AopUtils.isAopProxy(lookup)).isTrue();
        assertThat(lookup.byDefault("key", "from-orders")).isEqualTo("from-orders");
        assertThat(lookup.byCatalog("key", "from-catalog")).isEqualTo("from-catalog");
        assertThat(lookup.byDefault("key", "miss")).isEqualTo("from-orders");
        assertThat(lookup.byCatalog("key", "miss")).isEqualTo("from-catalog");
        for (String id : IDS) {
            assertThat(clusters.member(id).getCacheManager().getCache(CACHE).get("key")).isEqualTo("from-" + id);
        }

        var orders = context.getBean("ordersCache", JCacheCacheManager.class).getCache(CACHE);
        orders.put("key", "updated");
        assertThat(lookup.byDefault("key", "miss")).isEqualTo("updated");
        orders.evict("key");
        assertThat(managers.get("orders").getCache(CACHE).get("key")).isNull();
        assertThat(lookup.byCatalog("key", "miss")).isEqualTo("from-catalog");
    }

    private void checkBorrowedResources(Map<String, CacheManager> managers, String key) {
        for (String id : IDS) {
            var manager = managers.get(id);
            assertThat(manager.isClosed()).isFalse();
            manager.getCache(CACHE).put(key, id);
            clients.get(id).getMap("shared-map").put(key, id);
        }
        for (String id : IDS) {
            assertThat(clusters.member(id).getCacheManager().getCache(CACHE).get(key)).isEqualTo(id);
            assertThat(clusters.member(id).getMap("shared-map").get(key)).isEqualTo(id);
        }
    }
}
