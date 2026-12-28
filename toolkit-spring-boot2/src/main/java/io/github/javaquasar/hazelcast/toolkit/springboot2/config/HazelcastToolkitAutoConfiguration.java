package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.spring.context.SpringManagedContext;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastClientProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastIMapNearCacheMetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HzToolkitMetricsController;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.ApplicationContext;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;

import javax.cache.CacheManager;

/**
 * Core Boot 2 auto-configuration for the Hazelcast toolkit.
 *
 * <p>Provides:
 * <ul>
 *   <li>Property-binding beans ({@link HazelcastClientProperties}, {@link HzToolkitProperties})
 *   <li>A configured {@link HazelcastInstance} Hazelcast client
 *   <li>Automatic {@code @HzIMapListener} registration
 *   <li>Optional metrics REST controller
 * </ul>
 *
 * <p>JCache and Hibernate second-level cache auto-configuration are handled by the
 * companion classes {@link HazelcastJCacheAutoConfiguration} and
 * {@link HazelcastHibernateL2AutoConfiguration}, both of which are registered in
 * {@code META-INF/spring.factories} and ordered to run after this class.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(CacheManager.class)
public class HazelcastToolkitAutoConfiguration extends HazelcastToolkitBeans {

    @Bean
    @ConditionalOnMissingBean
    @ConfigurationProperties(prefix = "hazelcast.client")
    public HazelcastClientProperties hazelcastClientProperties() {
        return new HazelcastClientProperties();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConfigurationProperties(prefix = "hazelcast.toolkit")
    public HzToolkitProperties hzToolkitProperties() {
        return new HzToolkitProperties();
    }

    @Bean
    @ConditionalOnMissingBean
    @Override
    public ClassScanner classScanner() {
        return super.classScanner();
    }

    /** Retained for direct callers of the original factory method. */
    @Override
    public HazelcastClientFactory hazelcastClientFactory(ClassScanner scanner,
                                                         HzToolkitProperties properties,
                                                         ObjectProvider<HazelcastClientConfigCustomizer> customizers) {
        return super.hazelcastClientFactory(scanner, properties, customizers);
    }

    @Bean("hazelcastClientFactory")
    @ConditionalOnMissingBean
    @Override
    HazelcastClientFactory managedClientFactory(ClassScanner scanner, HzToolkitProperties properties,
                                                ListableBeanFactory beans,
                                                ObjectProvider<HazelcastClientConfigCustomizer> customizers) {
        return super.managedClientFactory(scanner, properties, beans, customizers);
    }

    /** Retained for direct callers of the original factory method. */
    @Override
    public HazelcastMemberFactory hazelcastMemberFactory(ClassScanner scanner,
                                                         ObjectProvider<HazelcastMemberConfigCustomizer> customizers) {
        return super.hazelcastMemberFactory(scanner, customizers);
    }

    @Bean("hazelcastMemberFactory")
    @ConditionalOnMissingBean
    @Override
    HazelcastMemberFactory managedMemberFactory(ClassScanner scanner, HzToolkitProperties properties,
                                                ListableBeanFactory beans,
                                                ObjectProvider<HazelcastMemberConfigCustomizer> customizers) {
        return super.managedMemberFactory(scanner, properties, beans, customizers);
    }

    @Bean
    @Override
    public HazelcastClientConfigCustomizer hazelcastEnterpriseLicenseKeyCustomizer(
            HazelcastClientProperties props,
            HzToolkitProperties toolkitProps) {
        return super.hazelcastEnterpriseLicenseKeyCustomizer(props, toolkitProps);
    }

    @Bean
    @ConditionalOnMissingBean(HazelcastInstance.class)
    @ConditionalOnProperty(prefix = "hazelcast.toolkit.instance", name = "mode", havingValue = "client", matchIfMissing = true)
    @Override
    public HazelcastInstance hazelcastInstance(HazelcastClientFactory factory,
                                               HazelcastClientProperties props,
                                               HzToolkitProperties toolkitProps,
                                               Environment environment) {
        return super.hazelcastInstance(factory, props, toolkitProps, environment);
    }

    @Bean
    @ConditionalOnMissingBean(HazelcastInstance.class)
    @ConditionalOnProperty(prefix = "hazelcast.toolkit.instance", name = "mode", havingValue = "member")
    @Override
    public HazelcastInstance hazelcastMemberInstance(HazelcastMemberFactory factory,
                                                     HazelcastClientProperties props,
                                                     HzToolkitProperties toolkitProps) {
        return super.hazelcastMemberInstance(factory, props, toolkitProps);
    }

    @Bean
    @Order(0)
    @ConditionalOnClass(SpringManagedContext.class)
    @ConditionalOnMissingBean(name = "hazelcastSpringManagedContextMemberConfigCustomizer")
    @Override
    public HazelcastMemberConfigCustomizer hazelcastSpringManagedContextMemberConfigCustomizer(
            ApplicationContext applicationContext) {
        return super.hazelcastSpringManagedContextMemberConfigCustomizer(applicationContext);
    }

    @Bean
    @Order(0)
    @ConditionalOnMissingBean(name = "hazelcastSlf4jLoggingMemberConfigCustomizer")
    @Override
    public HazelcastMemberConfigCustomizer hazelcastSlf4jLoggingMemberConfigCustomizer() {
        return super.hazelcastSlf4jLoggingMemberConfigCustomizer();
    }

    @Bean
    @Override
    public HazelcastMemberConfigCustomizer hazelcastMemberEnterpriseLicenseKeyCustomizer(
            HazelcastClientProperties props,
            HzToolkitProperties toolkitProps) {
        return super.hazelcastMemberEnterpriseLicenseKeyCustomizer(props, toolkitProps);
    }

    @Bean
    @ConditionalOnBean(HazelcastInstance.class)
    @Override
    public HzListenersAutoRegistrar hzListenersAutoRegistrar(HazelcastInstance hazelcastInstance,
                                                             ListableBeanFactory beanFactory) {
        return super.hzListenersAutoRegistrar(hazelcastInstance, beanFactory);
    }

    @Bean
    @ConditionalOnBean(HazelcastInstance.class)
    @ConditionalOnClass({HzToolkitMetricsController.class, CacheManager.class})
    @ConditionalOnProperty(prefix = "hazelcast.toolkit.metrics.diagnostic-endpoint", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean
    public HzToolkitMetricsController hzToolkitMetricsController(CacheManager cacheManager,
                                                                 HazelcastInstance hazelcastInstance) {
        return new HzToolkitMetricsController(cacheManager, hazelcastInstance);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({HazelcastNearCacheMetricsBinder.class, MeterRegistry.class, CacheManager.class})
    @ConditionalOnProperty(
            prefix = "hazelcast.toolkit.instance",
            name = "mode",
            havingValue = "client",
            matchIfMissing = true
    )
    static class ClientNearCacheMetricsConfiguration {

        @Bean
        @ConditionalOnProperty(prefix = "hazelcast.toolkit.metrics", name = "enabled", havingValue = "true")
        @ConditionalOnMissingBean(value = {HazelcastNearCacheMetricsBinder.class, HazelcastIMapNearCacheMetricsBinder.class},
                name = "hazelcastNearCacheMetricsBinder")
        HazelcastNearCacheMetricsBinder hazelcastNearCacheMetricsBinder(
                CacheManager cacheManager,
                HazelcastInstance hazelcastInstance, HzToolkitProperties properties) {
            var metrics = properties.getMetrics();
            return new HazelcastNearCacheMetricsBinder(cacheManager, hazelcastInstance,
                    metrics.getNearCacheInclude(), metrics.getNearCacheExclude());
        }
    }
}
