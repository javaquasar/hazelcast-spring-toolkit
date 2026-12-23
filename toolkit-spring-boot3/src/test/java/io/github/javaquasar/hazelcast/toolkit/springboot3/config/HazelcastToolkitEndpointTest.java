package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleService;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.springboot3.actuator.HazelcastNearCacheEndpoint;
import io.github.javaquasar.hazelcast.toolkit.springboot3.actuator.HazelcastToolkitEndpoint;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.endpoint.InvocationContext;
import org.springframework.boot.actuate.endpoint.SecurityContext;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.invoke.ParameterValueMapper;
import org.springframework.boot.actuate.endpoint.web.EndpointMediaTypes;
import org.springframework.boot.actuate.endpoint.web.ExposableWebEndpoint;
import org.springframework.boot.actuate.endpoint.web.WebEndpointHttpMethod;
import org.springframework.boot.actuate.endpoint.web.annotation.WebEndpointDiscoverer;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HazelcastToolkitEndpointTest {

    private static final String ENABLED = "hazelcast.toolkit.actuator.toolkit-endpoint.enabled=true";
    private static final String EXPOSED = "management.endpoints.web.exposure.include=hazelcastToolkit";
    private static final String PRIVATE_INSTANCE_NAME = "diagnostics-private-instance-sentinel";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(HazelcastToolkitEndpointAutoConfiguration.class))
            .withBean(HzToolkitProperties.class, HzToolkitProperties::new);

    @Test
    void exposureAloneDoesNotEnableEndpoint() {
        withHazelcast().withPropertyValues(EXPOSED).run(context -> {
            assertThat(context).doesNotHaveBean(HazelcastToolkitEndpoint.class);
            assertThat(webEndpoints(context)).isEmpty();
        });
    }

    @Test
    void enabledEndpointIsNotExposedByDefault() {
        withHazelcast().withPropertyValues(ENABLED).run(context -> {
            assertThat(context).hasSingleBean(HazelcastToolkitEndpoint.class)
                    .doesNotHaveBean(HazelcastNearCacheEndpoint.class);
            assertThat(webEndpoints(context)).isEmpty();
        });
    }

    @Test
    void explicitExposureDiscoversOnlyGetOperation() {
        withHazelcast().withPropertyValues(ENABLED, EXPOSED).run(context -> {
            assertThat(webEndpoints(context)).singleElement().satisfies(endpoint -> {
                assertThat(endpoint.getRootPath()).isEqualTo("hazelcastToolkit");
                assertThat(endpoint.getOperations()).singleElement().satisfies(operation -> {
                    assertThat(operation.getRequestPredicate().getHttpMethod()).isEqualTo(WebEndpointHttpMethod.GET);
                    assertThat(operation.getRequestPredicate().getPath()).isEqualTo("hazelcastToolkit");
                    Object response = operation.invoke(new InvocationContext(SecurityContext.NONE, Map.of()));
                    assertThat(response).isInstanceOf(Map.class);
                    assertThat(((Map<?, ?>) response).keySet()).isEqualTo(Set.of(
                            "mode", "status", "memberCount", "dataMemberCount", "liteMemberCount",
                            "routing", "cacheProviders", "listeners", "compact"));
                    assertThat(response.toString()).doesNotContain(PRIVATE_INSTANCE_NAME);
                });
            });
        });
    }

    @Test
    void enabledEndpointRequiresHazelcastInstance() {
        contextRunner.withPropertyValues(ENABLED).run(context ->
                assertThat(context).doesNotHaveBean(HazelcastToolkitEndpoint.class));
    }

    @Test
    void endpointRequiresActuator() {
        withHazelcast()
                .withPropertyValues(ENABLED)
                .withClassLoader(new FilteredClassLoader(Endpoint.class))
                .run(context -> assertThat(context).doesNotHaveBean(HazelcastToolkitEndpoint.class));
    }

    @Test
    void contextShutdownClosesDiagnosticsMonitor() {
        HazelcastInstance instance = mock(HazelcastInstance.class);
        LifecycleService lifecycle = mock(LifecycleService.class);
        UUID registration = UUID.randomUUID();
        when(instance.getLifecycleService()).thenReturn(lifecycle);
        when(lifecycle.addLifecycleListener(any())).thenReturn(registration);

        contextRunner.withBean(HazelcastInstance.class, () -> instance)
                .withPropertyValues(ENABLED)
                .run(context -> assertThat(context).hasSingleBean(HazelcastToolkitEndpoint.class));

        verify(lifecycle).removeLifecycleListener(registration);
    }

    private ApplicationContextRunner withHazelcast() {
        return contextRunner.withBean(HazelcastInstance.class, () -> {
            HazelcastInstance instance = mock(HazelcastInstance.class);
            when(instance.getName()).thenReturn(PRIVATE_INSTANCE_NAME);
            return instance;
        });
    }

    private static Collection<ExposableWebEndpoint> webEndpoints(ApplicationContext context) {
        // This starter's test classpath has Actuator discovery, but not its web auto-configuration.
        Set<String> includes = Binder.get(context.getEnvironment())
                .bind("management.endpoints.web.exposure.include", Bindable.setOf(String.class))
                .orElse(Set.of("health"));
        return new WebEndpointDiscoverer(context, ParameterValueMapper.NONE, EndpointMediaTypes.DEFAULT,
                List.of(), List.of(), List.of(),
                List.of(endpoint -> includes.contains(endpoint.getEndpointId().toString())), List.of())
                .getEndpoints();
    }
}
