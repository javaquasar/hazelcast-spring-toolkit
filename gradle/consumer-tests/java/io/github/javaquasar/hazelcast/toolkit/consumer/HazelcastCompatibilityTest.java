package io.github.javaquasar.hazelcast.toolkit.consumer;

import com.hazelcast.cache.HazelcastCacheManager;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClusterRoutingConfig;
import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;
import com.hazelcast.nio.serialization.genericrecord.GenericRecord;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.github.javaquasar.hazelcast.toolkit.spring.actuator.HazelcastToolkitDiagnostics;
import io.github.javaquasar.hazelcast.toolkit.spring.cache.HazelcastJCacheManagerFactory;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import javax.cache.configuration.MutableConfiguration;
import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Timeout(60)
class HazelcastCompatibilityTest {
    private static HazelcastInstance member;
    private HazelcastInstance client;

    @BeforeAll
    static void startMember() {
        member = newMember();
    }

    private static HazelcastInstance newMember() {
        var config = new Config().setClusterName("consumer-" + UUID.randomUUID());
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        return Hazelcast.newHazelcastInstance(config);
    }

    private void connect(boolean smartRouting, String compactRoot, HazelcastClientConfigCustomizer customize) {
        var factory = new HazelcastClientFactory(SCANNER, List.of(config -> {
            config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
            config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
        }, customize));
        int port = member.getCluster().getLocalMember().getAddress().getPort();
        client = factory.createClient("consumer-" + UUID.randomUUID(), member.getConfig().getClusterName(),
                List.of("127.0.0.1:" + port), smartRouting, compactRoot);
    }

    @AfterEach
    void stopClient() {
        if (client != null) {
            client.shutdown();
        }
    }

    @AfterAll
    static void stopMember() {
        if (member != null) {
            member.shutdown();
        }
    }

    @ParameterizedTest
    @CsvSource({"true, ALL_MEMBERS", "false, SINGLE_MEMBER", "false, ALL_MEMBERS"})
    void runningClientAndDiagnosticsReflectEffectiveRouting(boolean smartRouting, String expected) throws Exception {
        connect(smartRouting, null, config -> {
            if (!smartRouting && expected.equals("ALL_MEMBERS")) {
                assertEquals("SINGLE_MEMBER", routing(config).name());
                overrideRouting(config, expected);
            }
        });
        var actual = (ClientConfig) client.getClass().getMethod("getClientConfig").invoke(client);
        assertEquals(expected, routing(actual).name());
        assertDiagnostics(client, expected);
    }

    interface ConfiguredClient extends HazelcastInstance {
        ClientConfig getClientConfig();
    }

    @Test
    void diagnosticsDoNotHideRoutingLinkageErrors() {
        var config = new ClientConfig();
        var failure = new NoSuchMethodError("routing probe");
        config.getNetworkConfig().setClusterRoutingConfig(mock(ClusterRoutingConfig.class, invocation -> {
            if (invocation.getMethod().getName().equals("getRoutingMode")) {
                throw failure;
            }
            return invocation.callRealMethod();
        }));
        var configured = mock(ConfiguredClient.class);
        when(configured.getClientConfig()).thenReturn(config);
        assertSame(failure, assertThrows(NoSuchMethodError.class, () -> assertDiagnostics(configured, "UNKNOWN")));
    }

    @Test
    void diagnosticsPreserveMultiMemberWithoutStartingAnEnterpriseClient() {
        var factory = new HazelcastClientFactory(SCANNER, List.of(config -> overrideRouting(config, "MULTI_MEMBER")));
        var config = factory.createClientConfig("probe", "probe", List.of("127.0.0.1"), true, null);
        var configured = mock(ConfiguredClient.class);
        when(configured.getClientConfig()).thenReturn(config);
        assertDiagnostics(configured, "MULTI_MEMBER");
    }

    private static void assertDiagnostics(HazelcastInstance instance, String expected) {
        try (var diagnostics = new HazelcastToolkitDiagnostics(instance, new DefaultListableBeanFactory(),
                new HzToolkitProperties())) {
            assertEquals(expected, diagnostics.read().get("routing"));
        }
    }

