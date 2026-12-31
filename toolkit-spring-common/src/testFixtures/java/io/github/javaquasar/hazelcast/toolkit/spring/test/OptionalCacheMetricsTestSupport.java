package io.github.javaquasar.hazelcast.toolkit.spring.test;

import com.hazelcast.cache.HazelcastCacheManager;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.config.NearCacheConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.SpringCache.Mode;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HzToolkitMetricsController;
import io.github.javaquasar.hazelcast.toolkit.metrics.test.MeterContract;
import io.github.javaquasar.hazelcast.toolkit.spring.cache.HazelcastJCacheManagerFactory;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;

import javax.cache.CacheManager;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class OptionalCacheMetricsTestSupport {
    private static final String MODE = "hazelcast.toolkit.spring-cache.mode=";
    private static final String ENABLED = "hazelcast.toolkit.metrics.enabled=true";
    private static final String DIAGNOSTICS = "hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true";
    private static final String EXCLUDE = "spring.autoconfigure.exclude=";
    private static final String ADAPTER = "org.springframework.cache.jcache";
    private static final String API = "javax.cache";
    private static final String BINDER = "hazelcastNearCacheMetricsBinder";
    private static final String IMAP_BINDER =
            "io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastIMapNearCacheMetricsBinder";

    private final ApplicationContextRunner starter;
    private final ApplicationContextRunner annotationExcluded;
    private final Class<?> toolkitConfiguration;
    private final Class<?> jcacheConfiguration;
    private final BiConsumer<AssertableApplicationContext, Map<String, Object>> customize;
    private HazelcastInstance member;
    private HazelcastInstance client;

    protected OptionalCacheMetricsTestSupport(Class<?> application, Class<?> excludedApplication,
            Class<?> toolkitConfiguration, Class<?> jcacheConfiguration,
            BiConsumer<AssertableApplicationContext, Map<String, Object>> customize) {
        this.toolkitConfiguration = toolkitConfiguration;
        this.jcacheConfiguration = jcacheConfiguration;
        this.customize = customize;
        var runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
                .withInitializer(context -> context.getBeanFactory().registerSingleton("applicationClient", client));
        starter = runner.withUserConfiguration(application);
        annotationExcluded = runner.withUserConfiguration(excludedApplication);
    }

    @BeforeAll
    protected void startCluster() {
        var config = new Config().setClusterName("optional-cache-" + UUID.randomUUID());
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        network.getJoin().getAutoDetectionConfig().setEnabled(false);
        network.getJoin().getMulticastConfig().setEnabled(false);
        network.getJoin().getTcpIpConfig().setEnabled(false);
        member = Hazelcast.newHazelcastInstance(config);
        var clientConfig = new ClientConfig().setClusterName(config.getClusterName());
        clientConfig.getNetworkConfig().addAddress("127.0.0.1:" + member.getCluster().getLocalMember().getAddress().getPort());
        clientConfig.addNearCacheConfig(new NearCacheConfig("orders"));
        member.getMap("orders").put("key", "value");
        client = HazelcastClient.newHazelcastClient(clientConfig);
    }

    @AfterAll
    protected void stopCluster() {
        try {
            if (client != null) client.shutdown();
        } finally {
            if (member != null) member.shutdown();
        }
    }

    @Test
    protected void missingAdapterKeepsDefaultJCacheManagerWithoutNativeFallback() throws IOException {
        filtered(starter, this::assertOnlyJCache, ADAPTER);
    }

    @Test
    protected void explicitJCacheWithoutAdapterStillSuppliesExtendedHibernate() throws IOException {
        filtered(starter.withPropertyValues(MODE + "jcache", "hazelcast.toolkit.hibernate.l2.enabled=true",
                "hazelcast.toolkit.hibernate.l2.extended-config=true"), context -> {
            assertOnlyJCache(context);
            var properties = new HashMap<String, Object>();
            customize.accept(context, properties);
            assertThat(properties.get("hibernate.javax.cache.cache_manager")).isSameAs(context.getBean(CacheManager.class));
        }, ADAPTER);
    }

    private void assertOnlyJCache(AssertableApplicationContext context) {
        assertBoundManager(context);
        assertThat(context.getBean(HzToolkitProperties.class).getSpringCache().getMode()).isEqualTo(Mode.JCACHE);
        assertThat(context).doesNotHaveBean("springCacheManager").doesNotHaveBean("hazelcastSpringCacheManager");
    }

    private CacheManager assertBoundManager(AssertableApplicationContext context) {
        assertThat(context).hasNotFailed().hasSingleBean(CacheManager.class).hasBean("jCacheManager");
        assertThat(context.getBean(HazelcastInstance.class)).isSameAs(client);
        var manager = context.getBean("jCacheManager", HazelcastCacheManager.class);
        assertThat(manager.getHazelcastInstance()).isSameAs(client);
        return manager;
    }

    @Test
    protected void adapterWrapsExactManagerInDefaultAndExplicitJCacheModes() {
        for (var runner : List.of(starter, starter.withPropertyValues(MODE + "jcache"))) {
            runner.run(context -> assertWrapper(context, assertBoundManager(context)));
        }
    }

    private static void assertWrapper(AssertableApplicationContext context, CacheManager manager) {
        var wrapper = context.getBean("springCacheManager", org.springframework.cache.CacheManager.class);
        assertThat(wrapper.getClass().getName()).isEqualTo(ADAPTER + ".JCacheCacheManager");
        assertThat(wrapper).extracting("cacheManager").isSameAs(manager);
    }

    @Test
    protected void applicationManagersOverrideIndependently() {
        var spring = new ConcurrentMapCacheManager();
        starter.withBean("applicationSpring", org.springframework.cache.CacheManager.class, () -> spring)
                .run(context -> {
                    assertBoundManager(context);
                    assertThat(context).doesNotHaveBean("springCacheManager");
                    assertThat(context.getBean(org.springframework.cache.CacheManager.class)).isSameAs(spring);
                });
        try (var manager = HazelcastJCacheManagerFactory.create(client, HzToolkitProperties.Instance.Mode.CLIENT)) {
            starter.withBean("applicationJCache", CacheManager.class, () -> manager).run(context -> {
                assertThat(context).hasNotFailed().doesNotHaveBean("jCacheManager");
                assertWrapper(context, manager);
            });
        }
    }

    @Test
    protected void nativeAndNoneKeepJCacheWithoutAdapter() throws IOException {
        filtered(starter.withPropertyValues(MODE + "native"), context -> {
            assertBoundManager(context);
            assertThat(context).hasBean("hazelcastSpringCacheManager").doesNotHaveBean("springCacheManager");
        }, ADAPTER);
        filtered(starter.withPropertyValues(MODE + "none"), context -> {
            assertBoundManager(context);
            assertThat(context).doesNotHaveBean("hazelcastSpringCacheManager").doesNotHaveBean("springCacheManager");
        }, ADAPTER);
    }

    @Test
    protected void defaultClientExposesLiveIMapMetricsWithoutJCache() throws IOException {
        assertLiveMetrics(starter, false, false);
    }

    @Test
    protected void nativeModeExposesLiveMetricsWithAndWithoutJCache() throws IOException {
        var nativeClient = starter.withPropertyValues(MODE + "native", "hazelcast.toolkit.instance.mode=client");
        assertLiveMetrics(nativeClient, true, true);
        assertLiveMetrics(nativeClient, true, false);
    }

    private void assertLiveMetrics(ApplicationContextRunner runner, boolean nativeMode, boolean api) throws IOException {
        IMap<String, String> orders = client.getMap("orders");
        assertThat(orders.get("key")).isEqualTo("value");
        client.getMap("orders-excluded");
        client.getMap("unselected");
        client.getQueue("orders-queue");
        var enabled = runner.withPropertyValues(ENABLED, "hazelcast.toolkit.metrics.near-cache-include=orders*",
                "hazelcast.toolkit.metrics.near-cache-exclude=orders-excluded");
        var registry = new SimpleMeterRegistry();
        try {
            filtered(enabled, context -> {
                assertThat(context).hasNotFailed().doesNotHaveBean(MeterRegistry.class)
                        .hasSingleBean(MeterBinder.class).hasBean(BINDER);
                assertThat(context.getBean(HazelcastInstance.class)).isSameAs(client);
                assertThat(context.containsBean("hazelcastSpringCacheManager")).isEqualTo(nativeMode);
                var binder = context.getBean(BINDER, MeterBinder.class);
                if (api) {
                    assertBoundManager(context);
                    assertThat(binder).isInstanceOf(HazelcastNearCacheMetricsBinder.class);
                } else {
                    assertThat(context).doesNotHaveBean(CacheManager.class).doesNotHaveBean("springCacheManager");
                    assertThat(binder.getClass().getName()).isEqualTo(IMAP_BINDER);
                }
                binder.bindTo(registry);
                MeterContract.assertInventory(registry, "orders", null, null);
                var hits = registry.get("hazelcast.toolkit.near.cache.hits")
                        .tags("cache", "orders", "kind", "imap").functionCounter();
                long before = orders.getLocalMapStats().getNearCacheStats().getHits();
                assertThat(hits.count()).isEqualTo((double) before);
                for (int i = 0; i < 5; i++) {
                    assertThat(orders.get("key")).isEqualTo("value");
                }
                long after = orders.getLocalMapStats().getNearCacheStats().getHits();
                assertThat(after).isGreaterThan(before);
                assertThat(hits.count()).isEqualTo((double) after);
            }, api ? new String[]{ADAPTER} : new String[]{ADAPTER, API});
            assertThat(registry.getMeters()).isEmpty();
            assertThat(client.getMap("orders").get("key")).isEqualTo("value");
        } finally {
            registry.close();
        }
    }

    @Test
    protected void noApiRequiresCoreClientAndExplicitOptIn() throws IOException {
        filtered(starter, this::assertNoBinder, API);
        filtered(starter.withPropertyValues("hazelcast.toolkit.metrics.enabled=false"), this::assertNoBinder, API);
        filtered(starter.withPropertyValues(ENABLED, "hazelcast.toolkit.instance.mode=member"),
                this::assertNoBinder, API);
        filtered(starter.withPropertyValues(ENABLED), this::assertNoBinder, API, "io.micrometer.core");
    }

    private void assertNoBinder(AssertableApplicationContext context) {
        assertThat(context).hasNotFailed().hasSingleBean(HzToolkitProperties.class)
                .doesNotHaveBean(BINDER).doesNotHaveBean(MeterBinder.class);
    }

    @Test
    protected void noApiHonorsPropertyAndAnnotationExclusions() throws IOException {
        for (var runner : List.of(starter.withPropertyValues(EXCLUDE + toolkitConfiguration.getName()),
                annotationExcluded)) {
            filtered(runner.withPropertyValues(ENABLED), context -> {
                assertThat(context).hasNotFailed().doesNotHaveBean(HzToolkitProperties.class)
                        .doesNotHaveBean(BINDER).doesNotHaveBean(MeterBinder.class);
                assertThat(context.getBean(HazelcastInstance.class)).isSameAs(client);
            }, API);
        }
    }

    @Test
    protected void diagnosticsBackOffWithoutJCacheManager() {
        var excluded = starter.withPropertyValues(EXCLUDE + jcacheConfiguration.getName(), DIAGNOSTICS);
        for (var runner : List.of(excluded, excluded.withBean("springOnly",
                org.springframework.cache.CacheManager.class, ConcurrentMapCacheManager::new))) {
            runner.run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(HazelcastInstance.class)
                        .doesNotHaveBean(CacheManager.class).doesNotHaveBean(HzToolkitMetricsController.class);
                assertThat(context.getBean(HazelcastInstance.class)).isSameAs(client);
            });
        }
    }

    @Test
    protected void diagnosticsAcceptApplicationManager() {
        try (var manager = HazelcastJCacheManagerFactory.create(client, HzToolkitProperties.Instance.Mode.CLIENT)) {
            starter.withPropertyValues(DIAGNOSTICS, EXCLUDE + jcacheConfiguration.getName())
                    .withBean("applicationJCache", CacheManager.class, () -> manager)
                    .run(context -> {
                        assertThat(context).hasNotFailed().doesNotHaveBean("jCacheManager")
                                .hasSingleBean(HzToolkitMetricsController.class).hasBean("hzToolkitMetricsController");
                        assertThat(context.getBean(CacheManager.class)).isSameAs(manager);
                    });
        }
    }

    protected final void assertDiagnosticsHonorToolkitExclusions() {
        for (var runner : List.of(starter.withPropertyValues(EXCLUDE + toolkitConfiguration.getName()),
                annotationExcluded)) {
            try (var manager = HazelcastJCacheManagerFactory.create(client, HzToolkitProperties.Instance.Mode.CLIENT)) {
                runner.withPropertyValues(DIAGNOSTICS)
                        .withBean("applicationJCache", CacheManager.class, () -> manager)
                        .run(context -> assertThat(context).hasNotFailed().hasSingleBean(CacheManager.class)
                                .hasSingleBean(HazelcastInstance.class).doesNotHaveBean(HzToolkitProperties.class)
                                .doesNotHaveBean(HzToolkitMetricsController.class));
            }
        }
    }

    @Test
    protected void diagnosticsSeeStarterCreatedManager() {
        starter.withPropertyValues(DIAGNOSTICS).run(context -> {
            assertBoundManager(context);
            assertThat(context).hasSingleBean(HzToolkitMetricsController.class)
                    .hasBean("hzToolkitMetricsController").doesNotHaveBean(BINDER);
        });
    }

    @Test
    protected void excludingJCacheWithApiDoesNotSwitchToIMapOnly() {
        var excluded = starter.withPropertyValues(EXCLUDE + jcacheConfiguration.getName(), ENABLED);
        excluded.run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(NoSuchBeanDefinitionException.class)
                    .hasStackTraceContaining("javax.cache.CacheManager");
        });
        try (var manager = HazelcastJCacheManagerFactory.create(client, HzToolkitProperties.Instance.Mode.CLIENT)) {
            excluded.withBean("applicationJCache", CacheManager.class, () -> manager).run(context ->
                    assertThat(context).hasNotFailed().doesNotHaveBean("jCacheManager")
                            .hasSingleBean(MeterBinder.class).hasSingleBean(HazelcastNearCacheMetricsBinder.class));
        }
    }

    @Test
    protected void noApiBacksOffByNameButAllowsUnrelatedBinders() throws IOException {
        MeterBinder application = registry -> {};
        var enabled = starter.withPropertyValues(ENABLED);
        filtered(enabled.withBean(BINDER, MeterBinder.class, () -> application), context -> {
            assertThat(context).hasNotFailed().hasSingleBean(MeterBinder.class);
            assertThat(context.getBean(BINDER)).isSameAs(application);
        }, API);
        filtered(enabled.withBean("other", MeterBinder.class, () -> application), context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBeansOfType(MeterBinder.class)).containsOnlyKeys("other", BINDER);
            assertThat(context.getBean(BINDER).getClass().getName()).isEqualTo(IMAP_BINDER);
        }, API);
    }

    @Test
    protected void backsOffByConcreteTypeUnderAnotherNameWithOrWithoutApi() throws ReflectiveOperationException, IOException {
        // Keep this test compilable on the baseline, before the new public entry point exists.
        var binder = Class.forName(IMAP_BINDER).asSubclass(MeterBinder.class)
                .getConstructor(HazelcastInstance.class, List.class, List.class)
                .newInstance(client, List.of(), List.of());
        var application = starter.withPropertyValues(ENABLED)
                .withInitializer(context -> context.getBeanFactory().registerSingleton("applicationBinder", binder));
        Consumer<AssertableApplicationContext> assertOverride = context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(BINDER).hasSingleBean(MeterBinder.class);
            assertThat(context.getBean(MeterBinder.class)).isSameAs(binder);
        };
        filtered(application, assertOverride, API);
        application.run(assertOverride::accept);
    }

    private static void filtered(ApplicationContextRunner runner, Consumer<AssertableApplicationContext> assertions,
                                 String... packages) throws IOException {
        try (var loader = new FilteredClassLoader(packages)) {
            runner.withClassLoader(loader).run(assertions::accept);
        }
    }
}
