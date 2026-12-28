package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HibernateL2MetricsBinder;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

import jakarta.persistence.EntityManagerFactory;

/** Spring resolves generic bean parameters even when a provider is never queried. */
@AutoConfiguration
@SingleClient
@AutoConfigureAfter(value = HazelcastToolkitWithoutJCacheAutoConfiguration.class,
        name = "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration")
@ConditionalOnClass(HibernatePropertiesCustomizer.class)
@ConditionalOnMissingClass("javax.cache.CacheManager")
@ConditionalOnProperty(prefix = "hazelcast.toolkit.hibernate.l2", name = "enabled", havingValue = "true")
class HazelcastHibernateL2WithoutJCacheAutoConfiguration {

    @Bean
    @Conditional(HazelcastHibernateL2CustomizerAutoConfiguration.NotExcluded.class)
    @ConditionalOnMissingBean(name = "hazelcastHibernateL2PropertiesCustomizer")
    HibernatePropertiesCustomizer hazelcastHibernateL2PropertiesCustomizer(
            HazelcastInstance instance, HzToolkitProperties properties) {
        return HazelcastHibernateL2CustomizerAutoConfiguration.createCustomizer(instance, () -> null, properties);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({HibernateL2MetricsBinder.class, MeterRegistry.class, EntityManagerFactory.class})
    @ConditionalOnProperty(prefix = "hazelcast.toolkit.metrics", name = "enabled", havingValue = "true")
    static class MetricsConfiguration {

        @Bean
        @Conditional(HazelcastHibernateL2CustomizerAutoConfiguration.NotExcluded.class)
        @ConditionalOnBean(EntityManagerFactory.class)
        @ConditionalOnMissingBean
        HibernateL2MetricsBinder hibernateL2MetricsBinder(
                EntityManagerFactory entityManagerFactory, HzToolkitProperties properties) {
            return new HibernateL2MetricsBinder(entityManagerFactory, properties);
        }
    }
}
