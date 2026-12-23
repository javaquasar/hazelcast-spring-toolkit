package io.github.javaquasar.hazelcast.toolkit.hazelcast;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.client.config.ConnectionRetryConfig;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.ClientRetryProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class ClientRetryConfigurationTest {

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 3_000_000_000L})
    void acceptsTimeoutAndBackoffBoundaries(long timeout) {
        var properties = new HzToolkitProperties();
        var retry = properties.getClient().getRetry();
        retry.setClusterConnectTimeoutMillis(timeout);
        retry.setInitialBackoffMillis(0);
        retry.setMaxBackoffMillis(0);
        retry.setMultiplier(1.0);
        retry.setJitter(1.0);

        var expected = new ConnectionRetryConfig().setClusterConnectTimeoutMillis(timeout)
                .setInitialBackoffMillis(0).setMaxBackoffMillis(0).setMultiplier(1).setJitter(1);
        assertEquals(expected, build(properties).getConnectionStrategyConfig().getConnectionRetryConfig());
    }

    @Test
    void rejectsNegativeDurationsAndInconsistentEffectiveBackoff() {
        invalid("cluster-connect-timeout-millis", r -> r.setClusterConnectTimeoutMillis(-2L));
        invalid("initial-backoff-millis", r -> r.setInitialBackoffMillis(-1));
        invalid("max-backoff-millis", r -> r.setMaxBackoffMillis(-1));
        var defaults = new ConnectionRetryConfig();
        invalid("max-backoff-millis", r -> r.setMaxBackoffMillis(defaults.getInitialBackoffMillis() - 1));
        invalid("initial-backoff-millis", r -> r.setInitialBackoffMillis(defaults.getMaxBackoffMillis() + 1));
        invalid("max-backoff-millis", r -> {
            r.setInitialBackoffMillis(50);
            r.setMaxBackoffMillis(49);
        });
    }

    @Test
    void rejectsOutOfRangeAndNonFiniteFactors() {
        invalid("multiplier", r -> r.setMultiplier(0.99));
        invalid("jitter", r -> r.setJitter(-0.01));
        invalid("jitter", r -> r.setJitter(1.01));
        for (double value : List.of(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            invalid("multiplier", r -> r.setMultiplier(value));
            invalid("jitter", r -> r.setJitter(value));
        }
    }

    @Test
    void asyncReconnectDoesNotMakeStartupAsynchronousOrLeaveAClientAfterExhaustion() throws Exception {
        String name = "unavailable-" + UUID.randomUUID();
        int port;
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        var properties = new HzToolkitProperties();
        properties.getClient().setReconnectMode(ReconnectMode.ASYNC);
        var retry = properties.getClient().getRetry();
        retry.setClusterConnectTimeoutMillis(500L);
        retry.setInitialBackoffMillis(50);
        retry.setMaxBackoffMillis(150);
        var factory = factory(properties);
        assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
            var failure = assertThrows(IllegalStateException.class, () -> {
                var client = factory.createClient(name, name, List.of("127.0.0.1:" + port), true, null);
                client.shutdown();
                fail("Synchronous startup unexpectedly succeeded");
            });
            assertTrue(failure.getMessage().contains("Unable to connect"), failure::getMessage);
            assertNull(HazelcastClient.getHazelcastClientByName(name));
        });
    }

    private static void invalid(String field, Consumer<ClientRetryProperties> change) {
        var properties = new HzToolkitProperties();
        change.accept(properties.getClient().getRetry());
        var failure = assertThrows(IllegalArgumentException.class, () -> build(properties));
        assertTrue(failure.getMessage().contains("hazelcast.toolkit.client.retry." + field), failure::getMessage);
    }

    private static ClientConfig build(HzToolkitProperties properties) {
        return factory(properties).createClientConfig("client", "cluster", List.of(), true, null);
    }

    private static HazelcastClientFactory factory(HzToolkitProperties properties) {
        return new HazelcastClientFactory(new ReflectionsClassScanner(), properties, List.of());
    }
}
