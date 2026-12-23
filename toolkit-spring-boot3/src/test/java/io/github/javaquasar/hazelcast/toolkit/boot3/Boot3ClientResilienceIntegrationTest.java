package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.client.Client;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.config.Config;
import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent.LifecycleState;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.EntryAddedListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.spring.actuator.HazelcastToolkitDiagnostics;
import io.github.javaquasar.hazelcast.toolkit.springboot3.actuator.HazelcastToolkitHealthIndicator;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastHealthAutoConfiguration;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration;
import org.awaitility.core.ConditionFactory;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeout;

class Boot3ClientResilienceIntegrationTest {

    private static final String CACHE_MAP = "resilience-cache";
    private static final String EVENT_MAP = "resilience-events";
    private static final String KEY = "cached-key";

    @Test
    @Timeout(100)
    void survivesMemberLossThenRecoversReadinessListenerAndNearCacheAfterTotalOutage() {
        Set<HazelcastInstance> existingClients = Set.copyOf(HazelcastClient.getAllHazelcastClients());
        String clusterName = "boot3-resilience-" + UUID.randomUUID();
        HazelcastInstance survivor = startMember(clusterName, 0, 0);
        int survivorPort = portOf(survivor);
        try {
            HazelcastInstance departing = startMember(clusterName, 0, survivorPort);
            try {
                eventually("two loopback members join").untilAsserted(() ->
                        assertThat(survivor.getCluster().getMembers()).hasSize(2));
                contextRunner(clusterName, survivorPort, ReconnectMode.ASYNC)
                        .withPropertyValues(
                                "hazelcast.client.network.cluster-members[1]=" + address(portOf(departing)),
                                "hazelcast.toolkit.near-cache.enabled=true",
                                "hazelcast.toolkit.near-cache.maps." + CACHE_MAP + ".invalidate-on-change=true",
                                "hazelcast.toolkit.near-cache.maps." + CACHE_MAP + ".time-to-live-seconds=0",
                                "hazelcast.toolkit.near-cache.maps." + CACHE_MAP + ".max-idle-seconds=0")
                        .withBean(RecordingListener.class, RecordingListener::new)
                        .run(context -> {
                            assertThat(context).hasSingleBean(HazelcastInstance.class);
                            HazelcastInstance client = context.getBean(HazelcastInstance.class);
                            var readiness = context.getBean(HazelcastToolkitHealthIndicator.class);
                            var listener = context.getBean(RecordingListener.class);
                            List<LifecycleState> transitions = trackLifecycle(client);
                            eventually("initial readiness UP").untilAsserted(() -> assertUp(readiness, 2));
                            eventually("client connected to both members").untilAsserted(() -> {
                                for (var member : List.of(survivor, departing)) {
                                    assertThat(member.getClientService().getConnectedClients())
                                            .extracting(Client::getUuid).contains(client.getLocalEndpoint().getUuid());
                                }
                            });
                            assertThat(newClients(existingClients)).containsExactly(client);

                            departing.shutdown();
                            eventually("readiness stays UP with one member").untilAsserted(() -> assertUp(readiness, 1));
                            assertThat(transitions).isEmpty();
                            survivor.<String, String>getMap(CACHE_MAP).put(KEY, "old");
                            IMap<String, String> cachedMap = client.getMap(CACHE_MAP);
                            assertThat(cachedMap.get(KEY)).isEqualTo("old");
                            var stats = cachedMap.getLocalMapStats().getNearCacheStats();
                            assertThat(stats).isNotNull();
                            long hits = stats.getHits();
                            eventually("Near Cache warmed before outage").untilAsserted(() -> {
                                assertThat(cachedMap.get(KEY)).isEqualTo("old");
                                assertThat(stats.getHits()).isGreaterThan(hits);
                            });
                            assertThat(transitions).isEmpty();

                            long outageStarted = System.nanoTime();
                            survivor.shutdown();
                            eventually("client disconnected and readiness DOWN").untilAsserted(() -> {
                                assertDownWhileRunning(readiness);
                                assertThat(transitions).containsExactly(LifecycleState.CLIENT_DISCONNECTED);
                                assertThat(newClients(existingClients)).containsExactly(client);
                            });

                            try (var lateMonitor = new HazelcastToolkitDiagnostics(client, context.getBeanFactory(),
                                    context.getBean(HzToolkitProperties.class))) {
                                assertThat(lateMonitor.read()).containsEntry("status", "DOWN")
                                        .containsEntry("memberCount", -1);
                                HazelcastInstance replacement = startMember(clusterName, survivorPort, 0);
                                try {
                                    try {
                                        eventually("readiness UP after full outage").untilAsserted(() -> {
                                            assertUp(readiness, 1);
                                            assertThat(lateMonitor.read()).containsEntry("status", "UP")
                                                    .containsEntry("memberCount", 1);
                                            assertThat(transitions).containsExactly(
                                                    LifecycleState.CLIENT_DISCONNECTED, LifecycleState.CLIENT_CONNECTED);
                                        });
                                    } catch (ConditionTimeoutException timeout) {
                                        throw new AssertionError("Recovery failed after "
                                                + Duration.ofNanos(System.nanoTime() - outageStarted)
                                                + "; transitions: " + transitions, timeout);
                                    }
                                    Duration elapsed = Duration.ofNanos(System.nanoTime() - outageStarted);
                                    assertThat(newClients(existingClients)).containsExactly(client);
                                    assertThat(replacement.getClientService().getConnectedClients())
                                            .extracting(Client::getUuid).containsExactly(client.getLocalEndpoint().getUuid());
                                    // The replacement cluster is empty. Do not retry the first read or repair the cache.
                                    assertThat(cachedMap.get(KEY)).as("first read after recovery (%s)", elapsed).isNull();

                                    // Wait for asynchronous listener restoration using distinct probe events.
                                    IMap<String, String> events = replacement.getMap(EVENT_MAP);
                                    eventually("map listener re-registration after " + elapsed).until(() -> {
                                        events.put("probe-" + UUID.randomUUID(), "ready");
                                        return listener.probeReceived;
                                    });
                                    events.put("after-recovery", "new");
                                    eventually("one listener delivery after recovery (" + elapsed + ")")
                                            .during(Duration.ofSeconds(1)).untilAsserted(() ->
                                                    assertThat(listener.added).containsExactly("after-recovery=new"));
                                } finally {
                                    try {
                                        context.close();
                                    } finally {
                                        replacement.shutdown();
                                    }
                                }
                            }
                        });
                assertThat(newClients(existingClients)).isEmpty();
            } finally {
                departing.shutdown();
            }
        } finally {
            survivor.shutdown();
        }
    }

