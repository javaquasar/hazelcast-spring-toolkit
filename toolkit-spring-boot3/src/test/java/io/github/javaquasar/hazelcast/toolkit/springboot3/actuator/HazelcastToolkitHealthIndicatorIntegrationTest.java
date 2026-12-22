package io.github.javaquasar.hazelcast.toolkit.springboot3.actuator;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.NetworkConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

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
