package io.github.javaquasar.hazelcast.toolkit.spring.test;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindingPostProcessor;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.io.ByteArrayResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

public abstract class ClientRetryBindingTestSupport {

    private static final String MODE_YAML = """
            hazelcast:
              toolkit:
                instance:
                  mode: %s
            """;

    private static final String CLIENT_YAML = """
            client:
              reconnect-mode: "OFF"
              retry:
                cluster-connect-timeout-millis: 12000
                initial-backoff-millis: 250
                max-backoff-millis: 4500
                multiplier: 1.75
                jitter: 0.125
            """;

    private final Class<?> autoConfiguration;

    protected ClientRetryBindingTestSupport(Class<?> autoConfiguration) {
        this.autoConfiguration = autoConfiguration;
    }

    @Test
    protected void bindsYamlBeforeHighestPriorityCustomizer() throws IOException {
        var expected = defaultStrategy().setReconnectMode(ReconnectMode.OFF);
        expected.getConnectionRetryConfig()
                .setClusterConnectTimeoutMillis(12000)
                .setInitialBackoffMillis(250)
                .setMaxBackoffMillis(4500)
                .setMultiplier(1.75)
                .setJitter(0.125);

        withConfig("client", CLIENT_YAML, config -> {
            var strategy = config.getConnectionStrategyConfig();
            assertEquals(expected, strategy);
            strategy.setReconnectMode(ReconnectMode.ASYNC);
            strategy.getConnectionRetryConfig().setClusterConnectTimeoutMillis(18000);
        }, context -> {
            var overridden = new ClientConnectionStrategyConfig(expected).setReconnectMode(ReconnectMode.ASYNC);
            overridden.getConnectionRetryConfig().setClusterConnectTimeoutMillis(18000);
            assertEquals(overridden, connectionStrategy(context));
        });
    }

    @Test
    protected void preservesHazelcastDefaultsWhenClientSettingsAreAbsent() throws IOException {
        withConfig("client", "", null,
                context -> assertEquals(defaultStrategy(), connectionStrategy(context)));
    }

    @Test
    protected void preservesOmittedSettingsWhenOnlyOneRetryFieldIsSet() throws IOException {
        withConfig("client", """
                client:
                  retry:
                    initial-backoff-millis: 250
                """, null, context -> {
            var expected = defaultStrategy();
            expected.getConnectionRetryConfig().setInitialBackoffMillis(250);
            assertEquals(expected, connectionStrategy(context));
        });
    }

    @Test
    protected void bindsReconnectModeWithoutRetrySettings() throws IOException {
        for (var mode : List.of(ReconnectMode.ON, ReconnectMode.ASYNC)) {
            withConfig("client", """
                    client:
                      reconnect-mode: "%s"
                    """.formatted(mode.name()), null, context ->
                    assertEquals(defaultStrategy().setReconnectMode(mode), connectionStrategy(context)));
        }
    }

    @Test
    protected void isolatesMemberMode() throws IOException {
        withConfig("member", CLIENT_YAML, null, context -> {
            assertEquals(List.of("hazelcastMemberInstance"),
                    List.of(context.getBeanNamesForType(HazelcastInstance.class, true, false)));
            assertEquals(defaultStrategy(), connectionStrategy(context));
        });
    }

    @Test
    protected void isolatesNoneMode() throws IOException {
        withConfig("none", CLIENT_YAML, null, context -> {
            assertEquals(0, context.getBeanNamesForType(HazelcastInstance.class, true, false).length);
            assertEquals(defaultStrategy(), connectionStrategy(context));
        });
    }

    private void withConfig(String mode, String clientYaml, Consumer<ClientConfig> customizer,
                            Consumer<AnnotationConfigApplicationContext> assertions) throws IOException {
        try (var context = new AnnotationConfigApplicationContext()) {
            var yaml = new ByteArrayResource(
                    (MODE_YAML.formatted(mode) + clientYaml.indent(4)).getBytes(StandardCharsets.UTF_8));
            new YamlPropertySourceLoader().load("client-retry-test", yaml)
                    .forEach(context.getEnvironment().getPropertySources()::addFirst);
            ConfigurationPropertiesBindingPostProcessor.register(context);
            if (customizer != null) {
                context.registerBean(FirstCustomizer.class, () -> new FirstCustomizer(customizer));
            }
            context.register(autoConfiguration);
            // Keep instance beans and their consumers dormant; only build configs.
            context.addBeanFactoryPostProcessor(factory -> {
                for (String name : factory.getBeanDefinitionNames()) {
                    factory.getBeanDefinition(name).setLazyInit(true);
                }
            });
            context.refresh();
            assertions.accept(context);
        }
    }

    private static ClientConnectionStrategyConfig connectionStrategy(AnnotationConfigApplicationContext context) {
        return context.getBean(HazelcastClientFactory.class).createClientConfig(
                "client-retry-test", null, null, "client-retry-test", List.of("127.0.0.1:5701"), true, null)
                .getConnectionStrategyConfig();
    }

    private static ClientConnectionStrategyConfig defaultStrategy() {
        return new ClientConfig().getConnectionStrategyConfig();
    }

    private record FirstCustomizer(Consumer<ClientConfig> action)
            implements HazelcastClientConfigCustomizer, PriorityOrdered {

        @Override
        public int getOrder() {
            return HIGHEST_PRECEDENCE;
        }

        @Override
        public void customize(ClientConfig config) {
            action.accept(config);
        }
    }
}
