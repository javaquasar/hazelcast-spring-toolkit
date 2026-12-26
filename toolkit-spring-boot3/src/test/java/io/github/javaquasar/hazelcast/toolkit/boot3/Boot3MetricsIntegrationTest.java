package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.boot3.l2.L2CacheTestConfiguration;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HzToolkitMetricsController;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.metrics.test.MeterContract;
import io.github.javaquasar.hazelcast.toolkit.spring.test.HibernateMetricsTestSupport;
import io.github.javaquasar.hazelcast.toolkit.spring.test.NearCacheMetricsTestSupport;
import io.github.javaquasar.hazelcast.toolkit.spring.test.boot.SharedTestApplication;
import io.github.javaquasar.hazelcast.toolkit.spring.test.l2.SharedTestCachedEntity;
import io.github.javaquasar.hazelcast.toolkit.spring.test.l2.SharedTestCachedEntityRepository;
import io.github.javaquasar.hazelcast.toolkit.testcontainers.TestcontainersEnvironment;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import jakarta.persistence.EntityManagerFactory;
import javax.cache.CacheManager;
import java.time.Duration;
import java.util.List;

import static io.github.javaquasar.hazelcast.toolkit.spring.test.NearCacheMetricsTestSupport.RUNTIME_CACHE;
import static io.github.javaquasar.hazelcast.toolkit.spring.test.NearCacheMetricsTestSupport.RUNTIME_MAP;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        classes = SharedTestApplication.class,
        properties = {
                "spring.jpa.hibernate.ddl-auto=create",
                "spring.jpa.open-in-view=false",
                "hazelcast.toolkit.hibernate.l2.enabled=true",
                "hazelcast.toolkit.hibernate.l2.extended-config=true",
                "hazelcast.toolkit.hibernate.l2.use-statistics=true",
                "hazelcast.toolkit.metrics.enabled=true",
                "hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true",
                "test.hazelcast.near-cache.enabled=true",
                "hazelcast.client.instance-name=boot3-metrics-test"
        }
)
@Import({L2CacheTestConfiguration.class, Boot3MetricsIntegrationTest.MetricsTestConfiguration.class})
class Boot3MetricsIntegrationTest extends TestcontainersEnvironment {

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        TestcontainersEnvironment.registerSpringProperties(registry);
    }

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
    void publishesHibernateAndNearCacheMetersAndAutoRegistersRuntimeCaches() {
        Long entityId = transactionTemplate.execute(
                status -> repository.save(new SharedTestCachedEntity("boot3-metrics")).getId()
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

        await("destroyed runtime targets").atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertTrue(meterRegistry.getMeters().stream().noneMatch(meter -> {
                    String cacheName = meter.getId().getTag("cache");
                    return RUNTIME_MAP.equals(cacheName) || RUNTIME_CACHE.equals(cacheName);
                })));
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