    // The getter's enum moved in 5.6; newer jars also have two setter overloads.
    private static Enum<?> routing(ClientConfig config) {
        var routing = config.getNetworkConfig().getClusterRoutingConfig();
        try {
            return (Enum<?>) routing.getClass().getMethod("getRoutingMode").invoke(routing);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void overrideRouting(ClientConfig config, String name) {
        var routing = config.getNetworkConfig().getClusterRoutingConfig();
        var type = routing(config).getDeclaringClass();
        try {
            routing.getClass().getMethod("setRoutingMode", type).invoke(routing, type.getField(name).get(null));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void conflictingModesStillBindToCallerOwnedInstancesOnIndependentClusters() {
        connect(true, null, config -> {});
        var other = newMember();
        try {
            var members = Set.copyOf(Hazelcast.getAllHazelcastInstances());
            var clients = Set.copyOf(HazelcastClient.getAllHazelcastClients());
            try (var first = HazelcastJCacheManagerFactory.create(client, Mode.MEMBER);
                 var second = HazelcastJCacheManagerFactory.create(other, Mode.CLIENT)) {
                assertSame(client, assertInstanceOf(HazelcastCacheManager.class, first).getHazelcastInstance());
                assertSame(other, assertInstanceOf(HazelcastCacheManager.class, second).getHazelcastInstance());
                var a = first.createCache("shared", new MutableConfiguration<String, String>());
                var b = second.createCache("shared", new MutableConfiguration<String, String>());
                a.put("key", "client");
                b.put("key", "member");
                assertEquals("client", a.get("key"));
                assertEquals("member", b.get("key"));
                assertEquals(members, Hazelcast.getAllHazelcastInstances());
                assertEquals(clients, Set.copyOf(HazelcastClient.getAllHazelcastClients()));
            }
            assertTrue(client.getLifecycleService().isRunning());
            assertTrue(other.getLifecycleService().isRunning());
            assertEquals(members, Hazelcast.getAllHazelcastInstances());
            assertEquals(clients, Set.copyOf(HazelcastClient.getAllHazelcastClients()));
        } finally {
            other.shutdown();
        }
    }

    @Test
    void compactRoundTripThroughMemberWithoutSerializer() {
        connect(true, Payload.class.getPackageName(), config -> {});
        var requests = client.<String, Payload>getMap("compact");
        var wire = member.<String, GenericRecord>getMap("compact");
        requests.set("key", new Payload("request"));
        var record = wire.get("key");
        assertEquals("request", record.getString("wireValue"));
        wire.set("key", record.newBuilder().setString("wireValue", "reply").build());
        assertEquals(new Payload("reply"), requests.get("key"));
    }

    @HzCompact(serializer = PayloadSerializer.class)
    record Payload(String value) {}

    static class PayloadSerializer implements CompactSerializer<Payload> {
        @Override public String getTypeName() { return "consumer-payload"; }
        @Override public Class<Payload> getCompactClass() { return Payload.class; }
        @Override public Payload read(CompactReader reader) { return new Payload(reader.readString("wireValue")); }
        @Override public void write(CompactWriter writer, Payload value) {
            writer.writeString("wireValue", value.value());
        }
    }

    private static final ClassScanner SCANNER = new ClassScanner() {
        @Override
        public Set<Class<?>> findAnnotated(String root, Class<? extends Annotation> annotation) {
            return Set.of(Payload.class);
        }

        @Override
        public <T> Set<Class<? extends T>> findSubTypes(String root, Class<T> type) {
            return Set.of();
        }
    };

    @Test
    void registrarRemovesOnlyItsOwnTopicListener() throws InterruptedException {
        connect(true, null, config -> {});
        var beans = new DefaultListableBeanFactory();
        var listener = new ProbeListener();
        beans.registerSingleton("probe", listener);
        var registrar = new HzListenersAutoRegistrar(client, beans);
        var publisher = member.<String>getTopic("events");
        var subscriber = client.<String>getTopic("events");
        var control = new LinkedBlockingQueue<String>();
        var id = subscriber.addMessageListener(message -> control.add(message.getMessageObject()));
        try {
            try {
                registrar.afterSingletonsInstantiated();
                publisher.publish("before");
                assertEquals("before", listener.received.poll(10, SECONDS));
                assertEquals("before", control.poll(10, SECONDS));
            } finally {
                registrar.destroy();
            }
            assertEquals(0, registrar.registrationCounts().get("topic"));
            publisher.publish("after");
            assertEquals("after", control.poll(10, SECONDS));
            assertNull(listener.received.poll(500, MILLISECONDS));
        } finally {
            subscriber.removeMessageListener(id);
        }
    }

    @HzTopicListener(topic = "events")
    static class ProbeListener implements MessageListener<String> {
        final LinkedBlockingQueue<String> received = new LinkedBlockingQueue<>();

        @Override
        public void onMessage(Message<String> message) {
            received.add(message.getMessageObject());
        }
    }
}
