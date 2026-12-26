package io.github.javaquasar.hazelcast.toolkit.boot2;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.metrics.test.MeterContract;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.boot2.l2.Boot2L2CacheTestConfiguration;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HzToolkitMetricsController;
import io.github.javaquasar.hazelcast.toolkit.spring.test.l2.SharedTestCachedEntity;
import io.github.javaquasar.hazelcast.toolkit.spring.test.l2.SharedTestCachedEntityRepository;
import io.github.javaquasar.hazelcast.toolkit.spring.test.HibernateMetricsTestSupport;
import io.github.javaquasar.hazelcast.toolkit.spring.test.NearCacheMetricsTestSupport;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

import javax.cache.CacheManager;
import javax.cache.configuration.MutableConfiguration;
import javax.persistence.EntityManagerFactory;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static io.github.javaquasar.hazelcast.toolkit.spring.test.NearCacheMetricsTestSupport.RUNTIME_CACHE;
import static io.github.javaquasar.hazelcast.toolkit.spring.test.NearCacheMetricsTestSupport.RUNTIME_MAP;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
        classes = Boot2TestApplication.class,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:boot2metrics;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
                "spring.datasource.driver-class-name=org.h2.Driver",
                "spring.datasource.username=sa",
                "spring.datasource.password=",
                "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "hazelcast.toolkit.hibernate.l2.enabled=true",
                "hazelcast.toolkit.hibernate.l2.extended-config=true",
                "hazelcast.toolkit.hibernate.l2.use-statistics=true",
                "hazelcast.toolkit.metrics.enabled=true",
                "hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true",
                "test.hazelcast.near-cache.enabled=true",
                "hazelcast.client.instance-name=boot2-metrics-test",
                "hazelcast.client.cluster-name=boot2-l2-test-cluster",
                "hazelcast.client.network.smart-routing=false"
        }
)
@Import({Boot2L2CacheTestConfiguration.class, Boot2MetricsIntegrationTest.MetricsTestConfiguration.class})
class Boot2MetricsIntegrationTest {

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private List<MeterBinder> meterBinders;

    @Autowired
    private HzToolkitMetricsController diagnosticController;

    @Autowired
    private SharedTestCachedEntityRepository repository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private HazelcastInstance hazelcastInstance;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @BeforeEach
    void bindMeters() {
        meterBinders.forEach(binder -> binder.bindTo(meterRegistry));
    }

    @Test
    void registersDiagnosticControllerSeparatelyFromMicrometerMetrics() {
        assertNotNull(diagnosticController);
        assertNotNull(meterRegistry);
    }

    @Test
    void meterBindersAreIdempotentForTheSameRegistry() {
        int meterCount = meterRegistry.getMeters().size();

        meterBinders.forEach(binder -> binder.bindTo(meterRegistry));

        assertEquals(meterCount, meterRegistry.getMeters().size());
    }

    @Test
    void jcacheNearStatsReturnsDisabledSectionWhenNearCacheIsNotEnabled() {
        String cacheName = "boot2-no-near-cache";
        if (cacheManager.getCache(cacheName) == null) {
            cacheManager.createCache(cacheName, new MutableConfiguration<>());
        }

        Map<String, Object> result = diagnosticController.nearJCacheStats(cacheName);

        assertEquals("OK", result.get("status"));
        assertEquals(cacheName, result.get("name"));
        assertEquals(cacheName, result.get("cacheName"));
        assertNotNull(result.get("local"), "Local cache stats should still be returned when available");

        @SuppressWarnings("unchecked")
        Map<String, Object> near = (Map<String, Object>) result.get("near");
        assertNotNull(near);
        assertEquals(false, near.get("enabled"));
    }

    @Test
    void mapNearStatsReturnsStandardContract() {
        String mapName = "boot2-contract-map";
        hazelcastInstance.getMap(mapName).put("key", "value");

        Map<String, Object> result = diagnosticController.nearMapStats(mapName);

        assertEquals("OK", result.get("status"));
        assertEquals(mapName, result.get("name"));
        assertEquals(mapName, result.get("mapName"));

        @SuppressWarnings("unchecked")
        Map<String, Object> near = (Map<String, Object>) result.get("near");
        assertNotNull(near);
        assertEquals(false, near.get("enabled"));
    }

    @Test
    void jcacheNearStatsReturnsStandardErrorContractWhenCacheIsMissing() {
        String cacheName = "boot2-missing-cache";

        Map<String, Object> result = diagnosticController.nearJCacheStats(cacheName);

        assertEquals("ERROR", result.get("status"));
        assertEquals(cacheName, result.get("name"));
        assertEquals(cacheName, result.get("cacheName"));
        assertTrue(result.get("error").toString().contains("Cache not found"));

        @SuppressWarnings("unchecked")
        Map<String, Object> local = (Map<String, Object>) result.get("local");
        assertEquals(false, local.get("available"));

        @SuppressWarnings("unchecked")
        Map<String, Object> near = (Map<String, Object>) result.get("near");
        assertEquals(false, near.get("enabled"));
    }

    @Test
    void publishesHibernateAndNearCacheMetersAndAutoRegistersRuntimeCaches() {
        Long entityId = transactionTemplate.execute(
                status -> repository.save(new SharedTestCachedEntity("boot2-metrics")).getId()
        );
        assertNotNull(entityId);

        transactionTemplate.execute(status -> repository.findById(entityId).orElseThrow());
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        long hitsBeforeRead = statistics.getSecondLevelCacheHitCount();
        transactionTemplate.execute(status -> repository.findById(entityId).orElseThrow());

        HibernateMetricsTestSupport.assertLiveReadings(meterRegistry, statistics, hitsBeforeRead);

        await("Hibernate region Near Cache meters").atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                MeterContract.assertNearCache(meterRegistry, SharedTestCachedEntity.CACHE_REGION, "jcache"));

        var runtimeMap = hazelcastInstance.<String, String>getMap(RUNTIME_MAP);
        try {
            var runtimeCache = cacheManager.createCache(RUNTIME_CACHE,
                    NearCacheMetricsTestSupport.runtimeCacheConfiguration());
            try {
                runtimeMap.put("key", "value");
                runtimeCache.put("key", "value");
                await("runtime Near Cache meters and hits").atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                        NearCacheMetricsTestSupport.assertRuntimeReadings(meterRegistry, runtimeMap, runtimeCache));
            } finally {
                cacheManager.destroyCache(RUNTIME_CACHE);
            }
        } finally {
            runtimeMap.destroy();
        }
    }

    @TestConfiguration
    static class MetricsTestConfiguration {
        @Bean
        HazelcastClientConfigCustomizer metricsNearCacheCustomizer() {
            return NearCacheMetricsTestSupport::configureRuntimeNearCaches;
        }

        @Bean
        SimpleMeterRegistry simpleMeterRegistry() {
            return new SimpleMeterRegistry();
        }
    }
}
