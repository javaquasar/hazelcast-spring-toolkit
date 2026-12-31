package io.github.javaquasar.hazelcast.toolkit.http;

import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DiagnosticWithoutJCacheHttpTest {
    @Test
    void diagnosticsOffWithoutJCacheApi() throws Exception {
        assertNoRoute(false);
    }

    @Test
    void diagnosticsOnWithoutJCacheApi() throws Exception {
        assertNoRoute(true);
    }

    private static void assertNoRoute(boolean diagnostics) throws Exception {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("javax.cache.CacheManager", false,
                DiagnosticWithoutJCacheHttpTest.class.getClassLoader()), "JCache API must not be on the test classpath");
        try (var fixture = new DiagnosticHttpFixture(); var context = fixture.start(diagnostics, false)) {
            assertEquals(1, context.getBeansOfType(HzToolkitProperties.class).size());
            fixture.assertMapsMissing(context);
        }
    }
}
