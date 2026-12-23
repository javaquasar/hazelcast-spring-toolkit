package io.github.javaquasar.hazelcast.toolkit.hazelcast.compact;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.ClassFilter;
import com.hazelcast.config.Config;
import com.hazelcast.config.InMemoryFormat;
import com.hazelcast.config.JavaSerializationFilterConfig;
import com.hazelcast.config.MapConfig;
import com.hazelcast.config.SerializationConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.map.IMap;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compacttest.TestHzCompactEntity;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compacttest.TestHzCompactExplicitEntity;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompactClientMemberRoundTripTest {

    private static final String MAP = "compact-round-trip";
    private static final String ROOT = TestHzCompactEntity.class.getPackageName();
    private static final String REFLECTIVE_REQUEST = "reflective-request";
    private static final String EXPLICIT_REQUEST = "explicit-request";
    private static final String REFLECTIVE_REPLY = "reflective-reply";
    private static final String EXPLICIT_REPLY = "explicit-reply";

    @Test
    @Timeout(75)
    void singleRootMemberAndAdditionalPackagesClientExchangeBothCompactTypes() throws Exception {
        String clusterName = "compact-round-trip-" + UUID.randomUUID();
        Config memberConfig = new Config().setClusterName(clusterName);
        memberConfig.setProperty("hazelcast.shutdownhook.enabled", "false");
        memberConfig.addMapConfig(new MapConfig(MAP).setInMemoryFormat(InMemoryFormat.BINARY));
        var network = memberConfig.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        requireCompactRegistration(memberConfig.getSerializationConfig());
        new CompactClientConfigSupport(new ReflectionsClassScanner())
                .registerCompactTypes(memberConfig.getSerializationConfig(), ROOT);
        assertRegistrations(memberConfig.getSerializationConfig());

        var member = Hazelcast.newHazelcastInstance(memberConfig);
        try {
            IMap<String, Object> map = member.getMap(MAP);
            write(map, REFLECTIVE_REQUEST, new TestHzCompactEntity(REFLECTIVE_REQUEST));
            write(map, EXPLICIT_REQUEST, new TestHzCompactExplicitEntity(EXPLICIT_REQUEST));
            int port = member.getCluster().getLocalMember().getAddress().getPort();
            String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            String java = Path.of(System.getProperty("java.home"), "bin", executable).toString();
            String classpath = System.getProperty("toolkit.test.classpath", System.getProperty("java.class.path"));
            Process child = new ProcessBuilder(java, "-cp", classpath,
                    CompactClientMemberRoundTripTest.class.getName(), clusterName, Integer.toString(port))
                    .inheritIO().start();
            try {
                assertTrue(child.waitFor(45, SECONDS), "Compact client did not exit within 45 seconds");
                assertEquals(0, child.exitValue(), "Compact client failed; see inherited JVM output");
            } finally {
                if (child.isAlive()) {
                    child.destroyForcibly();
                    assertTrue(child.waitFor(5, SECONDS), "Could not terminate the Compact client JVM");
                }
            }
            assertEquals("client:" + REFLECTIVE_REQUEST,
                    read(map, REFLECTIVE_REPLY, TestHzCompactEntity.class).getId());
            assertEquals("client:" + EXPLICIT_REQUEST,
                    read(map, EXPLICIT_REPLY, TestHzCompactExplicitEntity.class).getId());
        } finally {
            member.shutdown();
        }
    }

    public static void main(String[] args) throws Exception {
        ClientConfig clientConfig = new ClientConfig().setClusterName(args[0]);
        clientConfig.getNetworkConfig().setConnectionTimeout(1_000).addAddress("127.0.0.1:" + args[1]);
        clientConfig.getConnectionStrategyConfig().getConnectionRetryConfig()
                .setClusterConnectTimeoutMillis(10_000);
        clientConfig.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
        requireCompactRegistration(clientConfig.getSerializationConfig());
        new CompactClientConfigSupport(new ReflectionsClassScanner(), List.of(ROOT))
                .registerCompactTypes(clientConfig.getSerializationConfig(), null);
        assertRegistrations(clientConfig.getSerializationConfig());

        var client = HazelcastClient.newHazelcastClient(clientConfig);
        try {
            IMap<String, Object> map = client.getMap(MAP);
            var reflective = read(map, REFLECTIVE_REQUEST, TestHzCompactEntity.class);
            var explicit = read(map, EXPLICIT_REQUEST, TestHzCompactExplicitEntity.class);
            assertEquals(REFLECTIVE_REQUEST, reflective.getId());
            assertEquals(EXPLICIT_REQUEST, explicit.getId());
            write(map, REFLECTIVE_REPLY, new TestHzCompactEntity("client:" + reflective.getId()));
            write(map, EXPLICIT_REPLY, new TestHzCompactExplicitEntity("client:" + explicit.getId()));
        } finally {
            client.shutdown();
        }
    }

    private static void requireCompactRegistration(SerializationConfig config) {
        // Forbid reflective fallback for the type that must use an explicit serializer.
        config.getCompactSerializationConfig().setZeroConfigFilter(new JavaSerializationFilterConfig()
                .setBlacklist(new ClassFilter().addClasses(TestHzCompactExplicitEntity.class.getName())));
    }

    private static void assertRegistrations(SerializationConfig config) throws ReflectiveOperationException {
        var compact = config.getCompactSerializationConfig();
        Field field = compact.getClass().getDeclaredField("classToRegistration");
        field.setAccessible(true);
        Map<?, ?> registrations = (Map<?, ?>) field.get(compact);
        assertTrue(registrations.containsKey(TestHzCompactEntity.class), "Missing reflective Compact registration");
        assertTrue(registrations.containsKey(TestHzCompactExplicitEntity.class), "Missing explicit Compact registration");
    }

    private static void write(IMap<String, Object> map, String key, Object value) throws Exception {
        map.setAsync(key, value).toCompletableFuture().get(10, SECONDS);
    }

    private static <T> T read(IMap<String, Object> map, String key, Class<T> type) throws Exception {
        return assertInstanceOf(type, map.getAsync(key).toCompletableFuture().get(10, SECONDS), key);
    }
}
