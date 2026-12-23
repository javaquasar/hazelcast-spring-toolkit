package io.github.javaquasar.hazelcast.toolkit.spring.test;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.EvictionPolicy;
import com.hazelcast.config.NearCacheConfig;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindingPostProcessor;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.io.ByteArrayResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public abstract class NearCacheBindingTestSupport {

    private static final String YAML = """
            hazelcast:
              toolkit:
                instance:
                  mode: %s
                near-cache:
                  %s
                  maps:
                    users:
                      time-to-live-seconds: 300
                      max-idle-seconds: 60
                      invalidate-on-change: false
                      eviction:
                        size: 10000
                        policy: LRU
                    "[users-*]":
                      eviction:
                        size: 2000
                        policy: LFU
                    "[catalog.items]":
                      eviction:
                        size: 3000
                        policy: RANDOM
                    sessions:
                      eviction:
                        policy: NONE
            """;

    private final Class<?> autoConfiguration;

    protected NearCacheBindingTestSupport(Class<?> autoConfiguration) {
        this.autoConfiguration = autoConfiguration;
    }

    @Test
    protected void bindsYamlBeforeHighestPriorityCustomizer() throws IOException {
        withConfig("client", "enabled: true", config -> {
            assertEquals(Set.of("users", "users-*", "catalog.items", "sessions"),
                    config.getNearCacheConfigMap().keySet());
            NearCacheConfig users = assertPolicy(config, "users", EvictionPolicy.LRU);
            assertEquals(300, users.getTimeToLiveSeconds());
            assertEquals(60, users.getMaxIdleSeconds());
            assertEquals(false, users.isInvalidateOnChange());
            assertEquals(10000, users.getEvictionConfig().getSize());
            assertEquals(2000, assertPolicy(config, "users-*", EvictionPolicy.LFU).getEvictionConfig().getSize());
            assertEquals(3000, assertPolicy(config, "catalog.items", EvictionPolicy.RANDOM).getEvictionConfig().getSize());
            assertPolicy(config, "sessions", EvictionPolicy.NONE);
            users.setTimeToLiveSeconds(42);
        }, context -> assertEquals(42, clientConfig(context).getNearCacheConfig("users").getTimeToLiveSeconds()));
    }

    @Test
    protected void defaultsToDisabledWithoutSuppressingUserCustomization() throws IOException {
        withConfig("client", "# enabled omitted", config -> {
            assertTrue(config.getNearCacheConfigMap().isEmpty());
            config.addNearCacheConfig(new NearCacheConfig("manual"));
        }, context -> assertEquals(Set.of("manual"), clientConfig(context).getNearCacheConfigMap().keySet()));
    }

    @Test
    protected void isolatesMemberMode() throws IOException {
        withConfig("member", "enabled: true", null, context -> {
            assertEquals(List.of("hazelcastMemberInstance"),
                    List.of(context.getBeanNamesForType(HazelcastInstance.class, true, false)));
            assertTrue(clientConfig(context).getNearCacheConfigMap().isEmpty());
            var memberConfig = context.getBean(HazelcastMemberFactory.class).createMemberConfig(
                    "near-cache-test", "near-cache-test", 0, false, null, false, false, List.of(), null);
            assertTrue(memberConfig.getMapConfigs().values().stream().noneMatch(map -> map.isNearCacheEnabled()));
        });
    }

    @Test
    protected void isolatesNoneMode() throws IOException {
        withConfig("none", "enabled: true", null, context -> {
            assertEquals(0, context.getBeanNamesForType(HazelcastInstance.class, true, false).length);
            assertTrue(clientConfig(context).getNearCacheConfigMap().isEmpty());
        });
    }

    private void withConfig(String mode, String enabledLine, Consumer<ClientConfig> customizer,
                            Consumer<AnnotationConfigApplicationContext> assertions) throws IOException {
        try (var context = new AnnotationConfigApplicationContext()) {
            var yaml = new ByteArrayResource(YAML.formatted(mode, enabledLine).getBytes(StandardCharsets.UTF_8));
            new YamlPropertySourceLoader().load("near-cache-test", yaml)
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

    private static ClientConfig clientConfig(AnnotationConfigApplicationContext context) {
        return context.getBean(HazelcastClientFactory.class).createClientConfig(
                "near-cache-test", null, null, "near-cache-test", List.of("127.0.0.1:5701"), true, null);
    }

    private static NearCacheConfig assertPolicy(ClientConfig config, String name, EvictionPolicy policy) {
        NearCacheConfig nearCache = config.getNearCacheConfigMap().get(name);
        assertNotNull(nearCache, name);
        assertEquals(policy, nearCache.getEvictionConfig().getEvictionPolicy(), name);
        return nearCache;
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
