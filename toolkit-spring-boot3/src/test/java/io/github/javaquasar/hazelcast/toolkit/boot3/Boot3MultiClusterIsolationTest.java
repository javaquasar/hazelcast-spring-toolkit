package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.cache.HazelcastCacheManager;
import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.listener.EntryAddedListener;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.jcache.JCacheCacheManager;
import org.springframework.context.annotation.Bean;

import javax.cache.Cache;
import javax.cache.CacheManager;
import javax.cache.configuration.MutableConfiguration;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(120)
class Boot3MultiClusterIsolationTest {
    private static final String MAP = "shared-map";
    private static final String CACHE = "shared-cache";
    private static final String TOPIC = "shared-topic";
    private static final String KEY = "status";

    @Test
    void isolatesQualifiedMapsAndCachesIncludingSpringCacheInterception() {
        try (var f = new MultiClusterFixture()) {
            var context = f.open("orders", CacheConfig.class);
            var routes = context.getBean(Routes.class);
            var ordersMember = f.member("orders");
            var catalogMember = f.member("catalog");

            assertSame(f.client("orders"), routes.orders());
            assertSame(f.client("catalog"), routes.catalog());
            assertSame(f.manager("orders"), routes.ordersJCache());
            assertSame(f.manager("catalog"), routes.catalogJCache());
            var ordersCache = createCache(routes.orders(), routes.ordersJCache(), routes.ordersCache());
            var catalogCache = createCache(routes.catalog(), routes.catalogJCache(), routes.catalogCache());

            var ordersMap = routes.orders().<String, String>getMap(MAP);
            var catalogMap = routes.catalog().<String, String>getMap(MAP);
            var ordersMemberMap = ordersMember.<String, String>getMap(MAP);
            var catalogMemberMap = catalogMember.<String, String>getMap(MAP);
            var ordersMemberCache = ordersMember.getCacheManager().<String, String>getCache(CACHE);
            var catalogMemberCache = catalogMember.getCacheManager().<String, String>getCache(CACHE);

            ordersMap.put(KEY, "orders-map");
            catalogMap.put(KEY, "catalog-map");
            ordersCache.put(KEY, "orders-cache");
            catalogCache.put(KEY, "catalog-cache");
            assertEquals("orders-map", ordersMemberMap.get(KEY));
            assertEquals("catalog-map", catalogMemberMap.get(KEY));
            assertEquals("orders-cache", ordersMemberCache.get(KEY));
            assertEquals("catalog-cache", catalogMemberCache.get(KEY));

            var springOrders = routes.ordersCache().getCache(CACHE);
            var springCatalog = routes.catalogCache().getCache(CACHE);
            assertNotNull(springOrders);
            assertNotNull(springCatalog);
            assertEquals("orders-cache", springOrders.get(KEY, String.class));
            assertEquals("catalog-cache", springCatalog.get(KEY, String.class));

            ordersMap.put(KEY, "orders-updated");
            springOrders.put(KEY, "orders-updated");
            assertEquals("orders-updated", ordersMemberMap.get(KEY));
            assertEquals("orders-updated", ordersMemberCache.get(KEY));
            assertEquals("catalog-map", catalogMemberMap.get(KEY));
            assertEquals("catalog-cache", catalogMemberCache.get(KEY));

            assertTrue(ordersMap.evict(KEY));
            springOrders.evict(KEY);
            assertNull(ordersMemberMap.get(KEY));
            assertNull(ordersMemberCache.get(KEY));
            assertEquals("catalog-map", catalogMemberMap.get(KEY));
            assertEquals("catalog-cache", catalogMemberCache.get(KEY));
            assertEquals("catalog-map", catalogMap.get(KEY));
            assertEquals("catalog-cache", catalogCache.get(KEY));

            var lookup = context.getBean(CachedLookup.class);
            assertTrue(AopUtils.isAopProxy(lookup));
            assertEquals("orders-computed", lookup.byDefault("computed", "orders-computed"));
            assertEquals("catalog-computed", lookup.byCatalog("computed", "catalog-computed"));
            assertEquals("orders-computed", lookup.byDefault("computed", "unexpected-miss"));
            assertEquals("catalog-computed", lookup.byCatalog("computed", "unexpected-miss"));
            assertEquals("orders-computed", ordersMemberCache.get("computed"));
            assertEquals("catalog-computed", catalogMemberCache.get("computed"));
        }
    }

