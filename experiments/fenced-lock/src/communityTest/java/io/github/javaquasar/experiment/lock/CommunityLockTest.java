package io.github.javaquasar.experiment.lock;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.cp.lock.FencedLock;
import com.hazelcast.instance.BuildInfoProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;

import java.net.URL;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(30)
class CommunityLockTest {
    private static final String LOOPBACK = "127.0.0.1";
    private static final String LOCK_NAME = "job";

    private HazelcastInstance member;
    private HazelcastInstance client;
    private String version;
    private String jarName;

    @BeforeAll
    @Timeout(30)
    void startCluster() throws Exception {
        String expectedVersion = System.getProperty("hazelcastVersion");
        assertNotNull(expectedVersion, "Gradle must pin the Community version");
        var build = BuildInfoProvider.getBuildInfo();
        version = build.getVersion();
        assertEquals(expectedVersion, version, "Hazelcast runtime version");
        assertFalse(build.isEnterprise(), "Expected Hazelcast Community");
        URL origin = classOrigin(Hazelcast.class);
        assertEquals(origin, classOrigin(HazelcastClient.class), "Client class origin");
        assertEquals(origin, classOrigin(FencedLock.class), "FencedLock class origin");
        jarName = Path.of(origin.toURI()).getFileName().toString();
        assertEquals("hazelcast-" + expectedVersion + ".jar", jarName, "Community JAR origin");

        String clusterName = "community-lock-" + UUID.randomUUID();
        var config = new Config().setClusterName(clusterName);
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        config.setProperty("hazelcast.max.join.seconds", "10");
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.getCPSubsystemConfig().setCPMemberCount(0);
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface(LOOPBACK);
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);

        member = Hazelcast.newHazelcastInstance(config);
        var localMember = member.getCluster().getLocalMember();
        assertEquals(LOOPBACK, localMember.getAddress().getHost());
        assertEquals(1, member.getCluster().getMembers().size(), "Isolated member cluster");

        var clientConfig = new ClientConfig().setClusterName(clusterName);
        clientConfig.getNetworkConfig().getAutoDetectionConfig().setEnabled(false);
        clientConfig.getNetworkConfig().addAddress(LOOPBACK + ":" + localMember.getAddress().getPort());
        clientConfig.getConnectionStrategyConfig().setAsyncStart(false)
                .getConnectionRetryConfig().setClusterConnectTimeoutMillis(6_000);
        client = HazelcastClient.newHazelcastClient(clientConfig);
        var clientMembers = client.getCluster().getMembers();
        assertEquals(1, clientMembers.size(), "Client must connect to the isolated cluster");
        assertEquals(localMember.getUuid(), clientMembers.iterator().next().getUuid(),
                "Client must connect to the fixture member");
    }

    @AfterAll
    @Timeout(30)
    void stopCluster() {
        try {
            if (client != null) {
                client.shutdown();
            }
        } finally {
            if (member != null) {
                member.shutdown();
            }
        }
    }

    @Test
    void memberRefusesLockLookup() {
        assertLookupRefused("member", member);
    }

    @Test
    void clientRefusesLockLookup() {
        assertLookupRefused("client", client);
    }

    private void assertLookupRefused(String endpoint, HazelcastInstance instance) {
        var cp = instance.getCPSubsystem();
        assertNotNull(cp, "CP subsystem lookup must succeed before lock lookup");
        var raw = assertThrowsExactly(UnsupportedOperationException.class, () -> cp.getLock(LOCK_NAME));
        var lookupSite = raw.getStackTrace()[0];
        assertEquals("getLock", lookupSite.getMethodName(), "Raw refusal must occur at getLock");
        reportRefusal(endpoint, "raw", raw);

        var template = new HazelcastFencedLockTemplate(instance, Set.of(LOCK_NAME));
        var callbacks = new AtomicInteger();
        var wrapped = assertThrowsExactly(UnsupportedOperationException.class,
                () -> template.execute(LOCK_NAME, Duration.ZERO, fence -> {
                    callbacks.incrementAndGet();
                    return null;
                }));
        assertEquals(lookupSite, wrapped.getStackTrace()[0], "Template refusal must originate at the same lookup");
        assertEquals(raw.getMessage(), wrapped.getMessage(), "Template must preserve the lookup error");
        assertEquals(0, callbacks.get(), "No callback on lookup refusal");
        reportRefusal(endpoint, "template", wrapped);
    }

    private void reportRefusal(String endpoint, String path, UnsupportedOperationException refusal) {
        System.out.printf("endpoint=%s version=%s classOrigin=%s phase=lookup path=%s exception=%s%n",
                endpoint, version, jarName, path, refusal.getClass().getName());
    }

    private static URL classOrigin(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation();
    }
}
