package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.spring.actuator.HazelcastToolkitDiagnostics;
import io.github.javaquasar.hazelcast.toolkit.springboot2.actuator.HazelcastToolkitEndpoint;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Passive diagnostics are independent of JPA, the health indicator and the active probe. */
@Configuration(proxyBeanMethods = false)
@AutoConfigureAfter(HazelcastToolkitAutoConfiguration.class)
@ConditionalOnClass(Endpoint.class)
@ConditionalOnBean(HazelcastInstance.class)
@ConditionalOnProperty(prefix = "hazelcast.toolkit.actuator.toolkit-endpoint", name = "enabled", havingValue = "true")
public class HazelcastToolkitEndpointAutoConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public HazelcastToolkitEndpoint hazelcastToolkitEndpoint(
            HazelcastInstance instance, ListableBeanFactory beans, HzToolkitProperties properties) {
        return new HazelcastToolkitEndpoint(new HazelcastToolkitDiagnostics(instance, beans, properties));
    }
}
