package io.github.javaquasar.hazelcast.toolkit.consumer;

import com.hazelcast.client.Client;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig;
import com.hazelcast.config.Config;
import com.hazelcast.config.InvalidConfigurationException;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HibernateL2MetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.spring.actuator.HazelcastHealthSnapshot;
import io.github.javaquasar.hazelcast.toolkit.spring.actuator.HazelcastToolkitDiagnostics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(75)
class RuntimeRecoveryCompatibilityTest {
    @BeforeAll
    static void reportRun() {
        System.out.println("RUNTIME_RECOVERY_RUN=" + System.getProperty("runtime.recovery.run"));
    }

    private static void local(Config config, int port) {
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        var network = config.getNetworkConfig().setPort(port).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
    }

    private static HazelcastInstance start(String name, int port) {
        var config = new Config().setInstanceName(name).setClusterName(name);
        local(config, port);
        return Hazelcast.newHazelcastInstance(config);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(excludeName = {
            "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "org.springframework.boot.autoconfigure.hazelcast.HazelcastAutoConfiguration",
            "org.springframework.boot.hazelcast.autoconfigure.HazelcastAutoConfiguration"
    })
    static class Application {}

    @Test
    void managedMemberRejectsAnExistingOwner() {
        String name = "owner-" + UUID.randomUUID();
        var owner = start(name, 0);
        try {
            owner.getMap("orders").put("sentinel", "original");
            try (var context = new AnnotationConfigApplicationContext()) {
                context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("ownership", Map.of(
                        "hazelcast.toolkit.instance.mode", "member",
                        "hazelcast.toolkit.member.instance-name", name,
                        "hazelcast.toolkit.cluster-name", "other-" + name)));
                context.registerBean(HazelcastMemberConfigCustomizer.class, () -> config -> {
                    assertEquals("other-" + name, config.getClusterName());
                    local(config, 0);
                });
                context.register(Application.class);
                var error = assertThrows(BeanCreationException.class, context::refresh);
                var collision = assertInstanceOf(InvalidConfigurationException.class, error.getMostSpecificCause());
                assertTrue(collision.getMessage().contains(name), collision::getMessage);
            }
            assertSame(owner, Hazelcast.getHazelcastInstanceByName(name));
            assertTrue(owner.getLifecycleService().isRunning());
            assertEquals("original", owner.getMap("orders").get("sentinel"));
        } finally {
            owner.shutdown();
        }
    }

    @Test
    void lateHealthTracksDisconnectAndRecovery() throws Exception {
        String name = "health-" + UUID.randomUUID();
        var server = start(name, 0);
        try {
            int port = server.getCluster().getLocalMember().getAddress().getPort();
            var config = new ClientConfig().setClusterName(name);
            config.getNetworkConfig().addAddress("127.0.0.1:" + port).setConnectionTimeout(1000);
            config.getConnectionStrategyConfig().setReconnectMode(ClientConnectionStrategyConfig.ReconnectMode.ASYNC)
                    .getConnectionRetryConfig().setClusterConnectTimeoutMillis(40000).setMaxBackoffMillis(1000);
            var client = HazelcastClient.newHazelcastClient(config);
            try {
                var disconnected = new CountDownLatch(1);
                var lifecycle = client.getLifecycleService();
                lifecycle.addLifecycleListener(event -> {
                    if (event.getState() == LifecycleEvent.LifecycleState.CLIENT_DISCONNECTED) disconnected.countDown();
                });
                server.shutdown();
                assertTrue(disconnected.await(15, SECONDS));
                await(() -> ((Client) client.getLocalEndpoint()).getSocketAddress() == null, 5);
                assertEquals(1, client.getCluster().getMembers().size(), "Expected retained membership");
                try (var health = new HazelcastHealthSnapshot.Monitor(client);
                     var diagnostics = new HazelcastToolkitDiagnostics(client, null, new HzToolkitProperties())) {
                    var down = health.capture(true);
                    assertFalse(down.up());
                    assertEquals(false, down.details().get("connected"));
                    assertEquals("CLIENT_DISCONNECTED", down.details().get("reason"));
                    assertEquals("DOWN", diagnostics.read().get("status"));
                    server = start(name, port);
                    await(() -> health.capture(true).up() && "UP".equals(diagnostics.read().get("status")), 25);
                }
            } finally {
                client.shutdown();
            }
        } finally {
            server.shutdown();
        }
    }

    private static void await(BooleanSupplier condition, int seconds) throws InterruptedException {
        long start = System.nanoTime();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() - start < SECONDS.toNanos(seconds), "Client state did not converge");
            Thread.sleep(50);
        }
    }

    @Test
    void failedHibernateBindCanBeRetried() {
        var source = new StatisticsSource();
        var binder = new HibernateL2MetricsBinder(source, new HzToolkitProperties());
        var registry = new SimpleMeterRegistry();
        try {
            assertThrows(IllegalStateException.class, () -> binder.bindTo(registry));
            binder.bindTo(registry);
            binder.bindTo(registry);
            assertEquals(2, source.attempts);
            assertEquals(7, registry.getMeters().size());
            var hits = registry.get("hazelcast.toolkit.hibernate.l2.hit.count").functionCounter();
            assertEquals(0, hits.count());
            source.hits = 7;
            assertEquals(7, hits.count());
        } finally {
            registry.close();
        }
    }

    public static final class StatisticsSource {
        private int attempts;
        private long hits;

        public <T> T unwrap(Class<T> type) {
            assertEquals(SessionFactory.class, type);
            if (++attempts == 1) throw new IllegalStateException("Transient failure");
            var statistics = Proxy.newProxyInstance(Statistics.class.getClassLoader(), new Class<?>[]{Statistics.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getSecondLevelCacheHitCount" -> hits;
                        case "isStatisticsEnabled" -> true;
                        default -> 0L;
                    });
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
                assertEquals("getStatistics", method.getName());
                return statistics;
            }));
        }
    }
}
