package io.github.javaquasar.hazelcast.toolkit.consumer;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.EvictionPolicy;
import com.hazelcast.config.MaxSizePolicy;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.EntryEvictedListener;
import com.hazelcast.map.listener.EntryExpiredListener;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberConfigCustomizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class MemberMapCompatibilityTest {
    private static final String MANAGED_MAP = "orders.eu";
    private static final String CONTROL_MAP = "unlimited";
    private static final int TTL_SECONDS = 3;
    private static final int IDLE_SECONDS = 4;
    private static final int PARTITION_COUNT = 271;
    private static final int CAPACITY_PARTITION = 0;
    private static final int CAPACITY_ENTRIES = 32;
    private static final int KEY_SEARCH_LIMIT = 100_000;
    private static final int POLL_MILLIS = 100;

    @TempDir
    Path tempDir;

    @Test
    void ttlExpiresDespiteReads() throws Exception {
        withMember(TTL_SECONDS, 0, EvictionPolicy.NONE, (member, client) -> {
            var limited = maps(member, client, MANAGED_MAP);
            var control = maps(member, client, CONTROL_MAP);
            var partitioned = maps(member, client, MANAGED_MAP + "@eu");
            assertEquals(TTL_SECONDS, member.getConfig().findMapConfig(MANAGED_MAP + "@eu").getTimeToLiveSeconds());
            var events = new LinkedBlockingQueue<Integer>();
            var listener = limited.member().addEntryListener(
                    (EntryExpiredListener<Integer, Integer>) event -> events.add(event.getKey()), false);
            try {
                assertNull(control.client().put(1, 200));
                control.assertValue(1, 200);
                assertNull(partitioned.client().put(1, 300));
                partitioned.assertValue(1, 300);
                assertNull(limited.member().put(1, 100));
                limited.assertValue(1, 100);

                long deadline = deadlineAfterSeconds(15);
                Integer expired;
                do {
                    limited.member().get(1);
                    limited.client().get(1);
                    expired = events.poll(POLL_MILLIS, MILLISECONDS);
                } while (expired == null && System.nanoTime() < deadline);

                assertEquals(1, expired, "Expected the repeatedly read key to expire by TTL");
                limited.awaitAbsent(1);
                partitioned.awaitAbsent(1);
                control.assertValue(1, 200);
            } finally {
                limited.member().removeEntryListener(listener);
            }
        });
    }

    @Test
    void maxIdleExpiresOnlyInactiveKey() throws Exception {
        withMember(0, IDLE_SECONDS, EvictionPolicy.NONE, (member, client) -> {
            var limited = maps(member, client, MANAGED_MAP);
            var events = new LinkedBlockingQueue<Integer>();
            var listener = limited.member().addEntryListener(
                    (EntryExpiredListener<Integer, Integer>) event -> events.add(event.getKey()), false);
            try {
                int activeKey = 1;
                int idleKey = 2;
                assertNull(limited.member().put(activeKey, 100));
                assertNull(limited.client().put(idleKey, 200));
                limited.assertValue(activeKey, 100);
                limited.assertValue(idleKey, 200);

                // After the initial read, only touch the active key until the idle event arrives.
                long keepActiveThrough = deadlineAfterSeconds(IDLE_SECONDS) + MILLISECONDS.toNanos(250);
                long deadline = deadlineAfterSeconds(15);
                var expired = new ArrayList<Integer>();
                do {
                    limited.assertValue(activeKey, 100);
                    Integer key = events.poll(POLL_MILLIS, MILLISECONDS);
                    if (key != null) {
                        assertEquals(idleKey, key, "Only the inactive key may expire");
                        expired.add(key);
                    }
                } while ((expired.isEmpty() || System.nanoTime() < keepActiveThrough)
                        && System.nanoTime() < deadline);

                assertEquals(List.of(idleKey), expired, "Expected the inactive key to expire without polling it");
                limited.awaitAbsent(idleKey);
                limited.assertValue(activeKey, 100);
            } finally {
                limited.member().removeEntryListener(listener);
            }
        });
    }

    @Test
    void lruEvictsInsertedKey() throws Exception {
        assertCapacityEviction(EvictionPolicy.LRU);
    }

    @Test
    void lfuEvictsInsertedKey() throws Exception {
        assertCapacityEviction(EvictionPolicy.LFU);
    }

    private void assertCapacityEviction(EvictionPolicy policy) throws Exception {
        withMember(0, 0, policy, (member, client) -> {
            var keys = capacityEntries(member);
            var limited = maps(member, client, MANAGED_MAP);
            var control = maps(member, client, CONTROL_MAP);
            var events = new LinkedBlockingQueue<Integer>();
            var listener = limited.member().addEntryListener(
                    (EntryEvictedListener<Integer, Integer>) event -> events.add(event.getKey()), false);
            try {
                for (int key : keys.keySet()) {
                    assertNull(control.client().put(key, key));
                }
                int first = keys.keySet().iterator().next();
                control.assertValue(first, first);
                assertNull(limited.member().put(first, first));
                limited.assertValue(first, first);
                for (int key : keys.keySet()) {
                    if (key != first) {
                        assertNull(limited.client().put(key, key));
                    }
                }

                Integer victim = events.poll(10, SECONDS);
                var memberEntries = limited.member().getAll(keys.keySet());
                var clientEntries = limited.client().getAll(keys.keySet());
                var controlMemberEntries = control.member().getAll(keys.keySet());
                var controlClientEntries = control.client().getAll(keys.keySet());
                var observed = new ArrayList<Integer>();
                if (victim != null) {
                    observed.add(victim);
                }
                events.drainTo(observed);
                String evidence = "%s partition=%d inserted=%d events=%s retained member/client=%d/%d control=%d/%d"
                        .formatted(policy, CAPACITY_PARTITION, keys.size(), observed,
                                memberEntries.size(), clientEntries.size(),
                                controlMemberEntries.size(), controlClientEntries.size());
                assertTrue(victim != null && keys.containsKey(victim), evidence);
                assertFalse(memberEntries.containsKey(victim), evidence);
                assertFalse(clientEntries.containsKey(victim), evidence);
                assertEquals(keys, controlMemberEntries, evidence);
                assertEquals(keys, controlClientEntries, evidence);
            } finally {
                limited.member().removeEntryListener(listener);
            }
        });
    }

    private static Map<Integer, Integer> capacityEntries(HazelcastInstance member) {
        var partitions = member.getPartitionService();
        assertEquals(PARTITION_COUNT, partitions.getPartitions().size());
        var entries = new LinkedHashMap<Integer, Integer>();
        for (int key = 0; key < KEY_SEARCH_LIMIT && entries.size() < CAPACITY_ENTRIES; key++) {
            if (partitions.getPartition(key).getPartitionId() == CAPACITY_PARTITION) {
                entries.put(key, key);
            }
        }
        assertEquals(CAPACITY_ENTRIES, entries.size(),
                "Keys found for partition " + CAPACITY_PARTITION + " in " + KEY_SEARCH_LIMIT + " candidates");
        return entries;
    }

    private void withMember(int ttl, int maxIdle, EvictionPolicy policy, Scenario scenario) throws Exception {
        String instanceName = "consumer-maps-" + UUID.randomUUID();
        Path yaml = Files.writeString(tempDir.resolve("member-maps.yaml"), fixtureYaml(instanceName, ttl, maxIdle, policy));
        var boot = new SpringApplication(MemberApplication.class);
        boot.setWebApplicationType(WebApplicationType.NONE);
        boot.setBannerMode(Banner.Mode.OFF);
        boot.setRegisterShutdownHook(false);
        boot.setDefaultProperties(Map.of("spring.data.jpa.repositories.enabled", "false"));
        try (var context = boot.run("--spring.config.location=" + yaml.toUri())) {
            var member = context.getBean(HazelcastInstance.class);
            assertEquals(instanceName, member.getName());
            assertEquals(instanceName, member.getConfig().getClusterName());
            assertEquals(1, member.getCluster().getMembers().size());
            var local = member.getCluster().getLocalMember();
            assertTrue(local.getAddress().getInetAddress().isLoopbackAddress());
            assertFalse(local.isLiteMember());
            assertMapConfig(member, MANAGED_MAP, ttl, maxIdle, policy);
            assertMapConfig(member, CONTROL_MAP, 0, 0, EvictionPolicy.NONE);

            var clientConfig = new ClientConfig().setClusterName(instanceName);
            clientConfig.setInstanceName(instanceName + "-client");
            var network = clientConfig.getNetworkConfig();
            network.addAddress("127.0.0.1:" + local.getAddress().getPort());
            network.getAutoDetectionConfig().setEnabled(false);
            clientConfig.getConnectionStrategyConfig().getConnectionRetryConfig()
                    .setClusterConnectTimeoutMillis(10_000);
            clientConfig.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
            assertTrue(clientConfig.getNearCacheConfigMap().isEmpty());
            var client = HazelcastClient.newHazelcastClient(clientConfig);
            try {
                scenario.run(member, client);
            } finally {
                client.shutdown();
            }
        }
    }

    private static String fixtureYaml(String instanceName, int ttl, int maxIdle, EvictionPolicy policy) {
        String yaml = """
                hazelcast:
                  toolkit:
                    instance:
                      mode: MEMBER
                    member:
                      instance-name: %s
                      cluster-name: %s
                      network:
                        port: 0
                        port-auto-increment: false
                        join:
                          auto-detection-enabled: false
                          multicast-enabled: false
                      maps:
                        - name: %s
                          time-to-live-seconds: %d
                          max-idle-seconds: %d
                """.formatted(instanceName, instanceName, MANAGED_MAP, ttl, maxIdle);
        if (policy != EvictionPolicy.NONE) {
            yaml += """
                    eviction:
                      size: %d
                      policy: %s
                    """.formatted(PARTITION_COUNT, policy).indent(10);
        }
        return yaml;
    }

    private static void assertMapConfig(HazelcastInstance member, String name, int ttl, int maxIdle,
                                        EvictionPolicy policy) {
        var actual = member.getConfig().findMapConfig(name);
        assertEquals(ttl, actual.getTimeToLiveSeconds(), name + " TTL");
        assertEquals(maxIdle, actual.getMaxIdleSeconds(), name + " max idle");
        var eviction = actual.getEvictionConfig();
        assertEquals(policy, eviction.getEvictionPolicy(), name + " eviction policy");
        if (policy != EvictionPolicy.NONE) {
            assertEquals(MaxSizePolicy.PER_NODE, eviction.getMaxSizePolicy(), name + " max size policy");
            assertEquals(PARTITION_COUNT, eviction.getSize(), name + " eviction size");
        }
    }

    private static MapPaths maps(HazelcastInstance member, HazelcastInstance client, String name) {
        return new MapPaths(member.getMap(name), client.getMap(name));
    }

    private static long deadlineAfterSeconds(int seconds) {
        return System.nanoTime() + SECONDS.toNanos(seconds);
    }

    private record MapPaths(IMap<Integer, Integer> member, IMap<Integer, Integer> client) {
        void assertValue(int key, int value) {
            assertEquals(value, member.get(key), member.getName() + " member key " + key);
            assertEquals(value, client.get(key), client.getName() + " client key " + key);
        }

        void awaitAbsent(int key) throws InterruptedException {
            long deadline = deadlineAfterSeconds(5);
            Integer memberValue;
            Integer clientValue;
            do {
                memberValue = member.get(key);
                clientValue = client.get(key);
                if (memberValue == null && clientValue == null) {
                    return;
                }
                MILLISECONDS.sleep(POLL_MILLIS);
            } while (System.nanoTime() < deadline);
            assertNull(memberValue, member.getName() + " member key " + key);
            assertNull(clientValue, client.getName() + " client key " + key);
        }
    }

    @FunctionalInterface
    private interface Scenario {
        void run(HazelcastInstance member, HazelcastInstance client) throws Exception;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(excludeName = {
            "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration",
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"
    })
    static class MemberApplication {
        @Bean
        HazelcastMemberConfigCustomizer loopbackFixture() {
            return config -> {
                config.setProperty("hazelcast.socket.server.bind.any", "false");
                config.setProperty("hazelcast.partition.count", Integer.toString(PARTITION_COUNT));
                config.setProperty("hazelcast.operation.call.timeout.millis", "10000");
                config.setProperty("hazelcast.graceful.shutdown.max.wait", "10");
                config.getNetworkConfig().getInterfaces().setEnabled(true).addInterface("127.0.0.1");
            };
        }
    }
}
