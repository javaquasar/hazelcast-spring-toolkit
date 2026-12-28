package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import com.hazelcast.cache.HazelcastCachingProvider;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastHibernateInstanceConfigurer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Hibernate.L2;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Hibernate.L2.RegionFactoryType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.ClassUtils;

import javax.cache.CacheManager;
import java.util.function.Supplier;

/** Keeps L2 independent of the public, Micrometer-typed factory. */
@AutoConfiguration
@SingleClient
@AutoConfigureAfter({HazelcastToolkitAutoConfiguration.class, HazelcastJCacheAutoConfiguration.class})
@ConditionalOnClass({HibernatePropertiesCustomizer.class, CacheManager.class})
@ConditionalOnProperty(prefix = "hazelcast.toolkit.hibernate.l2", name = "enabled", havingValue = "true")
@ConditionalOnMissingClass("io.micrometer.core.instrument.MeterRegistry")
class HazelcastHibernateL2CustomizerAutoConfiguration {

    private static final String ORIGINAL_CONFIGURATION =
            HazelcastHibernateL2CustomizerAutoConfiguration.class.getPackageName() + ".HazelcastHibernateL2AutoConfiguration";
    private static final Logger log = LoggerFactory.getLogger(ORIGINAL_CONFIGURATION);

    private static final String JCACHE_REGION_FACTORY =
            "org.hibernate.cache.jcache.internal.JCacheRegionFactory";
    private static final String HAZELCAST_LOCAL_REGION_FACTORY =
            "com.hazelcast.hibernate.HazelcastLocalCacheRegionFactory";
    private static final String HAZELCAST_REGION_FACTORY =
            "com.hazelcast.hibernate.HazelcastCacheRegionFactory";

    @Bean
    @Conditional(NotExcluded.class)
    @ConditionalOnMissingBean(name = "hazelcastHibernateL2PropertiesCustomizer")
    HibernatePropertiesCustomizer hazelcastHibernateL2PropertiesCustomizer(
            HazelcastInstance hazelcastInstance,
            ObjectProvider<CacheManager> cacheManagerProvider,
            HzToolkitProperties toolkitProperties) {

        return createCustomizer(hazelcastInstance, () -> cacheManagerProvider.getIfAvailable(), toolkitProperties);
    }

