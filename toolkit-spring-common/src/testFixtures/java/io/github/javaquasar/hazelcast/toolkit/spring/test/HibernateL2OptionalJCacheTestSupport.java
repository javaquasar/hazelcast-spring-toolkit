package io.github.javaquasar.hazelcast.toolkit.spring.test;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HibernateL2MetricsBinder;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.util.ClassUtils;

import javax.cache.CacheManager;
import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public abstract class HibernateL2OptionalJCacheTestSupport<T> {

    private static final String CUSTOMIZER = "hazelcastHibernateL2PropertiesCustomizer";
    private static final String BINDER = "hibernateL2MetricsBinder";
    private static final String L2_ENABLED = "hazelcast.toolkit.hibernate.l2.enabled=true";
    private static final String EXTENDED = "hazelcast.toolkit.hibernate.l2.extended-config=true";
    private static final String METRICS_ENABLED = "hazelcast.toolkit.metrics.enabled=true";
    private static final String METRICS_DISABLED = "hazelcast.toolkit.metrics.enabled=false";
    private static final String L2_SWITCH = "hibernate.cache.use_second_level_cache";
    private static final String REGION_FACTORY = "hibernate.cache.region.factory_class";

    private final HazelcastInstance instance = proxy(HazelcastInstance.class);
    private final Class<?> publicConfiguration;
    private final Class<T> customizerType;
    private final Class<?> entityManagerFactoryType;
    private final BiConsumer<T, Map<String, Object>> customize;
    private final T applicationCustomizer;
    private final ApplicationContextRunner runner;

    protected HibernateL2OptionalJCacheTestSupport(Class<?> publicConfiguration, Class<T> customizerType,
                                                    Class<?> entityManagerFactoryType,
                                                    BiConsumer<T, Map<String, Object>> customize, T applicationCustomizer,
                                                    Class<?>... configurations) {
        this.publicConfiguration = publicConfiguration;
        this.customizerType = customizerType;
        this.entityManagerFactoryType = entityManagerFactoryType;
        this.customize = customize;
        this.applicationCustomizer = applicationCustomizer;
        var imports = new ArrayList<>(List.of(configurations));
        imports.add(ConfigurationPropertiesAutoConfiguration.class);
        imports.add(publicConfiguration);
        runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(imports.toArray(Class<?>[]::new)))
                .withBean(HazelcastInstance.class, () -> instance);
    }

    @Test
    protected void filteredJCacheKeepsMinimalCustomizerAndMetricsBinder() throws IOException {
        runFiltered(withEntityManagerFactory(runner).withPropertyValues(L2_ENABLED, METRICS_ENABLED), context -> {
            assertThat(context).hasNotFailed().hasSingleBean(customizerType)
                    .hasSingleBean(HibernateL2MetricsBinder.class).hasBean(BINDER)
                    .doesNotHaveBean(publicConfiguration)
                    .doesNotHaveBean(MeterRegistry.class).doesNotHaveBean("jCacheManager");
            assertThat(context.getBean(HazelcastInstance.class)).isSameAs(instance);

            T customizer = context.getBean(CUSTOMIZER, customizerType);
            var properties = new HashMap<String, Object>();
            customize.accept(customizer, properties);
            assertThat(properties).containsExactlyEntriesOf(Map.of(L2_SWITCH, true));

            Map<String, Object> applicationValues = Map.of(
                    L2_SWITCH, false, REGION_FACTORY, "application.RegionFactory", "application.setting", 42);
            properties.putAll(applicationValues);
            customize.accept(customizer, properties);
            assertThat(properties).containsExactlyInAnyOrderEntriesOf(applicationValues);
        });
    }

    @Test
    protected void applicationCustomizerKeepsToolkitBinderWithoutJCache() throws IOException {
        var application = withEntityManagerFactory(runner)
                .withBean(CUSTOMIZER, customizerType, () -> applicationCustomizer)
                .withPropertyValues(L2_ENABLED, METRICS_ENABLED);
        runFiltered(application, context -> {
            assertThat(context).hasNotFailed().hasSingleBean(customizerType)
                    .hasSingleBean(HibernateL2MetricsBinder.class).hasBean(BINDER);
            assertThat(context.getBean(CUSTOMIZER, customizerType)).isSameAs(applicationCustomizer);
            var properties = new HashMap<String, Object>();
            customize.accept(context.getBean(customizerType), properties);
            assertThat(properties).containsExactlyEntriesOf(Map.of("application.l2", true));
        });
    }

    @Test
    protected void applicationBinderKeepsToolkitCustomizerWithoutJCache() throws IOException {
        var binder = new HibernateL2MetricsBinder(proxy(entityManagerFactoryType), new HzToolkitProperties());
        var application = withEntityManagerFactory(runner)
                .withBean("applicationL2MetricsBinder", HibernateL2MetricsBinder.class, () -> binder)
                .withPropertyValues(L2_ENABLED, METRICS_ENABLED);
        runFiltered(application, context -> {
            assertThat(context).hasNotFailed().hasSingleBean(customizerType)
                    .hasSingleBean(HibernateL2MetricsBinder.class).doesNotHaveBean(BINDER);
            assertThat(context.getBean(HibernateL2MetricsBinder.class)).isSameAs(binder);
            var properties = new HashMap<String, Object>();
            customize.accept(context.getBean(CUSTOMIZER, customizerType), properties);
            assertThat(properties).containsExactlyEntriesOf(Map.of(L2_SWITCH, true));
        });
    }

    @Test
    protected void filteredJCacheDoesNotActivateL2WithoutOptIn() throws IOException {
        runFiltered(withEntityManagerFactory(runner).withPropertyValues(METRICS_ENABLED), context ->
                assertThat(context).hasNotFailed().doesNotHaveBean(CUSTOMIZER).doesNotHaveBean(BINDER));
    }

    @Test
    protected void filteredJCacheKeepsCustomizerWithMetricsDisabled() throws IOException {
        runFiltered(withEntityManagerFactory(runner).withPropertyValues(L2_ENABLED, METRICS_DISABLED), context ->
                assertThat(context).hasNotFailed().hasSingleBean(customizerType).doesNotHaveBean(BINDER));
    }

    @Test
    protected void filteredJCacheKeepsCustomizerWithoutMicrometer() throws IOException {
        runFiltered(withEntityManagerFactory(runner).withPropertyValues(L2_ENABLED, METRICS_ENABLED), context ->
                assertThat(context).hasNotFailed().hasSingleBean(customizerType).doesNotHaveBean(BINDER),
                "io.micrometer");
    }

    @Test
    protected void filteredJCacheKeepsCustomizerWithoutPersistenceApiForMetrics() throws IOException {
        runFiltered(runner.withPropertyValues(L2_ENABLED, METRICS_ENABLED), context ->
                assertThat(context).hasNotFailed().hasSingleBean(customizerType).doesNotHaveBean(BINDER),
                entityManagerFactoryType.getPackageName());
    }

    @Test
    protected void filteredJCacheKeepsCustomizerWithoutEntityManagerFactoryBean() throws IOException {
        runFiltered(runner.withPropertyValues(L2_ENABLED, METRICS_ENABLED), context ->
                assertThat(context).hasNotFailed().hasSingleBean(customizerType).doesNotHaveBean(BINDER));
    }

    @Test
    protected void jcachePresentBacksOffL2WithoutPersistenceApi() throws IOException {
        var application = jcacheL2Context();
        application.run(this::assertHealthyJCacheL2);

        runWithClassLoader(application, new FilteredClassLoader(entityManagerFactoryType.getPackageName()), context -> {
            assertThat(context).hasNotFailed().hasSingleBean(CacheManager.class)
                    .hasSingleBean(entityManagerFactoryType)
                    .doesNotHaveBean(publicConfiguration).doesNotHaveBean(customizerType)
                    .doesNotHaveBean(HibernateL2MetricsBinder.class).doesNotHaveBean(CUSTOMIZER).doesNotHaveBean(BINDER);
            assertThat(ClassUtils.isPresent(CacheManager.class.getName(), context.getClassLoader())).isTrue();
            assertThat(ClassUtils.isPresent(entityManagerFactoryType.getName(), context.getClassLoader())).isFalse();
        });
    }

    @Test
    protected void jcachePresentKeepsCustomizerWithoutMeterRegistryClass() throws IOException {
        var application = jcacheL2Context();
        application.run(this::assertHealthyJCacheL2);

        runWithClassLoader(application, new FilteredClassLoader(MeterRegistry.class), context -> {
            assertThat(context).hasNotFailed().hasSingleBean(entityManagerFactoryType)
                    .doesNotHaveBean(publicConfiguration).doesNotHaveBean(HibernateL2MetricsBinder.class)
                    .doesNotHaveBean(BINDER);
            assertThat(ClassUtils.isPresent(MeterRegistry.class.getName(), context.getClassLoader())).isFalse();
            assertJCacheCustomizer(context);
        });
    }

    @Test
    protected void filteredJCacheHonorsRecordedOriginalExclusionForCustomizerAndBinder() throws IOException {
        var excluded = withEntityManagerFactory(runner).withPropertyValues(L2_ENABLED, METRICS_ENABLED)
                // Supply the report entry Boot records for either exclusion form.
                .withInitializer(context -> ConditionEvaluationReport.get(context.getBeanFactory())
                        .recordExclusions(List.of(publicConfiguration.getName())));
        runFiltered(excluded, context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(customizerType)
                    .doesNotHaveBean(HibernateL2MetricsBinder.class).doesNotHaveBean(BINDER)
                    .hasSingleBean(HzToolkitProperties.class);
            assertThat(context.getBean(HazelcastInstance.class)).isSameAs(instance);
        });
    }

    @Test
    protected void filteredJCacheReportsMissingManagerOnExtendedCustomization() throws IOException {
        runFiltered(runner.withPropertyValues(L2_ENABLED, EXTENDED), context -> {
            assertThat(context).hasNotFailed().hasSingleBean(customizerType);
            T customizer = context.getBean(CUSTOMIZER, customizerType);
            assertThatThrownBy(() -> customize.accept(customizer, new HashMap<>()))
                    .isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("extended-config=true")
                    .hasMessageContaining("region-factory=JCACHE")
                    .hasMessageContaining("requires a javax.cache.CacheManager bean");
        });
    }

    @Test
    protected void filteredJCacheStillValidatesBothNativeProviders() throws IOException {
        for (var selection : Map.of(
                "HAZELCAST_LOCAL", "com.hazelcast.hibernate.HazelcastLocalCacheRegionFactory",
                "HAZELCAST", "com.hazelcast.hibernate.HazelcastCacheRegionFactory").entrySet()) {
            runFiltered(runner.withPropertyValues(L2_ENABLED, EXTENDED,
                    "hazelcast.toolkit.hibernate.l2.region-factory=" + selection.getKey()), context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class);
                Throwable root = context.getStartupFailure();
                while (root.getCause() != null) {
                    root = root.getCause();
                }
                assertThat(root).hasMessageContaining("region-factory=" + selection.getKey())
                        .hasMessageContaining(selection.getValue())
                        .hasMessageContaining("com.hazelcast:hazelcast-hibernate");
            }, "com.hazelcast.hibernate");
        }
    }

    @Test
    protected void publicCustomizerFactoryRetainsTypedSignatureAndManagerIdentity() throws ReflectiveOperationException {
        var method = publicConfiguration.getMethod(CUSTOMIZER,
                HazelcastInstance.class, ObjectProvider.class, HzToolkitProperties.class);
        assertThat(method.getDeclaringClass()).isEqualTo(publicConfiguration);
        assertThat(method.getReturnType()).isEqualTo(customizerType);
        assertThat(method.getAnnotation(Bean.class)).isNotNull();
        assertThat(method.getAnnotation(ConditionalOnMissingBean.class).name()).containsExactly(CUSTOMIZER);
        var providerType = (ParameterizedType) method.getGenericParameterTypes()[1];
        assertThat(providerType.getRawType()).isEqualTo(ObjectProvider.class);
        assertThat(providerType.getActualTypeArguments()).containsExactly(CacheManager.class);

        var beans = new DefaultListableBeanFactory();
        var manager = proxy(CacheManager.class);
        beans.registerSingleton("testCacheManager", manager);
        var toolkit = new HzToolkitProperties();
        toolkit.getHibernate().getL2().setExtendedConfig(true);
        T customizer = customizerType.cast(method.invoke(publicConfiguration.getConstructor().newInstance(),
                instance, beans.getBeanProvider(CacheManager.class), toolkit));
        var properties = new HashMap<String, Object>();
        customize.accept(customizer, properties);
        assertThat(properties.get("hibernate.javax.cache.cache_manager")).isSameAs(manager);
    }

    @Test
    protected void publicMetricsFactoryRetainsMethodConditions() throws NoSuchMethodException {
        var method = publicConfiguration.getMethod(BINDER, entityManagerFactoryType, HzToolkitProperties.class);
        assertThat(method.getAnnotation(Bean.class)).isNotNull();
        assertThat(method.getAnnotation(ConditionalOnMissingBean.class)).isNotNull();
        assertThat(method.getAnnotation(ConditionalOnClass.class).value()).containsExactlyInAnyOrder(
                HibernateL2MetricsBinder.class, MeterRegistry.class, entityManagerFactoryType);
        var metrics = method.getAnnotation(ConditionalOnProperty.class);
        assertThat(metrics.prefix()).isEqualTo("hazelcast.toolkit.metrics");
        assertThat(metrics.name()).containsExactly("enabled");
        assertThat(metrics.havingValue()).isEqualTo("true");
        assertThat(metrics.matchIfMissing()).isFalse();
    }

    private ApplicationContextRunner jcacheL2Context() {
        return withStub(withEntityManagerFactory(runner), CacheManager.class)
                .withPropertyValues(L2_ENABLED, EXTENDED, METRICS_ENABLED, "hazelcast.toolkit.spring-cache.mode=none");
    }

    private void assertHealthyJCacheL2(AssertableApplicationContext context) {
        assertThat(context).hasNotFailed().hasSingleBean(publicConfiguration).hasSingleBean(entityManagerFactoryType)
                .hasSingleBean(HibernateL2MetricsBinder.class).hasBean(BINDER);
        assertJCacheCustomizer(context);
    }

    private void assertJCacheCustomizer(AssertableApplicationContext context) {
        assertThat(context).hasSingleBean(CacheManager.class).hasSingleBean(customizerType).hasBean(CUSTOMIZER);
        var properties = new HashMap<String, Object>();
        customize.accept(context.getBean(CUSTOMIZER, customizerType), properties);
        assertThat(properties).containsEntry(L2_SWITCH, true);
        assertThat(properties.get("hibernate.javax.cache.cache_manager")).isSameAs(context.getBean(CacheManager.class));
    }

    private ApplicationContextRunner withEntityManagerFactory(ApplicationContextRunner contextRunner) {
        return withStub(contextRunner, entityManagerFactoryType);
    }

    private static <B> ApplicationContextRunner withStub(ApplicationContextRunner contextRunner, Class<B> type) {
        return contextRunner.withBean(type, () -> proxy(type));
    }

    private static void runFiltered(ApplicationContextRunner contextRunner,
                                    Consumer<AssertableApplicationContext> assertions,
                                    String... additionalPackages) throws IOException {
        var packages = new ArrayList<>(List.of(additionalPackages));
        packages.add("javax.cache");
        runWithClassLoader(contextRunner, new FilteredClassLoader(packages.toArray(String[]::new)), assertions);
    }

    private static void runWithClassLoader(ApplicationContextRunner contextRunner, FilteredClassLoader loader,
                                           Consumer<AssertableApplicationContext> assertions) throws IOException {
        var thread = Thread.currentThread();
        var originalLoader = thread.getContextClassLoader();
        // Filter Spring's condition and provider lookups; the Maven probe owns actual JVM linkage coverage.
        try (loader) {
            thread.setContextClassLoader(loader);
            contextRunner.withClassLoader(loader).run(assertions::accept);
        } finally {
            thread.setContextClassLoader(originalLoader);
        }
    }

    private static <B> B proxy(Class<B> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) ->
                switch (method.getName()) {
                    case "getName" -> "application-hazelcast";
                    case "isOpen" -> true;
                    case "close", "shutdown" -> null;
                    default -> objectMethod(proxy, method.getName(), args);
                }));
    }

    private static Object objectMethod(Object proxy, String method, Object[] args) {
        return switch (method) {
            case "toString" -> proxy.getClass().getName();
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> throw new AssertionError("Unexpected call: " + method);
        };
    }
}
