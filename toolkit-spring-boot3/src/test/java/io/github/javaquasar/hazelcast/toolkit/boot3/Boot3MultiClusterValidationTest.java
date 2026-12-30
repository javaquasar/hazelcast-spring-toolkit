package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.client.Client;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.topic.ITopic;
import com.hazelcast.topic.MessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.HazelcastClientRegistry;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings.Binding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.aop.framework.ProxyFactory;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class Boot3MultiClusterValidationTest {
    private static final String ENABLED = "hazelcast.toolkit.multi-client.enabled=true";

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    static class App {}

    @Configuration(proxyBeanMethods = false)
    @EnableCaching
    static class Caching {}

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class,
            io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration.class})
    static class Excluded {}

    @HzTopicListener(topic = "shared")
    static class Listener implements MessageListener<Object> {
        public void onMessage(com.hazelcast.topic.Message<Object> message) {}
    }

    private final HazelcastInstance orders = client();
    private final HazelcastInstance catalog = client();
    private final ApplicationContextRunner app = new ApplicationContextRunner()
            .withUserConfiguration(App.class)
            .withBean("ordersHz", HazelcastInstance.class, () -> orders)
            .withBean("catalogHz", HazelcastInstance.class, () -> catalog);

    private static HazelcastInstance client() {
        var client = mock(HazelcastInstance.class);
        when(client.getLocalEndpoint()).thenReturn(mock(Client.class));
        when(client.getLocalEndpoint().getUuid()).thenReturn(UUID.randomUUID());
        return client;
    }

    private static MultiClientBindings pair() {
        return new MultiClientBindings("orders", List.of(
                new Binding("orders", "ordersHz", null, List.of()),
                new Binding("catalog", "catalogHz", null, List.of())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Orders", "orders ", "1orders", "x.y", "abcdefghijklmnopqrstuvwxyz0123456", "catalog"})
    void rejectsInvalidOrDuplicateIds(String id) {
        assertThatThrownBy(() -> new MultiClientBindings(id, List.of(
                new Binding(id, "ordersHz", null, List.of()),
                new Binding("catalog", "catalogHz", null, List.of()))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsMissingDefaultIncompletePairAndDuplicateOwners() {
        assertThatThrownBy(() -> new MultiClientBindings("other", pair().bindings()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MultiClientBindings("orders", List.of(pair().bindings().get(0))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MultiClientBindings("orders", List.of(
                new Binding("orders", "ordersHz", null, List.of("events")),
                new Binding("catalog", "catalogHz", null, List.of("events")))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requiresExactlyOneExplicitDefinitionAndOptIn() {
        var defined = app.withBean("bindings", MultiClientBindings.class, Boot3MultiClusterValidationTest::pair);
        defined.run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("multi-client.enabled"));
        app.withPropertyValues(ENABLED).run(ctx -> assertThat(ctx.getStartupFailure())
                .hasStackTraceContaining("exactly one MultiClientBindings"));
        defined.withPropertyValues(ENABLED).withBean("extra", MultiClientBindings.class, Boot3MultiClusterValidationTest::pair)
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("exactly one MultiClientBindings"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"instance.mode=member", "hibernate.l2.enabled=true", "spring-cache.mode=native",
            "cluster-name=should-not-be-used", "metrics.diagnostic-endpoint.enabled=true"})
    void rejectsSingleClientOptions(String option) {
        app.withPropertyValues(ENABLED, "hazelcast.toolkit." + option)
                .withBean(MultiClientBindings.class, Boot3MultiClusterValidationTest::pair)
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining(option.split("=")[0]));
    }

    @Test
    void pairedModeRejectsHealthIndicatorOptIn() {
        assertPairedModeRejectsOptIn("hazelcast.toolkit.health.enabled");
    }

    @Test
    void pairedModeRejectsNearCacheCheckOptIn() {
        assertPairedModeRejectsOptIn("hazelcast.toolkit.actuator.near-cache-check.enabled");
    }

    @Test
    void pairedModeRejectsToolkitEndpointOptIn() {
        assertPairedModeRejectsOptIn("hazelcast.toolkit.actuator.toolkit-endpoint.enabled");
    }

    private void assertPairedModeRejectsOptIn(String property) {
        app.withPropertyValues(ENABLED, property + "=true")
                .withBean(MultiClientBindings.class, Boot3MultiClusterValidationTest::pair)
                .run(ctx -> assertThat(ctx.getStartupFailure())
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage(property + " is not supported with hazelcast.toolkit.multi-client.enabled"));
    }

    @Test
    void cannotBypassTheStarterExclusionWithBindings() {
        app.withPropertyValues(ENABLED, "spring.autoconfigure.exclude=" +
                        "io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration")
                .withBean(MultiClientBindings.class, Boot3MultiClusterValidationTest::pair)
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("exclusion"));
        new ApplicationContextRunner().withUserConfiguration(Excluded.class).withPropertyValues(ENABLED)
                .withBean(MultiClientBindings.class, Boot3MultiClusterValidationTest::pair)
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("exclusion"));
    }

    @Test
    void rejectsMemberAndMissingListener() {
        when(catalog.getLocalEndpoint()).thenReturn(mock(com.hazelcast.cluster.Member.class));
        app.withPropertyValues(ENABLED).withBean(MultiClientBindings.class, Boot3MultiClusterValidationTest::pair)
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("not members"));
        var other = mock(Client.class);
        when(other.getUuid()).thenReturn(UUID.randomUUID());
        when(catalog.getLocalEndpoint()).thenReturn(other);
        app.withPropertyValues(ENABLED).withBean(MultiClientBindings.class, () ->
                        new MultiClientBindings("orders", List.of(pair().bindings().get(0),
                                new Binding("catalog", "catalogHz", null, List.of("missing")))))
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("local singleton"));
        verify(orders, never()).getLifecycleService();
    }

    @Test
    void rejectsTwoProxiesForTheSameEndpoint() {
        new ApplicationContextRunner().withUserConfiguration(App.class).withPropertyValues(ENABLED)
                .withBean("ordersHz", HazelcastInstance.class, () -> (HazelcastInstance) new ProxyFactory(orders).getProxy())
                .withBean("catalogHz", HazelcastInstance.class, () -> (HazelcastInstance) new ProxyFactory(orders).getProxy())
                .withBean(MultiClientBindings.class, Boot3MultiClusterValidationTest::pair)
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("distinct clients"));
        verify(orders, never()).getLifecycleService();
    }

    @Test
    void rejectsImplicitSpringManagerOnAPrimaryPeer() {
        app.withUserConfiguration(Caching.class).withPropertyValues(ENABLED, "spring.cache.type=hazelcast")
                .withInitializer(ctx -> ctx.getBeanFactory().getBeanDefinition("catalogHz").setPrimary(true))
                .withBean(MultiClientBindings.class, Boot3MultiClusterValidationTest::pair)
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("CachingConfigurer"));
        verify(catalog, never()).getLifecycleService();
    }

    @Test
    void rejectsWrongManagerAndNonSingletonBeforeMonitoring() {
        var manager = mock(com.hazelcast.cache.HazelcastCacheManager.class);
        when(manager.getHazelcastInstance()).thenReturn(catalog);
        app.withPropertyValues(ENABLED)
                .withBean("ordersManager", javax.cache.CacheManager.class, () -> manager)
                .withBean("catalogManager", javax.cache.CacheManager.class,
                        () -> mock(com.hazelcast.cache.HazelcastCacheManager.class))
                .withBean(MultiClientBindings.class, () -> new MultiClientBindings("orders", List.of(
                        new Binding("orders", "ordersHz", "ordersManager", List.of()),
                        new Binding("catalog", "catalogHz", "catalogManager", List.of()))))
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("bound client"));
        app.withPropertyValues(ENABLED).withBean(MultiClientBindings.class, Boot3MultiClusterValidationTest::pair,
                        definition -> definition.setScope("prototype"))
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("singleton"));
        verify(orders, never()).getLifecycleService();
    }

    @Test
    void rejectsExtraAndAliasedClientsBeforeAttaching() {
        var enabled = app.withPropertyValues(ENABLED).withBean(MultiClientBindings.class, Boot3MultiClusterValidationTest::pair);
        enabled.withBean("third", HazelcastInstance.class, Boot3MultiClusterValidationTest::client)
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("HazelcastInstance"));
        new ApplicationContextRunner().withUserConfiguration(App.class).withPropertyValues(ENABLED)
                .withBean("ordersHz", HazelcastInstance.class, () -> orders)
                .withBean("catalogHz", HazelcastInstance.class, () -> orders)
                .withBean(MultiClientBindings.class, Boot3MultiClusterValidationTest::pair)
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("distinct clients"));
        verify(orders, never()).getLifecycleService();
    }

    @Test
    @SuppressWarnings("unchecked")
    void refreshFailureAfterAttachmentRemovesListenerAndBothMonitors() {
        ITopic<Object> topic = mock(ITopic.class);
        UUID registration = UUID.randomUUID();
        when(orders.getTopic("shared")).thenReturn(topic);
        when(topic.addMessageListener(any())).thenReturn(registration);
        var first = mock(com.hazelcast.core.LifecycleService.class);
        var second = mock(com.hazelcast.core.LifecycleService.class);
        when(orders.getLifecycleService()).thenReturn(first);
        when(catalog.getLifecycleService()).thenReturn(second);
        UUID orderMonitor = UUID.randomUUID();
        UUID catalogMonitor = UUID.randomUUID();
        when(first.addLifecycleListener(any())).thenReturn(orderMonitor);
        when(second.addLifecycleListener(any())).thenReturn(catalogMonitor);
        app.withPropertyValues(ENABLED).withBean("listener", Listener.class)
                .withBean(MultiClientBindings.class, Boot3MultiClusterValidationTest::pair)
                .withInitializer(ctx -> ctx.addApplicationListener((ApplicationListener<ContextRefreshedEvent>) event -> {
                    throw new IllegalStateException("refresh failed");
                }))
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("refresh failed"));
        verify(topic).removeMessageListener(registration);
        verify(first).removeLifecycleListener(orderMonitor);
        verify(second).removeLifecycleListener(catalogMonitor);
        verify(orders, never()).shutdown();
        verify(catalog, never()).shutdown();
    }

    @Test
    @SuppressWarnings("unchecked")
    void persistentRemovalFailureDoesNotBlockTheOtherBinding() {
        ITopic<Object> first = mock(ITopic.class);
        ITopic<Object> second = mock(ITopic.class);
        when(orders.getTopic("shared")).thenReturn(first);
        when(catalog.getTopic("shared")).thenReturn(second);
        // Even identical UUIDs are scoped to the particular client's topic.
        UUID id = UUID.randomUUID();
        when(first.addMessageListener(any())).thenReturn(id);
        when(second.addMessageListener(any())).thenReturn(id);
        when(second.removeMessageListener(id)).thenThrow(new IllegalStateException("still offline"));
        app.withPropertyValues(ENABLED)
                .withBean("first", Listener.class).withBean("second", Listener.class)
                .withBean(MultiClientBindings.class, () -> new MultiClientBindings("orders", List.of(
                        new Binding("orders", "ordersHz", null, List.of()),
                        new Binding("catalog", "catalogHz", null, List.of("second")))))
                .run(ctx -> {
                    var registry = ctx.getBean(HazelcastClientRegistry.class);
                    registry.detach("catalog");
                    verify(second, times(2)).removeMessageListener(id);
                    verify(first, never()).removeMessageListener(any());
                    assertThat(registry.client("orders")).isSameAs(orders);
                    assertThat(registry.status("catalog")).isEqualTo("DOWN");

                    registry.close();
                    verify(second, times(3)).removeMessageListener(id);
                    verify(first).removeMessageListener(id);
                });
        verify(first).removeMessageListener(id);
        verify(orders, never()).shutdown();
        verify(catalog, never()).shutdown();
    }

    @Test
    @SuppressWarnings("unchecked")
    void secondRegistrationFailureRollsBackFirstAndAllowsRetry() {
        ITopic<Object> first = mock(ITopic.class);
        ITopic<Object> second = mock(ITopic.class);
        when(orders.getTopic("shared")).thenReturn(first);
        when(catalog.getTopic("shared")).thenReturn(second);
        UUID registration = UUID.randomUUID();
        when(first.addMessageListener(any())).thenReturn(registration);
        when(second.addMessageListener(any())).thenThrow(new IllegalStateException("second failed")).thenReturn(UUID.randomUUID());
        var runner = app.withPropertyValues(ENABLED)
                .withBean("first", Listener.class).withBean("second", Listener.class)
                .withBean(MultiClientBindings.class, () -> new MultiClientBindings("orders", List.of(
                        new Binding("orders", "ordersHz", null, List.of()),
                        new Binding("catalog", "catalogHz", null, List.of("second")))));
        runner.run(ctx -> assertThat(ctx.getStartupFailure()).hasStackTraceContaining("second failed"));
        verify(first).removeMessageListener(registration);
        runner.run(ctx -> {
            var registry = ctx.getBean(HazelcastClientRegistry.class);
            assertThat(registry.client("orders")).isSameAs(orders);
            registry.close();
            registry.close();
        });
        verify(first, times(2)).removeMessageListener(registration);
        verify(orders, never()).shutdown();
        verify(catalog, never()).shutdown();
    }
}