    @Test
    void routesMapAndTopicEventsToDefaultAndExplicitPeerExactlyOnce() throws InterruptedException {
        var events = new LinkedBlockingQueue<Delivery>();
        var proxyCallbacks = new AtomicInteger();
        var proxyFactory = new ProxyFactory(new RecordingListener("orders", events));
        proxyFactory.addAdvice((MethodInterceptor) invocation -> {
            String method = invocation.getMethod().getName();
            if (method.equals("entryAdded") || method.equals("onMessage")) {
                proxyCallbacks.incrementAndGet();
            }
            return invocation.proceed();
        });
        Object ordersListener = proxyFactory.getProxy();
        assertTrue(AopUtils.isJdkDynamicProxy(ordersListener));

        try (var f = new MultiClusterFixture()) {
            f.listen(null, new RecordingListener("catalog", events));
            f.listen("orders", ordersListener);
            f.open("catalog");

            publish(f.client("orders"), "orders");
            publish(f.client("catalog"), "catalog");

            assertThat(new Delivery[] {
                    events.poll(5, SECONDS), events.poll(5, SECONDS),
                    events.poll(5, SECONDS), events.poll(5, SECONDS)
            }).containsExactlyInAnyOrder(
                    new Delivery("orders", KEY, "orders-map"),
                    new Delivery("catalog", KEY, "catalog-map"),
                    new Delivery("orders", null, "orders-topic-token"),
                    new Delivery("catalog", null, "catalog-topic-token"));
            assertNull(events.poll(500, MILLISECONDS), "unexpected duplicate or cross-cluster delivery");
            assertEquals(2, proxyCallbacks.get(), "both orders callbacks must go through the proxy");
        }
    }

    private static Cache<String, String> createCache(HazelcastInstance client, CacheManager jcache,
                                                      JCacheCacheManager springCache) {
        assertSame(client, ((HazelcastCacheManager) jcache).getHazelcastInstance());
        assertSame(jcache, springCache.getCacheManager());
        return jcache.createCache(CACHE, new MutableConfiguration<>());
    }

    private static void publish(HazelcastInstance client, String source) {
        client.getMap(MAP).put(KEY, source + "-map");
        client.getTopic(TOPIC).publish(source + "-topic-token");
    }

    private record Delivery(String listenerId, String mapKey, String payload) {
    }

    @HzIMapListener(map = MAP)
    @HzTopicListener(topic = TOPIC)
    private record RecordingListener(String id, LinkedBlockingQueue<Delivery> events)
            implements EntryAddedListener<String, String>, MessageListener<String> {
        @Override
        public void entryAdded(EntryEvent<String, String> event) {
            events.add(new Delivery(id, event.getKey(), event.getValue()));
        }

        @Override
        public void onMessage(Message<String> message) {
            events.add(new Delivery(id, null, message.getMessageObject()));
        }
    }

    record Routes(HazelcastInstance orders, HazelcastInstance catalog,
                  CacheManager ordersJCache, CacheManager catalogJCache,
                  JCacheCacheManager ordersCache, JCacheCacheManager catalogCache) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableCaching
    static class CacheConfig implements CachingConfigurer {
        private final JCacheCacheManager ordersCache;

        CacheConfig(@Qualifier("ordersCache") JCacheCacheManager ordersCache) {
            this.ordersCache = ordersCache;
        }

        @Override
        public JCacheCacheManager cacheManager() {
            return ordersCache;
        }

        @Bean
        Routes routes(@Qualifier("orders") HazelcastInstance orders,
                      @Qualifier("catalog") HazelcastInstance catalog,
                      @Qualifier("ordersJCache") CacheManager ordersJCache,
                      @Qualifier("catalogJCache") CacheManager catalogJCache,
                      @Qualifier("catalogCache") JCacheCacheManager catalogCache) {
            return new Routes(orders, catalog, ordersJCache, catalogJCache, ordersCache, catalogCache);
        }

        @Bean
        CachedLookup cachedLookup() {
            return new CachedLookup();
        }
    }

    static class CachedLookup {
        @Cacheable(cacheNames = CACHE, key = "#p0")
        public String byDefault(String key, String result) {
            return result;
        }

        @Cacheable(cacheNames = CACHE, key = "#p0", cacheManager = "catalogCache")
        public String byCatalog(String key, String result) {
            return result;
        }
    }
}
