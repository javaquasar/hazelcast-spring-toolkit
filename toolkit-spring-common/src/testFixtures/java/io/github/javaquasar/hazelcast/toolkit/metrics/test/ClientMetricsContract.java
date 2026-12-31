package io.github.javaquasar.hazelcast.toolkit.metrics.test;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HzToolkitMetricsController;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.cache.CacheManager;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Same optional client metrics contract, with each starter's own configuration classes. */
public abstract class ClientMetricsContract {
    private final HazelcastInstance suppliedClient;
    private final CacheManager clientCacheManager;
    private final ApplicationContextRunner configuration;
    private final ApplicationContextRunner clientMetricsContext;
    private final Class<?> toolkitConfiguration;

    protected ClientMetricsContract(HazelcastInstance client, CacheManager caches, Class<?> toolkitConfiguration,
                                    Class<?>... configurations) {
        this.suppliedClient = client;
        this.clientCacheManager = caches;
        this.toolkitConfiguration = toolkitConfiguration;
        this.configuration = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(toolkitConfiguration))
                .withConfiguration(AutoConfigurations.of(configurations));
        this.clientMetricsContext = configuration
                .withBean(HazelcastInstance.class, () -> client)
                .withBean(CacheManager.class, () -> caches);
    }

    @Test
    protected void clientModeStartsWithoutMicrometerCore() {
        var noCoreContext = withoutMicrometerCore();
        for (var modeContext : List.of(noCoreContext,
                noCoreContext.withPropertyValues("hazelcast.toolkit.instance.mode=client"))) {
            assertClientStartsWithoutMicrometerCore(modeContext, false);
            assertClientStartsWithoutMicrometerCore(
                    modeContext.withPropertyValues("hazelcast.toolkit.metrics.enabled=false"), false);
            assertClientStartsWithoutMicrometerCore(
                    modeContext.withPropertyValues("hazelcast.toolkit.metrics.enabled=true"), true);
        }
    }

    private void assertClientStartsWithoutMicrometerCore(ApplicationContextRunner runner, boolean metricsEnabled) {
        runner.withPropertyValues("hazelcast.toolkit.cluster-name=optional-micrometer-test")
                .run(context -> {
                    assertThat(context).hasNotFailed()
                            .hasSingleBean(HazelcastClientFactory.class)
                            .hasSingleBean(CacheManager.class)
                            .hasSingleBean(HazelcastInstance.class)
                            .doesNotHaveBean("hazelcastNearCacheMetricsBinder")
                            .doesNotHaveBean(HzToolkitMetricsController.class);
                    assertThat(context.getBean(HazelcastInstance.class)).isSameAs(suppliedClient);
                    var properties = context.getBean(HzToolkitProperties.class);
                    assertThat(properties.getClusterName()).isEqualTo("optional-micrometer-test");
                    assertThat(properties.getInstance().getMode()).isEqualTo(HzToolkitProperties.Instance.Mode.CLIENT);
                    assertThat(properties.getMetrics().isEnabled()).isEqualTo(metricsEnabled);

                    for (String type : List.of("io.micrometer.core.instrument.MeterRegistry",
                            "io.micrometer.core.instrument.binder.MeterBinder")) {
                        assertThatThrownBy(() -> Class.forName(type, false, context.getClassLoader()))
                                .isInstanceOf(ClassNotFoundException.class);
                    }
                    // The parent loader still has core. Check the configuration boundary, not a linkage error.
                    var beanFactory = context.getBeanFactory();
                    assertThat(Arrays.stream(beanFactory.getBeanDefinitionNames())
                            .map(name -> beanFactory.getBeanDefinition(name).getBeanClassName()).toList())
                            .doesNotContain(toolkitConfiguration.getName()
                                    + "$ClientNearCacheMetricsConfiguration");
                });
    }

    @Test
    protected void diagnosticsRequireAnInstanceAndRespectUserController() {
        var enabled = "hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true";
        configuration.withPropertyValues(enabled, "hazelcast.toolkit.instance.mode=none")
                .withBean(CacheManager.class, () -> clientCacheManager)
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(HazelcastInstance.class)
                        .doesNotHaveBean(HzToolkitMetricsController.class));
        var custom = new HzToolkitMetricsController(clientCacheManager, suppliedClient);
        clientMetricsContext.withPropertyValues(enabled)
                .withBean("applicationDiagnostics", HzToolkitMetricsController.class, () -> custom)
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(HzToolkitMetricsController.class)
                            .doesNotHaveBean("hzToolkitMetricsController");
                    assertThat(context.getBean(HzToolkitMetricsController.class)).isSameAs(custom);
                });
    }

    @Test
    protected void diagnosticControllerWorksWithoutMicrometerCore() {
        withoutMicrometerCore()
                .withPropertyValues("hazelcast.toolkit.metrics.enabled=true",
                        "hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true")
                .run(context -> assertThat(context).hasNotFailed()
                        .hasSingleBean(HzToolkitMetricsController.class)
                        .doesNotHaveBean("hazelcastNearCacheMetricsBinder"));
    }

    @Test
    protected void clientNearCacheMetricsBinderRequiresExplicitOptIn() {
        var clientContext = clientMetricsContext.withPropertyValues("hazelcast.toolkit.instance.mode=client");
        clientContext.run(context -> assertThat(context).hasNotFailed()
                .doesNotHaveBean(HazelcastNearCacheMetricsBinder.class));
        clientContext.withPropertyValues("hazelcast.toolkit.metrics.enabled=false")
                .run(context -> assertThat(context).hasNotFailed()
                        .doesNotHaveBean(HazelcastNearCacheMetricsBinder.class));
        clientContext.withPropertyValues("hazelcast.toolkit.metrics.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(HazelcastNearCacheMetricsBinder.class)
                        .hasBean("hazelcastNearCacheMetricsBinder"));
    }

    @Test
    protected void clientNearCacheMetricsBinderBacksOffForUserBinder() {
        var customBinder = new HazelcastNearCacheMetricsBinder(clientCacheManager, suppliedClient);
        clientMetricsContext
                .withBean("customNearCacheMetricsBinder", HazelcastNearCacheMetricsBinder.class, () -> customBinder)
                .withPropertyValues("hazelcast.toolkit.instance.mode=client", "hazelcast.toolkit.metrics.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(HazelcastNearCacheMetricsBinder.class)
                            .doesNotHaveBean("hazelcastNearCacheMetricsBinder");
                    assertThat(context.getBean(HazelcastNearCacheMetricsBinder.class)).isSameAs(customBinder);
                });
    }

    private ApplicationContextRunner withoutMicrometerCore() {
        return clientMetricsContext.withClassLoader(new FilteredClassLoader("io.micrometer.core"));
    }
}
