package io.github.javaquasar.hazelcast.toolkit.spring.test;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.EvictionPolicy;
import com.hazelcast.config.NearCacheConfig;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.InstantiationAwareBeanPostProcessor;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindException;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindingPostProcessor;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.convert.ConversionFailedException;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ByteArrayResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

public abstract class NearCacheBindingTestSupport {

    private static final String PROPERTIES_BEAN = "hzToolkitProperties";
    private static final String RULE = "hazelcast.toolkit.near-cache.maps.users.";
    private static final String POLICY = RULE + "eviction.policy";
    private static final String TTL = RULE + "time-to-live-seconds";
    private static final String TTL_VALIDATION = "hazelcast.toolkit.near-cache.maps[users].time-to-live-seconds";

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

    @TestFactory
    protected Stream<DynamicTest> separatesBindingFromRuleApplication() {
        return Arrays.stream(Mode.values()).flatMap(mode -> Stream.of(
                DynamicTest.dynamicTest(mode + ": invalid policy fails on refresh",
                        () -> assertInvalidPolicy(mode)),
                DynamicTest.dynamicTest(mode + ": valid policy and TTL",
                        () -> assertRuleApplication(mode, 60)),
                DynamicTest.dynamicTest(mode + ": negative TTL binds before rule application",
                        () -> assertRuleApplication(mode, -1))));
    }

    private static void assertInvalidPolicy(Mode mode) {
        var calls = new ArrayList<String>();
        try (var context = bindingContext(mode, "BOGUS", 60, calls)) {
            var failure = assertThrows(ConfigurationPropertiesBindException.class, context::refresh);
            assertEquals(PROPERTIES_BEAN, failure.getBeanName());
            BindException binding = findCause(failure, BindException.class);
            assertEquals(POLICY, binding.getName().toString());
            assertNotNull(binding.getProperty());
            assertEquals(POLICY, binding.getProperty().getName().toString());
            assertEquals(EvictionPolicy.class,
                    findCause(binding, ConversionFailedException.class).getTargetType().getType());
            assertTrue(calls.isEmpty(), calls::toString);
        }
    }

    private static void assertRuleApplication(Mode mode, int ttl) {
        var calls = new ArrayList<String>();
        try (var context = bindingContext(mode, "LRU", ttl, calls)) {
            context.refresh();
            assertTrue(context.getBeanFactory().containsSingleton(PROPERTIES_BEAN));
            assertEquals(List.of(mode.instanceBean),
                    List.of(context.getBeanNamesForType(HazelcastInstance.class, true, false)));
            assertFalse(context.getBeanFactory().containsSingleton(mode.instanceBean));
            assertTrue(calls.isEmpty(), calls::toString);
            var nearCache = context.getBean(HzToolkitProperties.class).getNearCache();
            assertEquals(mode.enabled, nearCache.isEnabled());
            assertEquals(Set.of("users"), nearCache.getMaps().keySet());
            var users = nearCache.getMaps().get("users");
            assertEquals(ttl, users.getTimeToLiveSeconds());
            assertEquals(EvictionPolicy.LRU, users.getEviction().getPolicy());

            if (mode == Mode.MEMBER) {
                var member = context.getBean(HazelcastMemberFactory.class).createMemberConfig(
                        "near-cache-test", "near-cache-test", 0, false, null, false, false, List.of(), null);
                var memberUsers = member.getMapConfig("users");
                assertEquals(17, memberUsers.getTimeToLiveSeconds());
                assertFalse(memberUsers.isNearCacheEnabled());
                assertEquals(List.of("member customizer"), calls);
                assertFalse(context.getBeanFactory().containsSingleton("hazelcastClientFactory"));
            } else if (mode == Mode.ENABLED_CLIENT && ttl < 0) {
                var failure = assertThrows(IllegalArgumentException.class, () -> clientConfig(context));
                assertTrue(failure.getMessage().startsWith(TTL_VALIDATION + " "), failure::getMessage);
                assertTrue(calls.isEmpty(), calls::toString);
            } else {
                var client = clientConfig(context);
                if (mode == Mode.ENABLED_CLIENT) {
                    assertEquals(42, assertPolicy(client, "users", EvictionPolicy.LRU).getTimeToLiveSeconds());
                } else {
                    assertEquals(Set.of("manual"), client.getNearCacheConfigMap().keySet());
                }
                assertEquals(List.of("client customizer"), calls);
            }
            assertFalse(context.getBeanFactory().containsSingleton(mode.instanceBean));
        }
    }

    private static AnnotationConfigApplicationContext bindingContext(Mode mode, String policy, int ttl,
                                                                     List<String> calls) {
        var context = new AnnotationConfigApplicationContext();
        var properties = new HashMap<String, Object>(Map.of(
                "hazelcast.toolkit.instance.mode", mode == Mode.MEMBER ? "member" : "client",
                "hazelcast.toolkit.near-cache.enabled", mode.enabled,
                POLICY, policy,
                TTL, ttl));
        if (mode == Mode.MEMBER) {
            properties.put("hazelcast.toolkit.member.maps[0].name", "users");
            properties.put("hazelcast.toolkit.member.maps[0].time-to-live-seconds", 17);
        }
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("near-cache-test", properties));
        context.register(Application.class);
        context.registerBean(FirstCustomizer.class, () -> new FirstCustomizer(config -> {
            calls.add("client customizer");
            if (!mode.enabled) {
                assertTrue(config.getNearCacheConfigMap().isEmpty());
                config.addNearCacheConfig(new NearCacheConfig("manual"));
            } else {
                var users = assertPolicy(config, "users", EvictionPolicy.LRU);
                assertEquals(ttl, users.getTimeToLiveSeconds());
                users.setTimeToLiveSeconds(42);
            }
        }));
        context.registerBean(HazelcastMemberConfigCustomizer.class, () -> config -> calls.add("member customizer"));
        context.addBeanFactoryPostProcessor(factory -> {
            // Bind properties during refresh, but never start an instance or its consumers.
            for (String name : factory.getBeanDefinitionNames()) {
                var definition = factory.getBeanDefinition(name);
                if (definition.getRole() != BeanDefinition.ROLE_INFRASTRUCTURE) {
                    definition.setLazyInit(!PROPERTIES_BEAN.equals(name));
                }
            }
            factory.addBeanPostProcessor(new InstantiationAwareBeanPostProcessor() {
                @Override
                public Object postProcessBeforeInstantiation(Class<?> beanClass, String beanName) {
                    if (mode.instanceBean.equals(beanName) || HazelcastInstance.class.isAssignableFrom(beanClass)) {
                        fail("Unexpected instance startup: " + beanName);
                    }
                    return null;
                }
            });
        });
        return context;
    }

    private static <T extends Throwable> T findCause(Throwable failure, Class<T> type) {
        for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return type.cast(cause);
            }
        }
        return fail("Missing cause: " + type.getName(), failure);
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

    private enum Mode {
        DISABLED_CLIENT(false, "hazelcastInstance"),
        ENABLED_CLIENT(true, "hazelcastInstance"),
        MEMBER(true, "hazelcastMemberInstance");

        private final boolean enabled;
        private final String instanceBean;

        Mode(boolean enabled, String instanceBean) {
            this.enabled = enabled;
            this.instanceBean = instanceBean;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(excludeName = {
            "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "org.springframework.boot.autoconfigure.hazelcast.HazelcastAutoConfiguration",
            "org.springframework.boot.hazelcast.autoconfigure.HazelcastAutoConfiguration"
    })
    static class Application {}
}
