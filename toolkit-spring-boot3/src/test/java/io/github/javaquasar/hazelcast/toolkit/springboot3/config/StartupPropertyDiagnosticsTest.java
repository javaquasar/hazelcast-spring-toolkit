package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import com.hazelcast.client.Client;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.spring.test.StartupPropertyDiagnosticsTestSupport;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.HazelcastClientRegistry;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StartupPropertyDiagnosticsTest extends StartupPropertyDiagnosticsTestSupport {
    StartupPropertyDiagnosticsTest() {
        super(HazelcastToolkitAutoConfiguration.class, HazelcastToolkitWithoutJCacheAutoConfiguration.class);
    }

    @Test
    void explicitTwoClientStartupDoesNotWarn() throws ClassNotFoundException {
        var first = client();
        var second = client();
        var bindings = new MultiClientBindings("first", List.of(
                new MultiClientBindings.Binding("first", "firstClient", null, List.of()),
                new MultiClientBindings.Binding("second", "secondClient", null, List.of())));
        var multiClient = Class.forName(HazelcastClientRegistry.class.getPackageName() + ".MultiClientAutoConfiguration");
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HazelcastToolkitAutoConfiguration.class,
                        HazelcastToolkitWithoutJCacheAutoConfiguration.class, multiClient))
                .withPropertyValues("hazelcast.toolkit.multi-client.enabled=true", WRONG_MODE + "=member")
                .withBean(MultiClientBindings.class, () -> bindings)
                .withBean("firstClient", HazelcastInstance.class, () -> first)
                .withBean("secondClient", HazelcastInstance.class, () -> second)
                .run(context -> {
                    var registry = context.getBean(HazelcastClientRegistry.class);
                    assertSame(first, registry.client("first"));
                    assertSame(second, registry.client("second"));
                    assertEquals(List.of(), warnings());
                });
    }

    private static HazelcastInstance client() {
        var endpoint = mock(Client.class);
        when(endpoint.getUuid()).thenReturn(UUID.randomUUID());
        var instance = mock(HazelcastInstance.class);
        when(instance.getLocalEndpoint()).thenReturn(endpoint);
        return instance;
    }
}
