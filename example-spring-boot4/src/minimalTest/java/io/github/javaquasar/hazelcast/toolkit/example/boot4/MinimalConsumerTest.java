package io.github.javaquasar.hazelcast.toolkit.example.boot4;

import com.hazelcast.core.HazelcastInstance;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.util.ClassUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MinimalConsumerTest {

    @EnableAutoConfiguration
    static class Application {}

    @Test
    void memberStartsWithoutOptionalIntegrations() {
        for (String type : new String[] {"javax.cache.CacheManager", "jakarta.persistence.EntityManagerFactory",
                "org.springframework.boot.health.contributor.HealthIndicator", "io.micrometer.core.instrument.MeterRegistry",
                "com.hazelcast.spring.context.SpringManagedContext"}) {
            assertFalse(ClassUtils.isPresent(type, getClass().getClassLoader()), type);
        }
        try (var context = SpringApplication.run(Application.class,
                "--hazelcast.toolkit.instance.mode=member",
                "--hazelcast.toolkit.cluster-name=minimal-${random.uuid}",
                "--hazelcast.toolkit.member.network.port=0",
                "--hazelcast.toolkit.member.network.join.auto-detection-enabled=false",
                "--hazelcast.toolkit.member.network.join.multicast-enabled=false")) {
            assertTrue(context.getBean(HazelcastInstance.class).getLifecycleService().isRunning());
        }
    }
}
