package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HibernateL2MetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HzToolkitMetricsController;
import io.github.javaquasar.hazelcast.toolkit.metrics.test.ClientMetricsContract;
import io.github.javaquasar.hazelcast.toolkit.springboot3.actuator.HazelcastNearCacheEndpoint;
import io.github.javaquasar.hazelcast.toolkit.springboot3.actuator.HazelcastToolkitHealthIndicator;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.cache.CacheManager;
import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Boot3AutoConfigurationConditionTest extends ClientMetricsContract {

    Boot3AutoConfigurationConditionTest() {
        super(namedHazelcastInstance("supplied-client"), proxy(CacheManager.class),
                HazelcastToolkitAutoConfiguration.class, ConfigurationPropertiesAutoConfiguration.class,
                HazelcastDiagnosticsAutoConfiguration.class);
    }

    private final ApplicationContextRunner toolkitContext = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    HazelcastToolkitAutoConfiguration.class,
                    HazelcastDiagnosticsAutoConfiguration.class,
                    HazelcastHibernateL2AutoConfiguration.class
            ))
            .withUserConfiguration(TestInfrastructure.class);

    private final ApplicationContextRunner actuatorContext = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    HazelcastToolkitAutoConfiguration.class,
                    HazelcastActuatorAutoConfiguration.class
            ))
            .withUserConfiguration(TestInfrastructure.class);

    private final ApplicationContextRunner healthContext = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    HazelcastToolkitAutoConfiguration.class,
                    HazelcastHealthAutoConfiguration.class
            ))
            .withUserConfiguration(TestInfrastructure.class);

    @Test
    void defaultInstanceModeCreatesClientHazelcastInstance() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HazelcastToolkitAutoConfiguration.class))
                .withUserConfiguration(TestInstanceFactories.class)
                .run(context -> assertThat(context.getBean(HazelcastInstance.class).toString())
                        .isEqualTo("client-hazelcast-instance"));
    }

    @Test
    void memberInstanceModeCreatesConfiguredLiteMemberHazelcastInstance() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class
                ))
                .withUserConfiguration(TestInstanceFactories.class)
                .withPropertyValues(
                        "hazelcast.toolkit.instance.mode=member",
                        "hazelcast.toolkit.member.lite-member=true"
                )
                .run(context -> {
                    assertThat(context.getBean(HzToolkitProperties.class).getMember().isLiteMember()).isTrue();
                    assertThat(context.getBean(HazelcastInstance.class).toString())
                            .isEqualTo("member-hazelcast-instance");
                    assertThat(context.getBean(TestHazelcastMemberFactory.class).liteMember).isTrue();
                });
    }

    @Test
    void noneInstanceModeDoesNotCreateHazelcastInstance() {
        CacheManager manager = proxy(CacheManager.class);
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HazelcastToolkitAutoConfiguration.class,
                        HazelcastDiagnosticsAutoConfiguration.class))
                .withUserConfiguration(TestInstanceFactories.class)
                .withBean(CacheManager.class, () -> manager)
                .withPropertyValues("hazelcast.toolkit.instance.mode=none",
                        "hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(HazelcastInstance.class)
                            .doesNotHaveBean(HzToolkitMetricsController.class);
                    assertThat(context.getBean(CacheManager.class)).isSameAs(manager);
                });
    }

    @Test
    void diagnosticsCompanionRequiresSingleClientEvenWithBothBeans() {
        var runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HazelcastDiagnosticsAutoConfiguration.class))
                .withBean(HazelcastInstance.class, () -> namedHazelcastInstance("supplied"))
                .withBean(CacheManager.class, () -> proxy(CacheManager.class))
                .withPropertyValues("hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true");
        runner.run(context -> assertThat(context).hasSingleBean(HzToolkitMetricsController.class));
        runner.withPropertyValues("hazelcast.toolkit.multi-client.enabled=true")
                .run(context -> assertThat(context).hasNotFailed()
                        .hasSingleBean(HazelcastInstance.class)
                        .hasSingleBean(CacheManager.class)
                        .doesNotHaveBean(HzToolkitMetricsController.class));
    }

    @Test
    void diagnosticFactoryRetainsDirectCallWithoutRegisteringTwice() throws Throwable {
        var original = HazelcastToolkitAutoConfiguration.class;
        var factory = MethodHandles.publicLookup().findVirtual(original, "hzToolkitMetricsController",
                MethodType.methodType(HzToolkitMetricsController.class, CacheManager.class, HazelcastInstance.class));
        var instance = namedHazelcastInstance("direct");
        var manager = proxy(CacheManager.class);
        var controller = (HzToolkitMetricsController) factory.invokeExact(
                new HazelcastToolkitAutoConfiguration(), manager, instance);
        assertThat(controller).isNotNull();
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(original))
                .withBean(HazelcastInstance.class, () -> instance)
                .withBean(CacheManager.class, () -> manager)
                .withPropertyValues("hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true")
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(HzToolkitMetricsController.class));
    }

    @Test
    void diagnosticControllerIsControlledSeparatelyFromMicrometerMetrics() {
        toolkitContext
                .withPropertyValues("hazelcast.toolkit.metrics.enabled=true")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(HzToolkitMetricsController.class);
                    assertThat(context).hasSingleBean(HazelcastNearCacheMetricsBinder.class);
                    assertThat(context).doesNotHaveBean(HibernateL2MetricsBinder.class);
                });

        toolkitContext
                .withPropertyValues("hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(HzToolkitMetricsController.class);
                    assertThat(context).doesNotHaveBean(HazelcastNearCacheMetricsBinder.class);
                    assertThat(context).doesNotHaveBean(HibernateL2MetricsBinder.class);
                });
    }

    @Test
    void metricsBindersDoNotRequireMeterRegistryAtBeanCreationTime() {
        toolkitContext
                .withPropertyValues(
                        "hazelcast.toolkit.metrics.enabled=true",
                        "hazelcast.toolkit.hibernate.l2.enabled=true"
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean(MeterRegistry.class);
                    assertThat(context).hasSingleBean(HazelcastNearCacheMetricsBinder.class);
                    assertThat(context).hasSingleBean(HibernateL2MetricsBinder.class)
                            .hasBean("hibernateL2MetricsBinder");
                });
    }

    @Test
    void publicHibernateL2MetricsFactoryRetainsItsOriginalDescriptor() throws Throwable {
        var factory = MethodHandles.publicLookup().findVirtual(HazelcastHibernateL2AutoConfiguration.class,
                "hibernateL2MetricsBinder", MethodType.methodType(HibernateL2MetricsBinder.class,
                        EntityManagerFactory.class, HzToolkitProperties.class));
        HibernateL2MetricsBinder binder = (HibernateL2MetricsBinder) factory.invokeExact(
                new HazelcastHibernateL2AutoConfiguration(), proxy(EntityManagerFactory.class),
                new HzToolkitProperties());

        assertThat(binder).isNotNull();
    }

    @Test
    void nearCacheMetricsBinderUsesAutoConfiguredClientInstance() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HazelcastToolkitAutoConfiguration.class))
                .withUserConfiguration(TestInstanceFactories.class)
                .withBean(CacheManager.class, () -> proxy(CacheManager.class))
                .withPropertyValues("hazelcast.toolkit.metrics.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(HazelcastNearCacheMetricsBinder.class));
    }

    @Test
    void memberModeDoesNotCreateClientNearCacheMetricsBinder() {
        toolkitContext
                .withPropertyValues(
                        "hazelcast.toolkit.instance.mode=member",
                        "hazelcast.toolkit.metrics.enabled=true",
                        "hazelcast.toolkit.hibernate.l2.enabled=true"
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean(HazelcastNearCacheMetricsBinder.class);
                    assertThat(context).hasSingleBean(HibernateL2MetricsBinder.class);
                });
    }

    @Test
    void hibernateL2CustomizerRequiresExplicitProperty() {
        toolkitContext
                .run(context -> assertThat(context).doesNotHaveBean(HibernatePropertiesCustomizer.class));

        toolkitContext
                .withPropertyValues("hazelcast.toolkit.hibernate.l2.enabled=true")
                .run(context -> {
                    assertThat(context).hasBean("hazelcastHibernateL2PropertiesCustomizer");
                    assertThat(context).doesNotHaveBean(HibernateL2MetricsBinder.class);
                });
    }

    @Test
    void extendedJcacheHibernateModeFailsWhenCacheManagerIsUnavailable() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class,
                        HazelcastHibernateL2AutoConfiguration.class
                ))
                .withUserConfiguration(HazelcastOnlyInfrastructure.class)
                .withPropertyValues(
                        "hazelcast.toolkit.hibernate.l2.enabled=true",
                        "hazelcast.toolkit.hibernate.l2.extended-config=true",
                        "hazelcast.toolkit.hibernate.l2.region-factory=JCACHE"
                )
                .run(context -> {
                    HibernatePropertiesCustomizer customizer = context.getBean(
                            "hazelcastHibernateL2PropertiesCustomizer",
                            HibernatePropertiesCustomizer.class
                    );

                    assertThatThrownBy(() -> customizer.customize(new LinkedHashMap<>()))
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("requires a javax.cache.CacheManager bean");
                });
    }

    @Test
    void nativeHibernateModeFailsFastWhenHazelcastHibernateIsMissing() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class,
                        HazelcastHibernateL2AutoConfiguration.class
                ))
                .withUserConfiguration(HazelcastOnlyInfrastructure.class)
                .withClassLoader(new FilteredClassLoader("com.hazelcast.hibernate"))
                .withPropertyValues(
                        "hazelcast.toolkit.hibernate.l2.enabled=true",
                        "hazelcast.toolkit.hibernate.l2.region-factory=HAZELCAST_LOCAL"
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasMessageContaining("com.hazelcast.hibernate.HazelcastLocalCacheRegionFactory")
                            .hasMessageContaining("com.hazelcast:hazelcast-hibernate");
                });
    }

    @Test
    void nativeHibernateModeFallsBackToActualHazelcastInstanceNameForBrokenNativeClientName() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class,
                        HazelcastHibernateL2AutoConfiguration.class
                ))
                .withUserConfiguration(HazelcastOnlyInfrastructure.class)
                .withPropertyValues(
                        "hazelcast.toolkit.hibernate.l2.enabled=true",
                        "hazelcast.toolkit.hibernate.l2.region-factory=HAZELCAST"
                )
                .run(context -> {
                    HibernatePropertiesCustomizer customizer = context.getBean(
                            "hazelcastHibernateL2PropertiesCustomizer",
                            HibernatePropertiesCustomizer.class
                    );
                    LinkedHashMap<String, Object> hibernateProperties = new LinkedHashMap<>();
                    hibernateProperties.put("hibernate.cache.hazelcast.use_native_client", "true");
                    hibernateProperties.put("hibernate.cache.hazelcast.native_client_instance_name", "app-hz-client-");

                    customizer.customize(hibernateProperties);

                    assertThat(hibernateProperties)
                            .containsEntry("hibernate.cache.hazelcast.native_client_instance_name", "test-hazelcast-instance")
                            .containsEntry("hibernate.cache.hazelcast.instance.name", "test-hazelcast-instance");
                });
    }

    @Test
    void nativeHibernateModeBindsMemberWithoutNativeClientProperties() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class,
                        HazelcastHibernateL2AutoConfiguration.class
                ))
                .withUserConfiguration(HazelcastOnlyInfrastructure.class)
                .withPropertyValues(
                        "hazelcast.toolkit.instance.mode=member",
                        "hazelcast.toolkit.hibernate.l2.enabled=true",
                        "hazelcast.toolkit.hibernate.l2.region-factory=HAZELCAST"
                )
                .run(context -> {
                    HibernatePropertiesCustomizer customizer = context.getBean(
                            "hazelcastHibernateL2PropertiesCustomizer",
                            HibernatePropertiesCustomizer.class
                    );
                    LinkedHashMap<String, Object> hibernateProperties = new LinkedHashMap<>();

                    customizer.customize(hibernateProperties);

                    assertThat(hibernateProperties)
                            .containsEntry("hibernate.cache.hazelcast.use_native_client", false)
                            .containsEntry("hibernate.cache.hazelcast.instance.name", "test-hazelcast-instance")
                            .containsEntry("hibernate.cache.hazelcast.instance_name", "test-hazelcast-instance")
                            .doesNotContainKey("hibernate.cache.hazelcast.native_client_instance_name");
                });
    }

    @Test
    void nativeHibernateModeFallsBackEvenWhenRegionFactoryIsAlreadyConfigured() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class,
                        HazelcastHibernateL2AutoConfiguration.class
                ))
                .withUserConfiguration(HazelcastOnlyInfrastructure.class)
                .withPropertyValues(
                        "hazelcast.toolkit.hibernate.l2.enabled=true",
                        "hazelcast.toolkit.hibernate.l2.region-factory=HAZELCAST"
                )
                .run(context -> {
                    HibernatePropertiesCustomizer customizer = context.getBean(
                            "hazelcastHibernateL2PropertiesCustomizer",
                            HibernatePropertiesCustomizer.class
                    );
                    LinkedHashMap<String, Object> hibernateProperties = new LinkedHashMap<>();
                    hibernateProperties.put("hibernate.cache.region.factory_class", "com.hazelcast.hibernate.HazelcastCacheRegionFactory");
                    hibernateProperties.put("hibernate.cache.hazelcast.use_native_client", "true");
                    hibernateProperties.put("hibernate.cache.hazelcast.native_client_instance_name", "app-hz-client-");

                    customizer.customize(hibernateProperties);

                    assertThat(hibernateProperties)
                            .containsEntry("hibernate.cache.hazelcast.native_client_instance_name", "test-hazelcast-instance");
                });
    }

    @Test
    void actuatorEndpointRequiresExplicitPropertyAndEntityManagerFactory() {
        actuatorContext
                .run(context -> assertThat(context).doesNotHaveBean(HazelcastNearCacheEndpoint.class));

        actuatorContext
                .withPropertyValues("hazelcast.toolkit.actuator.near-cache-check.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(HazelcastNearCacheEndpoint.class));
    }

    @Test
    void actuatorEndpointBacksOffWithoutEntityManagerFactoryBean() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        HazelcastToolkitAutoConfiguration.class,
                        HazelcastHibernateL2AutoConfiguration.class,
                        HazelcastActuatorAutoConfiguration.class
                ))
                .withUserConfiguration(HazelcastOnlyInfrastructure.class)
                .withPropertyValues("hazelcast.toolkit.actuator.near-cache-check.enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(HazelcastNearCacheEndpoint.class));
    }

    @Test
    void healthIndicatorRequiresExplicitPropertyAndHazelcastInstance() {
        healthContext
                .run(context -> assertThat(context).doesNotHaveBean(HazelcastToolkitHealthIndicator.class));

        healthContext
                .withPropertyValues("hazelcast.toolkit.health.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(HazelcastToolkitHealthIndicator.class));

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HazelcastHealthAutoConfiguration.class))
                .withPropertyValues("hazelcast.toolkit.health.enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(HazelcastToolkitHealthIndicator.class));
    }

    @Test
    void healthIndicatorBacksOffForUserBeanWithCanonicalName() {
        HealthIndicator supplied = proxy(HealthIndicator.class);
        healthContext
                .withPropertyValues("hazelcast.toolkit.health.enabled=true")
                .withBean("hazelcastToolkitHealthIndicator", HealthIndicator.class, () -> supplied)
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(HazelcastToolkitHealthIndicator.class);
                    assertThat(context.getBean("hazelcastToolkitHealthIndicator")).isSameAs(supplied);
                });
    }

    @Test
    void healthIndicatorCoexistsWithDifferentlyNamedIndicatorOfSameType() {
        HazelcastToolkitHealthIndicator supplied = new HazelcastToolkitHealthIndicator(proxy(HazelcastInstance.class));
        healthContext
                .withPropertyValues("hazelcast.toolkit.health.enabled=true")
                .withBean("customHazelcastToolkitHealthIndicator", HazelcastToolkitHealthIndicator.class, () -> supplied)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeansOfType(HazelcastToolkitHealthIndicator.class))
                            .containsOnlyKeys("hazelcastToolkitHealthIndicator", "customHazelcastToolkitHealthIndicator");
                    assertThat(context.getBean("customHazelcastToolkitHealthIndicator")).isSameAs(supplied);
                    assertThat(context.getBean("hazelcastToolkitHealthIndicator")).isNotSameAs(supplied);
                });
    }

    @Test
    void userDefinedBeansTakePrecedence() {
        HibernatePropertiesCustomizer customizer = properties -> properties.put("application.l2", true);
        toolkitContext
                .withConfiguration(AutoConfigurations.of(HazelcastActuatorAutoConfiguration.class))
                .withUserConfiguration(UserDefinedBeans.class)
                .withBean("hazelcastHibernateL2PropertiesCustomizer", HibernatePropertiesCustomizer.class,
                        () -> customizer)
                .withPropertyValues(
                        "hazelcast.toolkit.metrics.enabled=true",
                        "hazelcast.toolkit.hibernate.l2.enabled=true",
                        "hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true",
                        "hazelcast.toolkit.actuator.near-cache-check.enabled=true"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(HazelcastNearCacheEndpoint.class);
                    assertThat(context).hasSingleBean(HazelcastNearCacheMetricsBinder.class);
                    assertThat(context).hasSingleBean(HibernateL2MetricsBinder.class);
                    assertThat(context).hasSingleBean(HzToolkitMetricsController.class);

                    assertThat(context.getBean(HazelcastNearCacheEndpoint.class))
                            .isSameAs(context.getBean("customHazelcastNearCacheEndpoint"));
                    assertThat(context.getBean(HazelcastNearCacheMetricsBinder.class))
                            .isSameAs(context.getBean("customHazelcastNearCacheMetricsBinder"));
                    assertThat(context.getBean(HibernateL2MetricsBinder.class))
                            .isSameAs(context.getBean("customHibernateL2MetricsBinder"));
                    assertThat(context).doesNotHaveBean("hibernateL2MetricsBinder")
                            .hasSingleBean(HibernatePropertiesCustomizer.class);
                    assertThat(context.getBean(HibernatePropertiesCustomizer.class)).isSameAs(customizer);
                    assertThat(context.getBean(HzToolkitMetricsController.class))
                            .isSameAs(context.getBean("customHzToolkitMetricsController"));
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class TestInfrastructure extends HazelcastOnlyInfrastructure {

        @Bean
        CacheManager cacheManager() {
            return proxy(CacheManager.class);
        }

        @Bean
        EntityManagerFactory entityManagerFactory() {
            return proxy(EntityManagerFactory.class);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class HazelcastOnlyInfrastructure {

        @Bean
        HazelcastInstance hazelcastInstance() {
            return proxy(HazelcastInstance.class);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TestInstanceFactories {

        @Bean
        HazelcastClientFactory hazelcastClientFactory() {
            return new TestHazelcastClientFactory();
        }

        @Bean
        TestHazelcastMemberFactory hazelcastMemberFactory() {
            return new TestHazelcastMemberFactory();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @SuppressWarnings("SpringJavaInjectionPointsAutowiringInspection")
    static class UserDefinedBeans {

        @Bean
        HazelcastNearCacheEndpoint customHazelcastNearCacheEndpoint(EntityManagerFactory entityManagerFactory) {
            return new HazelcastNearCacheEndpoint(entityManagerFactory, new HzToolkitProperties());
        }

        @Bean
        HazelcastNearCacheMetricsBinder customHazelcastNearCacheMetricsBinder(
                CacheManager cacheManager,
                HazelcastInstance hazelcastInstance) {
            return new HazelcastNearCacheMetricsBinder(cacheManager, hazelcastInstance);
        }

        @Bean
        HibernateL2MetricsBinder customHibernateL2MetricsBinder(EntityManagerFactory entityManagerFactory) {
            return new HibernateL2MetricsBinder(entityManagerFactory, new HzToolkitProperties());
        }

        @Bean
        HzToolkitMetricsController customHzToolkitMetricsController(
                CacheManager cacheManager,
                HazelcastInstance hazelcastInstance) {
            return new HzToolkitMetricsController(cacheManager, hazelcastInstance);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type) {
        return (T) Proxy.newProxyInstance(
                type.getClassLoader(),
                new Class<?>[]{type},
                (proxy, method, args) -> {
                    if (method.getName().equals("toString")) {
                        return "test-" + type.getSimpleName();
                    }
                    if (method.getName().equals("getName")) {
                        return "test-hazelcast-instance";
                    }
                    if (method.getName().equals("getCacheNames")) {
                        return Collections.emptyList();
                    }
                    if (method.getReturnType().equals(boolean.class)) {
                        return false;
                    }
                    if (method.getReturnType().equals(int.class)) {
                        return 0;
                    }
                    if (method.getReturnType().equals(long.class)) {
                        return 0L;
                    }
                    return null;
                }
        );
    }

    private static HazelcastInstance namedHazelcastInstance(String name) {
        return (HazelcastInstance) Proxy.newProxyInstance(
                HazelcastInstance.class.getClassLoader(),
                new Class<?>[]{HazelcastInstance.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("toString") || method.getName().equals("getName")) {
                        return name;
                    }
                    if (method.getReturnType().equals(boolean.class)) {
                        return false;
                    }
                    if (method.getReturnType().equals(int.class)) {
                        return 0;
                    }
                    if (method.getReturnType().equals(long.class)) {
                        return 0L;
                    }
                    return null;
                }
        );
    }

    private static class TestHazelcastClientFactory extends HazelcastClientFactory {

        TestHazelcastClientFactory() {
            super(new EmptyClassScanner());
        }

        @Override
        public HazelcastInstance createClient(String baseName,
                                              String explicitInstanceName,
                                              String applicationName,
                                              String clusterName,
                                              List<String> clusterMembers,
                                              boolean smartRouting,
                                              String compactBasePackage) {
            return namedHazelcastInstance("client-hazelcast-instance");
        }
    }

    private static class TestHazelcastMemberFactory extends HazelcastMemberFactory {

        private boolean liteMember;

        TestHazelcastMemberFactory() {
            super(new EmptyClassScanner());
        }

        @Override
        public HazelcastInstance createMember(String instanceName,
                                              String clusterName,
                                              boolean liteMember,
                                              int port,
                                              boolean portAutoIncrement,
                                              String publicAddress,
                                              boolean autoDetectionEnabled,
                                              boolean multicastEnabled,
                                              List<String> tcpIpMembers,
                                              String compactBasePackage) {
            this.liteMember = liteMember;
            return namedHazelcastInstance("member-hazelcast-instance");
        }
    }

    private static class EmptyClassScanner implements ClassScanner {

        @Override
        public Set<Class<?>> findAnnotated(String basePackage, Class<? extends Annotation> annotation) {
            return Collections.emptySet();
        }

        @Override
        public <T> Set<Class<? extends T>> findSubTypes(String basePackage, Class<T> superType) {
            return Collections.emptySet();
        }
    }
}
