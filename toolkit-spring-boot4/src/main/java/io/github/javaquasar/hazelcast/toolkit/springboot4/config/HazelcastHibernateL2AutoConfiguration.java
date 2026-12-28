package io.github.javaquasar.hazelcast.toolkit.springboot4.config;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HibernateL2MetricsBinder;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;

import javax.cache.CacheManager;
import jakarta.persistence.EntityManagerFactory;

/**
 * Auto-configuration for Hibernate second-level cache backed by Hazelcast.
 *
 * <p>Activated when {@code hazelcast.toolkit.hibernate.l2.enabled=true} is set
 * and the Boot 4 Hibernate module provides {@link HibernatePropertiesCustomizer}.
 *
 * <h2>Default behaviour ({@code extended-config=false})</h2>
 * <p>Applies the absolute minimum:
 * <ul>
 *   <li>{@code JCACHE} mode: only {@code hibernate.cache.use_second_level_cache=true}.</li>
 *   <li>{@code HAZELCAST_LOCAL} / {@code HAZELCAST} mode: additionally sets
 *       {@code hibernate.cache.region.factory_class} and topology-appropriate instance properties.</li>
 * </ul>
 *
 * <h2>Full wiring ({@code extended-config=true})</h2>
 * <p>Applies the complete property set using {@code putIfAbsent} — values already present
 * in {@code spring.jpa.properties.*} always take precedence.
 *
 * <p>Without Micrometer the companion configuration applies the same customizer
 * without exposing the optional binder signature to Spring introspection.
 *
 * @see HazelcastJCacheAutoConfiguration
 * @see HzToolkitProperties.Hibernate.L2
 */
@AutoConfiguration
@AutoConfigureAfter({HazelcastToolkitAutoConfiguration.class, HazelcastJCacheAutoConfiguration.class})
@ConditionalOnClass({HibernatePropertiesCustomizer.class, MeterRegistry.class, EntityManagerFactory.class, CacheManager.class})
@ConditionalOnProperty(prefix = "hazelcast.toolkit.hibernate.l2", name = "enabled", havingValue = "true")
public class HazelcastHibernateL2AutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "hazelcastHibernateL2PropertiesCustomizer")
    public HibernatePropertiesCustomizer hazelcastHibernateL2PropertiesCustomizer(
            HazelcastInstance hazelcastInstance,
            ObjectProvider<CacheManager> cacheManagerProvider,
            HzToolkitProperties toolkitProperties) {
        return HazelcastHibernateL2CustomizerAutoConfiguration.createCustomizer(
                hazelcastInstance, () -> cacheManagerProvider.getIfAvailable(), toolkitProperties);
    }

    @Bean
    @ConditionalOnClass({HibernateL2MetricsBinder.class, MeterRegistry.class, EntityManagerFactory.class})
    @ConditionalOnProperty(prefix = "hazelcast.toolkit.metrics", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean
    public HibernateL2MetricsBinder hibernateL2MetricsBinder(
            EntityManagerFactory entityManagerFactory,
            HzToolkitProperties properties) {
        return new HibernateL2MetricsBinder(entityManagerFactory, properties);
    }
}
