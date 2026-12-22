package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.springboot2.actuator.HazelcastToolkitHealthIndicator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.Optional;

@Configuration(proxyBeanMethods = false)
@AutoConfigureAfter(HazelcastToolkitAutoConfiguration.class)
@ConditionalOnClass(HealthIndicator.class)
@ConditionalOnBean(HazelcastInstance.class)
@ConditionalOnProperty(prefix = "hazelcast.toolkit.health", name = "enabled", havingValue = "true")
public class HazelcastHealthAutoConfiguration {

    private boolean requireDataMember;

    @Autowired
    void configureHealth(Optional<HzToolkitProperties> properties, Environment environment) {
        HzToolkitProperties.Health health = properties.map(HzToolkitProperties::getHealth)
                .orElseGet(() -> Binder.get(environment)
                        .bindOrCreate("hazelcast.toolkit.health", HzToolkitProperties.Health.class));
        requireDataMember = health.isRequireDataMember();
    }

    @Bean
    @ConditionalOnMissingBean(name = "hazelcastToolkitHealthIndicator")
    public HazelcastToolkitHealthIndicator hazelcastToolkitHealthIndicator(HazelcastInstance hazelcastInstance) {
        return new HazelcastToolkitHealthIndicator(hazelcastInstance, requireDataMember);
    }
}
