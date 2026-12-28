package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastClientProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastIMapNearCacheMetricsBinder;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ConfigurationCondition;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Spring must not inspect the public diagnostic factory without javax.cache. */
@AutoConfiguration
@SingleClient
@ConditionalOnMissingClass("javax.cache.CacheManager")
@AutoConfigureBefore({HazelcastNativeSpringCacheAutoConfiguration.class, HazelcastHealthAutoConfiguration.class,
        HazelcastToolkitEndpointAutoConfiguration.class, HazelcastActuatorAutoConfiguration.class,
        HazelcastHibernateL2AutoConfiguration.class, HazelcastHibernateL2CustomizerAutoConfiguration.class})
@Conditional(HazelcastToolkitWithoutJCacheAutoConfiguration.NotExcluded.class)
class HazelcastToolkitWithoutJCacheAutoConfiguration extends HazelcastToolkitBeans {

    // Non-proxied private factories bind at runtime without generating duplicate
    // metadata for the public configuration's two property groups.
    @Bean
    @ConditionalOnMissingBean
    @ConfigurationProperties(prefix = "hazelcast.client")
    private HazelcastClientProperties hazelcastClientProperties() {
        return new HazelcastClientProperties();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConfigurationProperties(prefix = "hazelcast.toolkit")
    private HzToolkitProperties hzToolkitProperties() {
        return new HzToolkitProperties();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({HazelcastIMapNearCacheMetricsBinder.class, MeterRegistry.class})
    @ConditionalOnProperty(prefix = "hazelcast.toolkit.instance", name = "mode", havingValue = "client", matchIfMissing = true)
    static class IMapNearCacheMetricsConfiguration {
        @Bean
        @ConditionalOnProperty(prefix = "hazelcast.toolkit.metrics", name = "enabled", havingValue = "true")
        @ConditionalOnMissingBean(value = HazelcastIMapNearCacheMetricsBinder.class, name = "hazelcastNearCacheMetricsBinder")
        HazelcastIMapNearCacheMetricsBinder hazelcastNearCacheMetricsBinder(
                HazelcastInstance instance, HzToolkitProperties properties) {
            var metrics = properties.getMetrics();
            return new HazelcastIMapNearCacheMetricsBinder(instance,
                    metrics.getNearCacheInclude(), metrics.getNearCacheExclude());
        }
    }

    static final class NotExcluded implements ConfigurationCondition {
        @Override
        public ConfigurationPhase getConfigurationPhase() {
            return ConfigurationPhase.REGISTER_BEAN;
        }

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            // Respect both @EnableAutoConfiguration exclusions and spring.autoconfigure.exclude.
            String original = HazelcastToolkitWithoutJCacheAutoConfiguration.class.getPackageName()
                    + ".HazelcastToolkitAutoConfiguration";
            return !ConditionEvaluationReport.get(context.getBeanFactory()).getExclusions().contains(original);
        }
    }
}