    @Test
    @Timeout(65)
    void closingBootContextStopsTheClientDuringReconnectRetries() {
        Set<HazelcastInstance> existingClients = Set.copyOf(HazelcastClient.getAllHazelcastClients());
        String clusterName = "boot3-retry-shutdown-" + UUID.randomUUID();
        HazelcastInstance member = startMember(clusterName, 0, 0);
        int port = portOf(member);
        try {
            contextRunner(clusterName, port, ReconnectMode.ON).run(context -> {
                assertThat(context).hasSingleBean(HazelcastInstance.class);
                HazelcastInstance client = context.getBean(HazelcastInstance.class);
                var readiness = context.getBean(HazelcastToolkitHealthIndicator.class);
                List<LifecycleState> transitions = trackLifecycle(client);
                eventually("initial readiness UP").untilAsserted(() -> assertUp(readiness, 1));
                member.shutdown();
                eventually("client remains in outage across retry intervals")
                        .during(Duration.ofSeconds(1)).untilAsserted(() -> {
                            assertDownWhileRunning(readiness);
                            assertThat(transitions).containsExactly(LifecycleState.CLIENT_DISCONNECTED);
                        });

                assertTimeout(Duration.ofSeconds(10), context::close);
                assertThat(client.getLifecycleService().isRunning()).isFalse();
                assertThat(newClients(existingClients)).isEmpty();
                assertThat(transitions).containsExactly(LifecycleState.CLIENT_DISCONNECTED,
                        LifecycleState.SHUTTING_DOWN, LifecycleState.SHUTDOWN);

                HazelcastInstance replacement = startMember(clusterName, port, 0);
                try {
                    eventually("closed context does not reconnect").during(Duration.ofSeconds(1)).untilAsserted(() -> {
                        assertThat(replacement.getClientService().getConnectedClients()).isEmpty();
                        assertThat(newClients(existingClients)).isEmpty();
                    });
                } finally {
                    replacement.shutdown();
                }
            });
        } finally {
            member.shutdown();
        }
    }

    @Test
    @Timeout(60)
    void reconnectBudgetExhaustionStopsClientWithoutClosingContext() {
        Set<HazelcastInstance> existingClients = Set.copyOf(HazelcastClient.getAllHazelcastClients());
        String clusterName = "boot3-retry-exhaustion-" + UUID.randomUUID();
        HazelcastInstance member = startMember(clusterName, 0, 0);
        try {
            contextRunner(clusterName, portOf(member), ReconnectMode.ASYNC, 2_000).run(context -> {
                var client = context.getBean(HazelcastInstance.class);
                var readiness = context.getBean(HazelcastToolkitHealthIndicator.class);
                var transitions = trackLifecycle(client);
                eventually("client ready before outage").untilAsserted(() -> assertUp(readiness, 1));
                member.shutdown();
                eventually("client stops after exhausting retry budget").untilAsserted(() -> {
                    assertThat(transitions).containsExactly(LifecycleState.CLIENT_DISCONNECTED,
                            LifecycleState.SHUTTING_DOWN, LifecycleState.SHUTDOWN);
                    assertThat(client.getLifecycleService().isRunning()).isFalse();
                    assertThat(readiness.health().getStatus()).isEqualTo(Status.DOWN);
                    assertThat(newClients(existingClients)).isEmpty();
                });
            });
        } finally {
            member.shutdown();
        }
    }

