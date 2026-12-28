package io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient;

import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.ConfigurationPropertyState;
import org.springframework.context.annotation.Bean;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.interceptor.CacheAspectSupport;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@AutoConfiguration
class MultiClientAutoConfiguration {
    private static final String ENABLED = "hazelcast.toolkit.multi-client.enabled";

    // Reject a missing opt-in before Spring can instantiate a single-client factory.
    @Bean
    static BeanFactoryPostProcessor checkMultiClientSettings(Environment environment) {
        return beans -> {
            String flag = environment.getProperty(ENABLED, "false");
            int definitions = beans.getBeanNamesForType(MultiClientBindings.class, true, false).length;
            if ("false".equalsIgnoreCase(flag) && definitions == 0) return;
            if (!"true".equalsIgnoreCase(flag)) {
                throw new IllegalStateException("MultiClientBindings requires " + ENABLED + "=true");
            }
            if (ConditionEvaluationReport.get(beans).getExclusions()
                    .contains(HazelcastToolkitAutoConfiguration.class.getName())) {
                throw new IllegalStateException("Remove the HazelcastToolkitAutoConfiguration exclusion for " + ENABLED);
            }
            if (definitions != 1) {
                throw new IllegalStateException("Provide exactly one MultiClientBindings singleton");
            }
            int wrappers = beans.getBeanNamesForType(CacheManager.class, true, false).length;
            boolean caching = beans.getBeanNamesForType(CacheAspectSupport.class, true, false).length != 0;
            if ((caching || wrappers != 0) && (wrappers != 2 ||
                    beans.getBeanNamesForType(CachingConfigurer.class, true, false).length != 1)) {
                throw new IllegalStateException("Spring Cache requires two explicit JCache wrappers and a CachingConfigurer");
            }
            for (String key : new String[]{"hazelcast.client", "hazelcast.toolkit.instance.mode",
                    "hazelcast.toolkit.cluster-name", "hazelcast.toolkit.enterprise-license-key",
                    "hazelcast.toolkit.network", "hazelcast.toolkit.client", "hazelcast.toolkit.member",
                    "hazelcast.toolkit.compact", "hazelcast.toolkit.near-cache", "hazelcast.toolkit.spring-cache.mode"}) {
                var name = ConfigurationPropertyName.of(key);
                for (var source : ConfigurationPropertySources.get(environment)) {
                    if (source.getConfigurationProperty(name) != null ||
                            source.containsDescendantOf(name) == ConfigurationPropertyState.PRESENT) {
                        throw new IllegalStateException("Remove single-instance setting " + key + " for " + ENABLED);
                    }
                }
            }
            for (String feature : new String[]{"hibernate.l2", "metrics.diagnostic-endpoint", "health",
                    "actuator.toolkit-endpoint", "actuator.near-cache-check"}) {
                String key = "hazelcast.toolkit." + feature + ".enabled";
                if (Binder.get(environment).bind(key, Boolean.class).orElse(false)) {
                    throw new IllegalStateException(key + " is not supported with " + ENABLED);
                }
            }
        };
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = ENABLED, havingValue = "true")
    static class Enabled {
        @Bean
        HazelcastClientRegistry hazelcastClientRegistry(ConfigurableListableBeanFactory beans, Environment environment) {
            var properties = Binder.get(environment).bindOrCreate("hazelcast.toolkit", HzToolkitProperties.class);
            return new HazelcastClientRegistry(beans, properties);
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(MeterBinder.class)
        @ConditionalOnProperty(name = "hazelcast.toolkit.metrics.enabled", havingValue = "true")
        static class Metrics {
            @Bean
            MeterBinder multiClientNearCacheMetrics(HazelcastClientRegistry clients) {
                return new ClientMeters(clients);
            }
        }
    }
}
