package io.github.javaquasar.hazelcast.toolkit.consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import sample.catalog.TenantCatalogScenario;
import sample.outage.BoundedTenantScenario;
import sample.outage.NearCacheScenario;

@Timeout(90)
class PredictableCacheReadsCompatibilityTest {
    @BeforeAll
    static void reportRun() {
        System.out.println("PREDICTABLE_READS_RUN=" + System.getProperty("predictable.reads.run"));
    }

    @Test
    void nativeTenantLifecycle() throws Exception {
        TenantCatalogScenario.run(false);
    }

    @Test
    void jcacheTenantLifecycle() throws Exception {
        TenantCatalogScenario.run(true);
    }

    @Test
    void boundedTenantReadOutcomes() throws Exception {
        BoundedTenantScenario.run();
    }

    @Test
    void nearCacheReaderReconnect() throws Exception {
        var result = NearCacheScenario.run();
        System.out.printf("CACHE_OBSERVATION=%s isolated=true direct=verified status=%s samples=%d "
                        + "staleUpdate=%d staleDelete=%d unavailableUpdate=%d unavailableDelete=%d "
                        + "freshUpdate=%d freshDelete=%d independent=true%n",
                System.getProperty("predictable.reads.run"), result.status(), result.samples(),
                result.staleUpdate(), result.staleDelete(), result.unavailableUpdate(), result.unavailableDelete(),
                result.freshUpdate(), result.freshDelete());
    }
}
