package io.github.javaquasar.hazelcast.toolkit.spring.cache;

import com.hazelcast.cache.HazelcastCacheManager;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.NetworkConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import javax.cache.Cache;
import javax.cache.CacheManager;
import javax.cache.configuration.MutableConfiguration;
import java.net.InetSocketAddress;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class HazelcastJCacheManagerFactoryTest {

    private CacheManager cacheManager;

    @AfterEach
    void tearDown() {
        try {
            if (cacheManager != null && !cacheManager.isClosed()) {
                cacheManager.close();
            }
        } finally {
            try {
                HazelcastClient.shutdownAll();
            } finally {
                Hazelcast.shutdownAll();
            }
        }
    }

    @Test
    void createsServerCacheManagerForMemberEvenWhenConfiguredModeSaysClient() {
        HazelcastInstance member = startMember(uniqueClusterName());

        cacheManager = HazelcastJCacheManagerFactory.create(member, Mode.CLIENT);

        assertBoundTo(member, cacheManager);
        assertCacheRoundTrip(cacheManager, "member-cache");
    }

    @Test
    void createsClientCacheManagerForClientEvenWhenConfiguredModeIsNone() {
        String clusterName = uniqueClusterName();
        HazelcastInstance member = startMember(clusterName);
        HazelcastInstance client = startClient(clusterName, addressOf(member));

        cacheManager = HazelcastJCacheManagerFactory.create(client, Mode.NONE);

        assertBoundTo(client, cacheManager);
        assertCacheRoundTrip(cacheManager, "client-cache");
    }

    @Test
    void isolatesSameNamedCachesAndLeavesCallerOwnedMembersRunning() {
        HazelcastInstance first = startMember(uniqueClusterName());
        HazelcastInstance second = startMember(uniqueClusterName());
        Set<HazelcastInstance> membersBefore = Set.copyOf(Hazelcast.getAllHazelcastInstances());
        Set<HazelcastInstance> clientsBefore = Set.copyOf(HazelcastClient.getAllHazelcastClients());

        try (CacheManager firstManager = HazelcastJCacheManagerFactory.create(first, Mode.CLIENT);
             CacheManager secondManager = HazelcastJCacheManagerFactory.create(second, Mode.CLIENT)) {
            assertBoundTo(first, firstManager);
            assertBoundTo(second, secondManager);
            assertEquals(membersBefore, Hazelcast.getAllHazelcastInstances());
            assertEquals(clientsBefore, Set.copyOf(HazelcastClient.getAllHazelcastClients()));

            Cache<String, String> firstCache = createCache(firstManager, "shared-cache");
            Cache<String, String> secondCache = createCache(secondManager, "shared-cache");
            firstCache.put("status", "first");
            secondCache.put("status", "second");
            assertEquals("first", firstCache.get("status"));
            assertEquals("second", secondCache.get("status"));
        }

        assertTrue(first.getLifecycleService().isRunning());
        assertTrue(second.getLifecycleService().isRunning());
        assertEquals(membersBefore, Hazelcast.getAllHazelcastInstances());
        assertEquals(clientsBefore, Set.copyOf(HazelcastClient.getAllHazelcastClients()));
    }

    private static void assertBoundTo(HazelcastInstance instance, CacheManager manager) {
        assertSame(instance, assertInstanceOf(HazelcastCacheManager.class, manager).getHazelcastInstance());
    }

    private static void assertCacheRoundTrip(CacheManager manager, String cacheName) {
        Cache<String, String> cache = createCache(manager, cacheName);
        cache.put("status", "ok");
        assertEquals("ok", cache.get("status"));
    }

    private static Cache<String, String> createCache(CacheManager manager, String cacheName) {
        return manager.createCache(
                cacheName,
                new MutableConfiguration<String, String>().setTypes(String.class, String.class)
        );
    }

    private static HazelcastInstance startMember(String clusterName) {
        Config config = new Config();
        config.setClusterName(clusterName);
        config.setInstanceName("member-" + clusterName);
        config.setProperty("hazelcast.logging.type", "slf4j");
        NetworkConfig network = config.getNetworkConfig();
        network.setPort(0);
        network.setPortAutoIncrement(false);
        JoinConfig join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        return Hazelcast.newHazelcastInstance(config);
    }

    private static HazelcastInstance startClient(String clusterName, String address) {
        ClientConfig config = new ClientConfig();
        config.setClusterName(clusterName);
        config.setInstanceName("client-" + clusterName);
        config.getNetworkConfig().setAddresses(java.util.List.of(address));
        config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
        return HazelcastClient.newHazelcastClient(config);
    }

    private static String addressOf(HazelcastInstance member) {
        InetSocketAddress address = (InetSocketAddress) member.getLocalEndpoint().getSocketAddress();
        return "127.0.0.1:" + address.getPort();
    }

    private static String uniqueClusterName() {
        return "jcache-mode-" + UUID.randomUUID();
    }
}
