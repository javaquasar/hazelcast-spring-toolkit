package io.github.javaquasar.hazelcast.toolkit.consumer;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.EvictionPolicy;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.NearCacheProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;

import static io.github.javaquasar.hazelcast.toolkit.consumer.NearCacheCompatibilityTest.clientConfig;
import static io.github.javaquasar.hazelcast.toolkit.consumer.NearCacheCompatibilityTest.withoutStartup;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientDefaultsCompatibilityTest {
    @BeforeAll
    static void reportRun() {
        System.out.println("CLIENT_DEFAULTS_RUN=" + System.getProperty("client.defaults.run"));
    }

    @Test
    void omittedSettingsMatchPackagedDefaults() throws IOException {
        var metadata = advertisedDefaults();
        var provider = new ClientConfig().getConnectionStrategyConfig();
        var retry = provider.getConnectionRetryConfig();
        assertEquals(provider.getReconnectMode().name(), metadata.get("client.reconnect-mode"));
        number(metadata, "cluster-connect-timeout-millis", retry.getClusterConnectTimeoutMillis());
        number(metadata, "initial-backoff-millis", retry.getInitialBackoffMillis());
        number(metadata, "max-backoff-millis", retry.getMaxBackoffMillis());
        number(metadata, "multiplier", retry.getMultiplier());
        number(metadata, "jitter", retry.getJitter());
        assertEquals(false, metadata.get("near-cache.enabled"));

        withoutStartup("hazelcast.toolkit.instance.mode: CLIENT", context -> {
            var effective = clientConfig(context);
            assertEquals(provider, effective.getConnectionStrategyConfig());
            assertTrue(effective.getNearCacheConfigMap().isEmpty());
        });
    }

    @Test
    void overridesKeepUnspecifiedFields() throws IOException {
        var defaults = new NearCacheProperties.MapSettings();
        assertEquals(0, defaults.getTimeToLiveSeconds());
        assertEquals(0, defaults.getMaxIdleSeconds());
        assertTrue(defaults.isInvalidateOnChange());
        assertEquals(10000, defaults.getEviction().getSize());
        assertEquals(EvictionPolicy.LRU, defaults.getEviction().getPolicy());

        withoutStartup("""
                hazelcast:
                  toolkit:
                    client:
                      retry:
                        initial-backoff-millis: 250
                    near-cache:
                      enabled: true
                      maps:
                        orders:
                          time-to-live-seconds: 37
                        invoices:
                          max-idle-seconds: 12
                """, context -> {
            var effective = clientConfig(context);
            var expected = new ClientConfig().getConnectionStrategyConfig();
            expected.getConnectionRetryConfig().setInitialBackoffMillis(250);
            assertEquals(expected, effective.getConnectionStrategyConfig());
            for (String name : List.of("orders", "invoices")) {
                var rule = effective.getNearCacheConfigMap().get(name);
                assertNotNull(rule, name);
                assertEquals(name.equals("orders") ? 37 : defaults.getTimeToLiveSeconds(), rule.getTimeToLiveSeconds());
                assertEquals(name.equals("invoices") ? 12 : defaults.getMaxIdleSeconds(), rule.getMaxIdleSeconds());
                assertEquals(defaults.isInvalidateOnChange(), rule.isInvalidateOnChange());
                assertEquals(defaults.getEviction().getSize(), rule.getEvictionConfig().getSize());
                assertEquals(defaults.getEviction().getPolicy(), rule.getEvictionConfig().getEvictionPolicy());
            }
        });
    }

    private static void number(Map<String, Object> metadata, String field, Number expected) {
        var value = assertInstanceOf(Number.class, metadata.get("client.retry." + field), field);
        assertEquals(0, new BigDecimal(expected.toString()).compareTo(new BigDecimal(value.toString())), field);
    }

    private static Map<String, Object> advertisedDefaults() throws IOException {
        // Several JARs have this resource. Only the verified runtime JAR owns the retry defaults.
        try (var jar = new JarFile(System.getProperty("origin.hazelcast-toolkit-runtime"))) {
            var entry = jar.getJarEntry("META-INF/spring-configuration-metadata.json");
            assertNotNull(entry);
            try (var stream = jar.getInputStream(entry)) {
                String json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                Map<?, ?> document = new Yaml(new SafeConstructor(new LoaderOptions())).load(json);
                var result = new HashMap<String, Object>();
                for (Object property : (List<?>) document.get("properties")) {
                    var item = (Map<?, ?>) property;
                    String key = (String) item.get("name");
                    if (key.startsWith("hazelcast.toolkit.") && item.containsKey("defaultValue")) {
                        assertNull(result.put(key.substring("hazelcast.toolkit.".length()), item.get("defaultValue")), key);
                    }
                }
                return result;
            }
        }
    }
}
