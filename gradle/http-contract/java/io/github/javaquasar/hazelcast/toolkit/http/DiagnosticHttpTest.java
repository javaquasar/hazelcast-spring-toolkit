package io.github.javaquasar.hazelcast.toolkit.http;

import com.hazelcast.cache.HazelcastCacheManager;
import com.hazelcast.cache.HazelcastCachingProvider;
import com.hazelcast.cache.HazelcastMemberCachingProvider;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HzToolkitMetricsController;
import org.junit.jupiter.api.Test;

import javax.cache.CacheManager;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiagnosticHttpTest {
    @Test
    void diagnosticsOffWithoutManager() throws Exception {
        assertNoManagerOrRoute(false);
    }

    @Test
    void diagnosticsOnWithoutManager() throws Exception {
        assertNoManagerOrRoute(true);
    }

    @Test
    void diagnosticsOnWithApplicationManager() throws Exception {
        try (var fixture = new DiagnosticHttpFixture(); var provider = new HazelcastMemberCachingProvider();
             var manager = provider.getCacheManager(provider.getDefaultURI(), provider.getDefaultClassLoader(),
                     HazelcastCachingProvider.propertiesByInstanceItself(fixture.member))) {
            try (var context = fixture.start(true, true, beans ->
                    beans.registerBean("applicationJCacheManager", CacheManager.class, () -> manager,
                            definition -> definition.setDestroyMethodName("")))) {
                var managers = context.getBeansOfType(CacheManager.class);
                assertEquals(Set.of("applicationJCacheManager"), managers.keySet());
                assertSame(manager, managers.get("applicationJCacheManager"));
                assertSame(fixture.member, assertInstanceOf(HazelcastCacheManager.class, manager).getHazelcastInstance());
                fixture.assertMapsVisible(context);
            }
            assertFalse(manager.isClosed(), "context closed the application manager");
        }
    }

    @Test
    void diagnosticsOnWithStarterManager() throws Exception {
        try (var fixture = new DiagnosticHttpFixture()) {
            CacheManager manager;
            try (var context = fixture.start(true, false)) {
                var managers = context.getBeansOfType(CacheManager.class);
                assertEquals(Set.of("jCacheManager"), managers.keySet());
                manager = managers.get("jCacheManager");
                assertSame(fixture.member, assertInstanceOf(HazelcastCacheManager.class, manager).getHazelcastInstance());
                fixture.assertMapsVisible(context);
            }
            assertTrue(manager.isClosed(), "context did not close the starter manager");
        }
    }

    private static void assertNoManagerOrRoute(boolean diagnostics) throws Exception {
        try (var fixture = new DiagnosticHttpFixture(); var context = fixture.start(diagnostics, true)) {
            assertTrue(context.getBeansOfType(CacheManager.class).isEmpty());
            assertTrue(context.getBeansOfType(HzToolkitMetricsController.class).isEmpty());
            fixture.assertMapsMissing(context);
        }
    }
}
