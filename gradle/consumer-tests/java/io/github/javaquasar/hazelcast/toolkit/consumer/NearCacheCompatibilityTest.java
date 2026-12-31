package io.github.javaquasar.hazelcast.toolkit.consumer;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.InstantiationAwareBeanPostProcessor;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ByteArrayResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class NearCacheCompatibilityTest {
    private static String documentedRules() throws IOException {
        var readme = Files.readString(Path.of(System.getProperty("near.cache.readme"))).replace("\r\n", "\n");
        int section = readme.indexOf("#### Which maps use the Near Cache?");
        assertTrue(section >= 0, "Missing Near Cache example");
        String fence = "```yaml\n";
        int start = readme.indexOf(fence, section);
        int end = readme.indexOf("\n```", start);
        assertTrue(start >= 0 && end > start, "Missing Near Cache YAML");
        return readme.substring(start + fence.length(), end);
    }

    @BeforeAll
    static void reportRun() {
        System.out.println("NEAR_CACHE_RUN=" + System.getProperty("near.cache.run"));
    }

    @Test
    void bracketedRulesSelectExpectedMaps() throws IOException {
        String yaml = documentedRules();
        withoutStartup(yaml, context -> {
            assertSelection(clientConfig(context), 60);
            var maps = context.getBean(HzToolkitProperties.class).getNearCache().getMaps();
            assertEquals(Set.of("orders-*", "orders-eu-*", "orders-eu-live"), maps.keySet());
        });

        withoutStartup(yaml.replace("time-to-live-seconds: 60", "time-to-live-seconds: 90"),
                context -> assertSelection(clientConfig(context), 90));
    }

    static void withoutStartup(String yaml, Consumer<AnnotationConfigApplicationContext> scenario) throws IOException {
        withContext(yaml, NearCacheCompatibilityTest::preventStartup, scenario);
    }

    private static void preventStartup(AnnotationConfigApplicationContext context) {
        context.getBeanFactory().addBeanPostProcessor(new InstantiationAwareBeanPostProcessor() {
            @Override
            public Object postProcessBeforeInstantiation(Class<?> type, String name) {
                if (HazelcastInstance.class.isAssignableFrom(type) || name.equals("hazelcastInstance")) {
                    throw new AssertionError("Unexpected instance startup during configuration lookup: " + name);
                }
                return null;
            }
        });
    }

    @Test
    void wildcardReadHitsOnlyMatchingMap() throws IOException {
        String clusterName = "consumer-near-cache-" + UUID.randomUUID();
        var memberConfig = new Config().setClusterName(clusterName).setInstanceName(clusterName);
        memberConfig.setProperty("hazelcast.socket.server.bind.any", "false");
        memberConfig.setProperty("hazelcast.operation.call.timeout.millis", "10000");
        memberConfig.setProperty("hazelcast.graceful.shutdown.max.wait", "10");
        var network = memberConfig.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);

        var member = Hazelcast.newHazelcastInstance(memberConfig);
        try {
            var local = member.getCluster().getLocalMember();
            assertTrue(local.getAddress().getInetAddress().isLoopbackAddress());
            assertEquals(1, member.getCluster().getMembers().size());
            String address = "127.0.0.1:" + local.getAddress().getPort();
            String key = "key";
            String value = "same value";
            member.<String, String>getMap("orders-us-1").put(key, value);
            member.<String, String>getMap("other").put(key, value);

            withContext(documentedRules(), context -> configureClient(context, clusterName, address), context -> {
                var client = context.getBean("hazelcastInstance", HazelcastInstance.class);
                assertEquals(clusterName + "-client", client.getName());
                assertEquals(Set.of(local), client.getCluster().getMembers());

                var cached = client.<String, String>getMap("orders-us-1");
                assertEquals(value, cached.get(key), "Warm the matching map");
                var stats = cached.getLocalMapStats().getNearCacheStats();
                assertNotNull(stats, "orders-us-1 must have a Near Cache");
                long hits = stats.getHits();
                assertEquals(value, cached.get(key), "Read the matching map again");
                assertTrue(cached.getLocalMapStats().getNearCacheStats().getHits() > hits,
                        "The second read of orders-us-1 must record a local Near Cache hit");

                var uncached = client.<String, String>getMap("other");
                assertEquals(value, uncached.get(key));
                assertNull(uncached.getLocalMapStats().getNearCacheStats(), "other must not have a Near Cache");
            });
        } finally {
            member.shutdown();
        }
    }

    private static void configureClient(AnnotationConfigApplicationContext context, String clusterName, String address) {
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("near-cache-loopback", Map.of(
                "hazelcast.toolkit.cluster-name", clusterName,
                "hazelcast.client.instance-name", clusterName + "-client",
                "hazelcast.toolkit.network.seed-members[0]", address)));
        context.registerBean(HazelcastClientConfigCustomizer.class, () -> config -> {
            assertEquals(List.of(address), config.getNetworkConfig().getAddresses());
            config.getNetworkConfig().getAutoDetectionConfig().setEnabled(false);
            config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
            config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
        });
    }

    static ClientConfig clientConfig(AnnotationConfigApplicationContext context) {
        return context.getBean(HazelcastClientFactory.class).createClientConfig(
                "near-cache-config", "near-cache-config", List.of("127.0.0.1:5701"), true, null);
    }

    private static void assertSelection(ClientConfig config, int broadTtl) {
        assertTtl(config, "orders-us-1", broadTtl);
        assertTtl(config, "orders-eu-1", 30);
        assertTtl(config, "orders-eu-live", 5);
        assertNull(config.getNearCacheConfig("other"), "Unmatched map must not have a Near Cache");
    }

    private static void assertTtl(ClientConfig config, String map, int seconds) {
        var rule = config.getNearCacheConfig(map);
        assertNotNull(rule, "No Near Cache rule matched " + map);
        assertEquals(seconds, rule.getTimeToLiveSeconds(), map + " Near Cache TTL");
    }

    static void addYaml(AnnotationConfigApplicationContext context, String name, String yaml) throws IOException {
        // Boot 2 without SpringApplication logs the whole document at DEBUG before binding.
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(
                "org.springframework.boot.env.OriginTrackedYamlLoader");
        var previous = logger.getLevel();
        try {
            logger.setLevel(ch.qos.logback.classic.Level.INFO);
            var resource = new ByteArrayResource(yaml.getBytes(StandardCharsets.UTF_8));
            new YamlPropertySourceLoader().load(name, resource)
                    .forEach(context.getEnvironment().getPropertySources()::addFirst);
        } finally {
            logger.setLevel(previous);
        }
    }

    private static void withContext(String yaml, Consumer<AnnotationConfigApplicationContext> setup,
                                    Consumer<AnnotationConfigApplicationContext> scenario) throws IOException {
        try (var context = new AnnotationConfigApplicationContext()) {
            addYaml(context, "near-cache-fixture", yaml);
            setup.accept(context);
            context.register(ConsumerApplication.class);
            context.addBeanFactoryPostProcessor(factory -> {
                // Bind eagerly, but only create the client when the live scenario requests it.
                for (String name : factory.getBeanDefinitionNames()) {
                    var definition = factory.getBeanDefinition(name);
                    if (definition.getRole() != BeanDefinition.ROLE_INFRASTRUCTURE && !name.equals("hzToolkitProperties")) {
                        definition.setLazyInit(true);
                    }
                }
            });
            context.refresh();
            scenario.accept(context);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(excludeName = {
            "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration",
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"
    })
    static class ConsumerApplication {}
}