    // Boot records both annotation and property exclusions before registering beans.
    static final class NotExcluded implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return !ConditionEvaluationReport.get(context.getBeanFactory()).getExclusions()
                    .contains(ORIGINAL_CONFIGURATION);
        }
    }

    static HibernatePropertiesCustomizer createCustomizer(
            HazelcastInstance hazelcastInstance,
            Supplier<?> cacheManagerSupplier,
            HzToolkitProperties toolkitProperties) {
        L2 l2 = toolkitProperties.getHibernate().getL2();
        Mode instanceMode = toolkitProperties.getInstance().getMode();
        validateNativeModeClasspath(l2.getRegionFactory());

        return properties -> {
            // Always apply the master switch — harmless and the user opted in via enabled=true.
            properties.putIfAbsent("hibernate.cache.use_second_level_cache", true);

            if (l2.isExtendedConfig()) {
                applyFullSet(properties, l2, hazelcastInstance, instanceMode, cacheManagerSupplier);
            } else {
                applyMinimumNativeSet(properties, l2, hazelcastInstance, instanceMode);
            }
        };
    }

    /**
     * Applies the full property set using {@code putIfAbsent}.
     * Logs a warning if {@code region.factory_class} is already configured, then
     * proceeds; existing non-topology values still win.
     */
    private static void applyFullSet(
            java.util.Map<String, Object> properties,
            L2 l2,
            HazelcastInstance hazelcastInstance,
            Mode instanceMode,
            Supplier<?> cacheManagerSupplier) {

        warnIfRegionFactoryAlreadySet(properties);

        if (l2.getRegionFactory() == RegionFactoryType.JCACHE) {
            Object cacheManager = cacheManagerSupplier.get();
            if (cacheManager == null) {
                throw new IllegalStateException(
                        "hazelcast.toolkit.hibernate.l2.extended-config=true with region-factory=JCACHE " +
                        "requires a javax.cache.CacheManager bean. " +
                        "Ensure HazelcastJCacheAutoConfiguration is active and javax.cache is on the classpath."
                );
            }
            properties.putIfAbsent("hibernate.cache.region.factory_class", JCACHE_REGION_FACTORY);
            properties.putIfAbsent("hibernate.javax.cache.provider", HazelcastCachingProvider.class.getName());
            properties.putIfAbsent("hibernate.javax.cache.cache_manager", cacheManager);
        } else {
            properties.putIfAbsent("hibernate.cache.region.factory_class", nativeFactoryClass(l2.getRegionFactory()));
            HazelcastHibernateInstanceConfigurer.apply(properties, hazelcastInstance, instanceMode);
        }

        properties.putIfAbsent("hibernate.cache.use_query_cache", l2.isUseQueryCache());
        properties.putIfAbsent("hibernate.generate_statistics", l2.isUseStatistics());
    }

    /**
     * Applies only what is strictly necessary for native modes to function.
     * Skips {@code region.factory_class} with a warning if it is already present,
     * while still binding that factory to the live Hazelcast topology.
     * For JCACHE mode, does nothing beyond the already-set {@code use_second_level_cache}.
     */
    private static void applyMinimumNativeSet(
            java.util.Map<String, Object> properties,
            L2 l2,
            HazelcastInstance hazelcastInstance,
            Mode instanceMode) {

        if (l2.getRegionFactory() == RegionFactoryType.JCACHE) {
            return; // use_second_level_cache=true already set; nothing else in minimal JCACHE mode
        }

        if (properties.containsKey("hibernate.cache.region.factory_class")) {
            log.warn(
                    "Hazelcast toolkit Hibernate L2: region-factory={} requested but " +
                    "hibernate.cache.region.factory_class is already set to '{}'. " +
                    "Keeping the existing region factory and binding it to the live Hazelcast topology.",
                    l2.getRegionFactory(),
                    properties.get("hibernate.cache.region.factory_class")
            );
            HazelcastHibernateInstanceConfigurer.apply(properties, hazelcastInstance, instanceMode);
            return;
        }

        properties.putIfAbsent("hibernate.cache.region.factory_class", nativeFactoryClass(l2.getRegionFactory()));
        HazelcastHibernateInstanceConfigurer.apply(properties, hazelcastInstance, instanceMode);
    }

    /**
     * Logs a warning when {@code extended-config=true} but {@code region.factory_class}
     * is already configured — the existing value will still win due to {@code putIfAbsent}.
     */
    private static void warnIfRegionFactoryAlreadySet(java.util.Map<String, Object> properties) {
        Object existing = properties.get("hibernate.cache.region.factory_class");
        if (existing != null) {
            log.warn(
                    "Hazelcast toolkit Hibernate L2: extended-config=true but " +
                    "hibernate.cache.region.factory_class is already set to '{}'. " +
                    "Proceeding with putIfAbsent — the existing value will not be changed.",
                    existing
            );
        }
    }

    private static String nativeFactoryClass(RegionFactoryType type) {
        return switch (type) {
            case HAZELCAST_LOCAL -> HAZELCAST_LOCAL_REGION_FACTORY;
            case HAZELCAST -> HAZELCAST_REGION_FACTORY;
            default -> throw new IllegalArgumentException("Not a native region factory type: " + type);
        };
    }

    /**
     * Fails fast at bean creation if a native region factory is requested but the
     * required {@code hazelcast-hibernate} class is not on the classpath.
     */
    private static void validateNativeModeClasspath(RegionFactoryType type) {
        if (type == RegionFactoryType.JCACHE) {
            return;
        }
        String className = type == RegionFactoryType.HAZELCAST_LOCAL
                ? HAZELCAST_LOCAL_REGION_FACTORY
                : HAZELCAST_REGION_FACTORY;
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        if (!ClassUtils.isPresent(className, classLoader)) {
            throw new IllegalStateException(
                    "Hazelcast toolkit Hibernate L2: region-factory=" + type +
                    " requires '" + className + "' on the classpath. " +
                    "Add the following dependency: implementation 'com.hazelcast:hazelcast-hibernate:<version>'"
            );
        }
    }
}
