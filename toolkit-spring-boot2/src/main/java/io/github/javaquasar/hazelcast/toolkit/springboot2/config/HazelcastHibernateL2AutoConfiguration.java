package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HibernateL2MetricsBinder;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.cache.CacheManager;
import javax.persistence.EntityManagerFactory;

/**
 * Auto-configuration for Hibernate second-level cache backed by Hazelcast.
 *
 * <p>Activated when {@code hazelcast.toolkit.hibernate.l2.enabled=true} is set
 * and {@link HibernatePropertiesCustomizer} is on the classpath (i.e. Spring Data JPA
 * is present).
 *
 * <p>This is the Spring Boot 2 / Hibernate 5 variant.  The only difference from the
 * Boot 3 version is the JCache {@code RegionFactory} class name:
 * {@code org.hibernate.cache.jcache.JCacheRegionFactory} (no {@code internal} package).
 *
 * <h2>Default behaviour ({@code extended-config=false})</h2>
 * <ul>
 *   <li>{@code JCACHE} mode: only {@code hibernate.cache.use_second_level_cache=true}.</li>
 *   <li>Native modes: additionally set {@code region.factory_class} and
 *       topology-appropriate instance properties.</li>
 * </ul>
 *
 * <h2>Full wiring ({@code extended-config=true})</h2>
 * <p>Applies the complete property set using {@code putIfAbsent}.
 *
 * <p>Without Micrometer the companion configuration applies the same customizer
 * without exposing the optional binder signature to Spring introspection.
 *
 * @see HazelcastJCacheAutoConfiguration
 * @see HzToolkitProperties.Hibernate.L2
 */
@Configuration(proxyBeanMethods = false)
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
