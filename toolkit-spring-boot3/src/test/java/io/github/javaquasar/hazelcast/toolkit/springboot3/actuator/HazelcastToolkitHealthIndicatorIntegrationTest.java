package io.github.javaquasar.hazelcast.toolkit.springboot3.actuator;

import com.hazelcast.client.Client;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.NetworkConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent.LifecycleState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeout;

class HazelcastToolkitHealthIndicatorIntegrationTest {

    @Test
    @Timeout(75)
    void runningClientReportsDisconnectAndRecoversOnTheSameIndicator() {
        String name = "health-client-" + UUID.randomUUID();
        HazelcastInstance server = startMember(name, false, 0);
        try {
            int port = server.getCluster().getLocalMember().getAddress().getPort();
            ClientConfig config = new ClientConfig().setClusterName(name);
            config.getNetworkConfig().addAddress("127.0.0.1:" + port).setConnectionTimeout(1000);
            config.getConnectionStrategyConfig().getConnectionRetryConfig()
                    .setClusterConnectTimeoutMillis(30000).setMaxBackoffMillis(1000);
            HazelcastInstance client = HazelcastClient.newHazelcastClient(config);
            try (var indicator = new HazelcastToolkitHealthIndicator(client, true)) {
                assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
                server.shutdown();
                await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                    Health down = org.junit.jupiter.api.Assertions.assertTimeout(
                            Duration.ofSeconds(1), indicator::health);
                    assertThat(down.getStatus()).isEqualTo(Status.DOWN);
                    assertThat(down.getDetails()).containsEntry("lifecycleRunning", true)
                            .containsEntry("connected", false).containsEntry("reason", "CLIENT_DISCONNECTED");
                });
                server = startMember(name, false, 0, port);
                await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                    Health up = indicator.health();
                    assertThat(up.getStatus()).isEqualTo(Status.UP);
                    assertThat(up.getDetails()).containsEntry("connected", true)
                            .containsEntry("dataMemberCount", 1).doesNotContainKey("reason");
                });
            } finally {
                client.shutdown();
            }
        } finally {
            server.shutdown();
        }
    }

    @Test
    @Timeout(75)
    void indicatorInstalledAfterDisconnectRecoversOnTheSameClient() throws InterruptedException {
        String name = "health-late-client-" + UUID.randomUUID();
        HazelcastInstance server = startMember(name, false, 0);
        try {
            int port = server.getCluster().getLocalMember().getAddress().getPort();
            ClientConfig config = new ClientConfig().setClusterName(name);
            config.getNetworkConfig().addAddress("127.0.0.1:" + port).setConnectionTimeout(1000);
            config.getConnectionStrategyConfig().setReconnectMode(ReconnectMode.ASYNC)
                    .getConnectionRetryConfig().setClusterConnectTimeoutMillis(30000).setMaxBackoffMillis(1000);
            HazelcastInstance client = HazelcastClient.newHazelcastClient(config);
            try (var early = new HazelcastToolkitHealthIndicator(client, true)) {
                assertThat(early.health().getStatus()).isEqualTo(Status.UP);
                var disconnected = new CountDownLatch(1);
                var lifecycle = client.getLifecycleService();
                UUID listener = lifecycle.addLifecycleListener(event -> {
                    if (event.getState() == LifecycleState.CLIENT_DISCONNECTED) {
                        disconnected.countDown();
                    }
                });
                try {
                    assertThat(((Client) client.getLocalEndpoint()).getSocketAddress()).isNotNull();
                    server.shutdown();
                    assertThat(disconnected.await(15, TimeUnit.SECONDS)).isTrue();
                    await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                            assertThat(((Client) client.getLocalEndpoint()).getSocketAddress()).isNull());
                    assertThat(client.getCluster().getMembers()).hasSize(1);
                    await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertDisconnected(early));

                    try (var late = new HazelcastToolkitHealthIndicator(client, true)) {
                        assertDisconnected(late);
                        server = startMember(name, false, 0, port);
                        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                            assertConnected(early);
                            assertConnected(late);
                        });
                    }
                } finally {
                    lifecycle.removeLifecycleListener(listener);
                }
            } finally {
                client.shutdown();
            }
        } finally {
            server.shutdown();
        }
    }

    @Test
    @Timeout(60)
    void strictReadinessTracksDataMemberJoiningAndLeaving() {
        String clusterName = "health-" + UUID.randomUUID();
        HazelcastInstance lite = startMember(clusterName, true, 0);
        try {
            HazelcastToolkitHealthIndicator indicator = new HazelcastToolkitHealthIndicator(lite, true);
            assertLiteOnly(indicator.health());

            int port = lite.getCluster().getLocalMember().getAddress().getPort();
            HazelcastInstance data = startMember(clusterName, false, port);
            try {
                await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                    Health health = indicator.health();
                    assertThat(health.getStatus()).isEqualTo(Status.UP);
                    assertThat(health.getDetails()).containsEntry("memberCount", 2)
                            .containsEntry("dataMemberCount", 1).containsEntry("liteMemberCount", 1)
                            .containsEntry("liteMember", true).doesNotContainKey("reason");
                });
            } finally {
                data.shutdown();
            }
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertLiteOnly(indicator.health()));
        } finally {
            lite.shutdown();
        }
    }

    private static void assertDisconnected(HazelcastToolkitHealthIndicator indicator) {
        Health down = assertTimeout(Duration.ofSeconds(1), indicator::health);
        assertThat(down.getStatus()).isEqualTo(Status.DOWN);
        assertThat(down.getDetails()).containsEntry("lifecycleRunning", true)
                .containsEntry("connected", false).containsEntry("reason", "CLIENT_DISCONNECTED")
                .containsEntry("memberCount", -1);
    }

    private static void assertConnected(HazelcastToolkitHealthIndicator indicator) {
        Health up = indicator.health();
        assertThat(up.getStatus()).isEqualTo(Status.UP);
        assertThat(up.getDetails()).containsEntry("connected", true)
                .containsEntry("dataMemberCount", 1).doesNotContainKey("reason");
    }

    private static void assertLiteOnly(Health health) {
        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("reason", "NO_DATA_MEMBERS")
                .containsEntry("memberCount", 1).containsEntry("dataMemberCount", 0)
                .containsEntry("liteMemberCount", 1).containsEntry("liteMember", true);
    }

    private static HazelcastInstance startMember(String clusterName, boolean lite, int seedPort) {
        return startMember(clusterName, lite, seedPort, 0);
    }

    private static HazelcastInstance startMember(String clusterName, boolean lite, int seedPort, int port) {
        Config config = new Config().setClusterName(clusterName).setLiteMember(lite);
        config.setProperty("hazelcast.shutdownhook.enabled", "false");
        config.setProperty("hazelcast.graceful.shutdown.max.wait", "3");
        config.setProperty("hazelcast.wait.seconds.before.join", "0");
        NetworkConfig network = config.getNetworkConfig().setPort(port).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        JoinConfig join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(true);
        if (seedPort != 0) {
            join.getTcpIpConfig().addMember("127.0.0.1:" + seedPort);
        }
        return Hazelcast.newHazelcastInstance(config);
    }
}
