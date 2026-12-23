package io.github.javaquasar.hazelcast.toolkit.test;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.RoutingMode;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HazelcastTestClusterTest {

    @Test
    @Timeout(30)
    void embeddedSocketDoesNotReserveOtherLocalAddresses() throws Exception {
        InetAddress local = InetAddress.getLocalHost();
        try (var cluster = HazelcastTestCluster.embedded();
             var socket = new ServerSocket()) {
            int port = Integer.parseInt(cluster.address().split(":")[1]);
            if (!local.getHostAddress().equals("127.0.0.1")) {
                socket.bind(new java.net.InetSocketAddress(local, port));
                assertTrue(socket.isBound());
            }
            assertEquals("false", Hazelcast.getHazelcastInstanceByName(cluster.clusterName())
                    .getConfig().getProperty("hazelcast.socket.server.bind.any"));
        }
    }

    @Test
    @Timeout(45)
    void embeddedClustersAreIsolatedAndCloseIndependently() {
        try (var first = HazelcastTestCluster.embedded();
             var second = HazelcastTestCluster.embedded()) {
            assertNotEquals(first.clusterName(), second.clusterName());
            assertNotEquals(first.address(), second.address());
            assertTrue(first.address().matches("127\\.0\\.0\\.1:[1-9]\\d*"));
            assertTrue(second.address().matches("127\\.0\\.0\\.1:[1-9]\\d*"));

            var registered = new LinkedHashMap<String, Object>();
            first.registerProperties((key, supplier) -> registered.put(key, supplier.get()));
            assertEquals(Map.of(
                    "hazelcast.toolkit.cluster-name", first.clusterName(),
                    "hazelcast.toolkit.client.base-name", first.clusterName() + "-client",
                    "hazelcast.toolkit.network.seed-members", first.address(),
                    "hazelcast.toolkit.instance.mode", "client"), first.properties());
            assertEquals(first.properties(), registered);
            assertThrows(UnsupportedOperationException.class, () -> first.properties().clear());

            var firstClient = connect(first);
            try {
                var secondClient = connect(second);
                try {
                    firstClient.<String, String>getMap("isolated").put("key", "first");
                    assertNull(secondClient.getMap("isolated").get("key"));
                    secondClient.<String, String>getMap("isolated").put("key", "second");
                    assertEquals(1, firstClient.getCluster().getMembers().size());
                    assertEquals(1, secondClient.getCluster().getMembers().size());
                    firstClient.shutdown();

                    first.close();
                    first.close();
                    assertNull(Hazelcast.getHazelcastInstanceByName(first.clusterName()));
                    assertEquals("second", secondClient.getMap("isolated").get("key"));
                } finally {
                    secondClient.shutdown();
                }
            } finally {
                firstClient.shutdown();
            }
        }
    }

    @Test
    @Timeout(10)
    void failedStartupCleansUpAndPreservesTheOriginalFailure() {
        var startupFailure = new IllegalStateException("startup failed");
        var cleanupFailure = new IllegalStateException("cleanup failed");
        var attempts = new AtomicInteger();

        assertSame(startupFailure, assertThrows(IllegalStateException.class, () ->
                HazelcastTestCluster.start("test", false, () -> {
                    throw startupFailure;
                }, () -> {
                    attempts.incrementAndGet();
                    throw cleanupFailure;
                })));
        assertEquals(1, attempts.get());
        assertArrayEquals(new Throwable[]{cleanupFailure}, startupFailure.getSuppressed());
    }

    @Test
    @Timeout(15)
    void blockedCleanupDoesNotHideStartupFailureOrHoldTheCaller() throws InterruptedException {
        var startupFailure = new IllegalStateException("startup failed");
        var cleanupStarted = new CountDownLatch(1);
        var releaseCleanup = new CountDownLatch(1);
        var cleanupFinished = new CountDownLatch(1);

        try {
            assertSame(startupFailure, assertThrows(IllegalStateException.class, () ->
                    HazelcastTestCluster.start("test", false, () -> {
                        throw startupFailure;
                    }, () -> {
                        cleanupStarted.countDown();
                        try {
                            releaseCleanup.await();
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        } finally {
                            cleanupFinished.countDown();
                        }
                    })));
            assertEquals(0, cleanupStarted.getCount());
            assertEquals(1, startupFailure.getSuppressed().length);
            assertTrue(startupFailure.getSuppressed()[0] instanceof java.util.concurrent.TimeoutException);
        } finally {
            releaseCleanup.countDown();
        }
        assertTrue(cleanupFinished.await(2, SECONDS));
    }

    @Test
    @Timeout(120)
    @EnabledIfEnvironmentVariable(named = "HZ_TOOLKIT_TEST_IMAGE", matches = ".*\\S.*")
    void containerUsesMappedAddressAndSingleMemberRouting() {
        try (var cluster = HazelcastTestCluster.container(System.getenv("HZ_TOOLKIT_TEST_IMAGE"))) {
            assertEquals("false", cluster.properties().get("hazelcast.client.network.smart-routing"));
            assertEquals(cluster.address(), cluster.properties().get("hazelcast.toolkit.network.seed-members"));
            var client = connect(cluster);
            try {
                assertEquals(1, client.getCluster().getMembers().size());
                client.<String, String>getMap("container").put("key", "value");
                assertEquals("value", client.getMap("container").get("key"));
            } finally {
                client.shutdown();
            }
        }
    }

    private static HazelcastInstance connect(HazelcastTestCluster cluster) {
        var config = new ClientConfig().setClusterName(cluster.clusterName());
        var network = config.getNetworkConfig().addAddress(cluster.address());
        if ("false".equals(cluster.properties().get("hazelcast.client.network.smart-routing"))) {
            network.getClusterRoutingConfig().setRoutingMode(RoutingMode.SINGLE_MEMBER);
        }
        config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
        config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
        return HazelcastClient.newHazelcastClient(config);
    }
}