    private static ApplicationContextRunner contextRunner(String clusterName, int port, ReconnectMode mode) {
        return contextRunner(clusterName, port, mode, 45_000);
    }

    private static ApplicationContextRunner contextRunner(String clusterName, int port, ReconnectMode mode,
                                                         long timeoutMillis) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class, HazelcastHealthAutoConfiguration.class))
                .withPropertyValues(
                        "hazelcast.client.cluster-name=" + clusterName,
                        "hazelcast.client.instance-name=" + clusterName,
                        "hazelcast.client.network.cluster-members[0]=" + address(port),
                        "hazelcast.toolkit.health.enabled=true",
                        "hazelcast.toolkit.health.require-data-member=true",
                        "hazelcast.toolkit.client.reconnect-mode=" + mode,
                        "hazelcast.toolkit.client.retry.cluster-connect-timeout-millis=" + timeoutMillis,
                        "hazelcast.toolkit.client.retry.initial-backoff-millis=100",
                        "hazelcast.toolkit.client.retry.max-backoff-millis=250",
                        "hazelcast.toolkit.client.retry.multiplier=1.5",
                        "hazelcast.toolkit.client.retry.jitter=0")
                .withBean(HazelcastClientConfigCustomizer.class, () -> config -> {
                    var strategy = config.getConnectionStrategyConfig();
                    var retry = strategy.getConnectionRetryConfig();
                    assertThat(strategy.getReconnectMode()).isEqualTo(mode);
                    assertThat(retry.getClusterConnectTimeoutMillis()).isEqualTo(timeoutMillis);
                    assertThat(retry.getInitialBackoffMillis()).isEqualTo(100);
                    assertThat(retry.getMaxBackoffMillis()).isEqualTo(250);
                    assertThat(retry.getMultiplier()).isEqualTo(1.5);
                    assertThat(retry.getJitter()).isZero();
                    config.setProperty("hazelcast.client.invocation.timeout.seconds", "5");
                    config.getNetworkConfig().setConnectionTimeout(1_000);
                });
    }

    private static void assertUp(HazelcastToolkitHealthIndicator readiness, int members) {
        var health = readiness.health();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("lifecycleRunning", true)
                .containsEntry("connected", true).containsEntry("dataMemberCount", members);
    }

    private static void assertDownWhileRunning(HazelcastToolkitHealthIndicator readiness) {
        var health = readiness.health();
        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("lifecycleRunning", true)
                .containsEntry("connected", false).containsEntry("reason", "CLIENT_DISCONNECTED");
    }

    private static List<LifecycleState> trackLifecycle(HazelcastInstance client) {
        List<LifecycleState> transitions = new CopyOnWriteArrayList<>();
        client.getLifecycleService().addLifecycleListener(event -> {
            switch (event.getState()) {
                case CLIENT_DISCONNECTED, CLIENT_CONNECTED, SHUTTING_DOWN, SHUTDOWN ->
                        transitions.add(event.getState());
                default -> { }
            }
        });
        return transitions;
    }

    private static List<HazelcastInstance> newClients(Set<HazelcastInstance> existingClients) {
        return HazelcastClient.getAllHazelcastClients().stream()
                .filter(client -> !existingClients.contains(client)).toList();
    }

    private static HazelcastInstance startMember(String clusterName, int port, int seedPort) {
        Config config = new Config().setClusterName(clusterName);
        config.setProperty("hazelcast.shutdownhook.enabled", "false");
        config.setProperty("hazelcast.graceful.shutdown.max.wait", "3");
        config.setProperty("hazelcast.wait.seconds.before.join", "0");
        config.setProperty("hazelcast.map.invalidation.batch.enabled", "false");
        var network = config.getNetworkConfig().setPort(port).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(true);
        if (seedPort != 0) {
            join.getTcpIpConfig().addMember(address(seedPort));
        }
        return Hazelcast.newHazelcastInstance(config);
    }

    private static int portOf(HazelcastInstance member) {
        return member.getCluster().getLocalMember().getAddress().getPort();
    }

    private static String address(int port) {
        return "127.0.0.1:" + port;
    }

    private static ConditionFactory eventually(String alias) {
        return await(alias).pollInterval(Duration.ofMillis(100)).atMost(Duration.ofSeconds(20));
    }

    @HzIMapListener(map = EVENT_MAP)
    static class RecordingListener implements EntryAddedListener<String, String> {
        private final List<String> added = new CopyOnWriteArrayList<>();
        private volatile boolean probeReceived;

        @Override
        public void entryAdded(EntryEvent<String, String> event) {
            if (event.getKey().startsWith("probe-")) {
                probeReceived = true;
            } else {
                added.add(event.getKey() + "=" + event.getValue());
            }
        }
    }
}
