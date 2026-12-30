package sample.catalog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.aop.support.AopUtils;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class TenantCatalogTest {
    @Test
    void nativeTenantLifecycle() throws Exception {
        TenantCatalogScenario.run(false);
    }

    @Test
    void jcacheTenantLifecycle() throws Exception {
        TenantCatalogScenario.run(true);
    }

    @Test
    void encodedKeyPreservesExactComponents() {
        assertEquals("v2:3:a:b:1:c", TenantKey.of("a:b", "c"));
        assertNotEquals(TenantKey.of("a:b", "c"), TenantKey.of("a", "b:c"));
        assertEquals("v2:2:\uD83D\uDE80:1:\u00E9", TenantKey.of("\uD83D\uDE80", "\u00E9"));
        assertNotEquals(TenantKey.of("A", "b"), TenantKey.of("a", "b"));
        assertNotEquals(TenantKey.of("a", " b "), TenantKey.of("a", "b"));
        assertThrows(IllegalArgumentException.class, () -> TenantKey.of(null, "b"));
        assertThrows(IllegalArgumentException.class, () -> TenantKey.of("a", null));
        assertThrows(IllegalArgumentException.class, () -> TenantKey.of(" ", "b"));
        assertThrows(IllegalArgumentException.class, () -> TenantKey.of("a", "\t"));
    }

    @Test
    void incompleteAndDefaultKeysReturnWrongWarmValuesThroughProxy() {
        try (var context = new AnnotationConfigApplicationContext()) {
            var store = new BookStore();
            var manager = new ConcurrentMapCacheManager("tenant-only", "id-only", "default-key");
            context.registerBean(ConcurrentMapCacheManager.class, () -> manager);
            context.registerBean(WrongKeys.class, () -> new WrongKeys(store));
            context.register(CachingEnabled.class);
            context.refresh();
            var catalog = context.getBean(WrongKeys.class);
            assertTrue(AopUtils.isAopProxy(catalog));

            store.seed(TenantKey.of("a", "1"), "Original");
            store.seed(TenantKey.of("a", "2"), "Same tenant, different ID");
            store.seed(TenantKey.of("b", "1"), "Different tenant, same ID");
            assertEquals("Original", catalog.byTenant("a", "1"));
            assertEquals("Original", catalog.byTenant("a", "2"), "tenant-only key aliases IDs");
            assertEquals("Original", catalog.byId("a", "1"));
            assertEquals("Original", catalog.byId("b", "1"), "ID-only key aliases tenants");
            assertEquals("Original", catalog.byDefaultKey("a", "1"));
            assertEquals("Renamed", catalog.renameByDefaultKey("a", "1", "Renamed"));
            assertEquals("Renamed", store.current(TenantKey.of("a", "1")));
            assertEquals("Original", catalog.byDefaultKey("a", "1"), "default put leaves stale read key");
            assertEquals(3, store.titleLoads(), "wrong results were cache hits");
            assertEquals(1, store.renames());
        }
    }

    @EnableCaching(proxyTargetClass = true)
    static class CachingEnabled {
    }

    public static class WrongKeys {
        private final BookStore store;

        WrongKeys(BookStore store) {
            this.store = store;
        }

        @Cacheable(cacheNames = "tenant-only", key = "#p0")
        public String byTenant(String tenant, String id) {
            return store.loadTitle(TenantKey.of(tenant, id));
        }

        @Cacheable(cacheNames = "id-only", key = "#p1")
        public String byId(String tenant, String id) {
            return store.loadTitle(TenantKey.of(tenant, id));
        }

        @Cacheable("default-key")
        public String byDefaultKey(String tenant, String id) {
            return store.loadTitle(TenantKey.of(tenant, id));
        }

        @CachePut("default-key")
        public String renameByDefaultKey(String tenant, String id, String title) {
            return store.rename(TenantKey.of(tenant, id), title);
        }
    }
}
