package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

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
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;

import javax.cache.CacheManager;
import jakarta.persistence.EntityManagerFactory;

/**
 * Auto-configuration for Hibernate second-level cache backed by Hazelcast.
 *
 * <p>Activated when {@code hazelcast.toolkit.hibernate.l2.enabled=true} is set
 * and {@link HibernatePropertiesCustomizer} is on the classpath (i.e. Spring Data JPA
 * is present).
 *
 * <h2>Default behaviour ({@code extended-config=false})</h2>
 * <p>Applies the absolute minimum — the toolkit is non-intrusive by default:
 * <ul>
 *   <li>{@code JCACHE} mode: only {@code hibernate.cache.use_second_level_cache=true}.</li>
 *   <li>{@code HAZELCAST_LOCAL} / {@code HAZELCAST} mode: additionally sets
 *       {@code hibernate.cache.region.factory_class} and topology-appropriate instance properties
 *       (skipped with a warning if {@code region.factory_class} is already configured).</li>
 * </ul>
 *
 * <h2>Full wiring ({@code extended-config=true})</h2>
 * <p>Applies the complete property set using {@code putIfAbsent} — values already present
 * in {@code spring.jpa.properties.*} always take precedence.  For JCACHE mode this adds
 * {@code region.factory_class}, the Hazelcast JCache provider and {@code CacheManager}
 * binding, {@code use_query_cache}, and {@code generate_statistics}.
 *
 * <h2>RegionFactory class names (Hibernate 6 / Boot 3)</h2>
 * <ul>
 *   <li>JCACHE: {@code org.hibernate.cache.jcache.internal.JCacheRegionFactory}</li>
 *   <li>HAZELCAST_LOCAL: {@code com.hazelcast.hibernate.HazelcastLocalCacheRegionFactory}</li>
 *   <li>HAZELCAST: {@code com.hazelcast.hibernate.HazelcastCacheRegionFactory}</li>
 * </ul>
 *
 * <p>Without Micrometer the companion configuration applies the same customizer
 * without exposing the optional binder signature to Spring introspection.
 *
 * @see HazelcastJCacheAutoConfiguration
 * @see HzToolkitProperties.Hibernate.L2
 */
@AutoConfiguration
@SingleClient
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
