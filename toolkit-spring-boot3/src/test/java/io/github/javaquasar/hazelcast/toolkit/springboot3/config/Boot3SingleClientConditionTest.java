package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.springboot3.actuator.HazelcastNearCacheEndpoint;
import io.github.javaquasar.hazelcast.toolkit.springboot3.actuator.HazelcastToolkitEndpoint;
import io.github.javaquasar.hazelcast.toolkit.springboot3.actuator.HazelcastToolkitHealthIndicator;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class Boot3SingleClientConditionTest {

    @Test
    void healthIndicatorBacksOffInMultiClientMode() {
        assertSingleClientOnly(HazelcastHealthAutoConfiguration.class, "hazelcast.toolkit.health.enabled",
                HazelcastToolkitHealthIndicator.class, "hazelcastToolkitHealthIndicator");
    }

    @Test
    void nearCacheCheckBacksOffInMultiClientMode() {
        assertSingleClientOnly(HazelcastActuatorAutoConfiguration.class,
                "hazelcast.toolkit.actuator.near-cache-check.enabled",
                HazelcastNearCacheEndpoint.class, "hazelcastNearCacheEndpoint");
    }

    @Test
    void toolkitEndpointBacksOffInMultiClientMode() {
        assertSingleClientOnly(HazelcastToolkitEndpointAutoConfiguration.class,
                "hazelcast.toolkit.actuator.toolkit-endpoint.enabled",
                HazelcastToolkitEndpoint.class, "hazelcastToolkitEndpoint");
    }

    private static void assertSingleClientOnly(Class<?> configuration, String optIn, Class<?> beanType, String beanName) {
        HazelcastInstance supplied = mock(HazelcastInstance.class);
        // Load only the target configuration, so the early multi-client startup guard cannot mask it.
        var runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(configuration))
                .withBean(HazelcastInstance.class, () -> supplied)
                .withBean(HzToolkitProperties.class, HzToolkitProperties::new)
                .withBean(EntityManagerFactory.class, () -> mock(EntityManagerFactory.class))
                .withPropertyValues(optIn + "=true");

        runner.withPropertyValues("hazelcast.toolkit.multi-client.enabled=false").run(context -> {
            assertThat(context).hasSingleBean(HazelcastInstance.class);
            assertThat(context.getBean(HazelcastInstance.class)).isSameAs(supplied);
            assertThat(context.getBeansOfType(beanType)).containsOnlyKeys(beanName);
        });
        runner.withPropertyValues("hazelcast.toolkit.multi-client.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(HazelcastInstance.class)
                    .doesNotHaveBean(beanType).doesNotHaveBean(beanName);
            assertThat(context.getBean(HazelcastInstance.class)).isSameAs(supplied);
        });
    }
}
