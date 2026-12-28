package io.github.javaquasar.hazelcast.toolkit.hazelcast;

import com.hazelcast.config.CompactSerializationConfig;
import com.hazelcast.config.Config;
import com.hazelcast.config.InvalidConfigurationException;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compact.CompactClientConfigSupport;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.MemberMapProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compacttest.TestHzCompactEntity;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compacttest.TestHzCompactExplicitEntity;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastClientProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastConnectionSettingsResolver;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HazelcastMemberFactoryTest {

    @Test
    void memberMapSettingsAreAvailableBeforeTheFirstCustomizer() {
        var properties = orders();
        var factory = HazelcastMemberFactory.withMaps(new CompactClientConfigSupport(new ReflectionsClassScanner()),
                List.of(config -> assertEquals(7, config.findMapConfig("orders.eu").getTimeToLiveSeconds())),
                List.of(properties));
        properties.setTimeToLiveSeconds(90);
        Config first = factory.createMemberConfig("", "cluster", 0, false, "", false, false, List.of(), null);
        first.getMapConfig("orders.eu").setTimeToLiveSeconds(80);
        factory.createMemberConfig("", "cluster", 0, false, "", false, false, List.of(), null);
    }

    private static MemberMapProperties orders() {
        var settings = new MemberMapProperties();
        settings.setName("orders.eu");
        settings.setTimeToLiveSeconds(7);
        return settings;
    }

    @Test
    void namedMemberWithMapsCannotBeAdoptedOrReplaced() throws Exception {
        String name = "maps-" + UUID.randomUUID();
        var scanner = new ReflectionsClassScanner();
        var factory = HazelcastMemberFactory.withMaps(new CompactClientConfigSupport(scanner),
                List.of(config -> config.setInstanceName(name)), List.of(orders()));
        var barrier = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<HazelcastInstance> start = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return factory.createMember("", name, 0, false, "", false, false, List.of(), null);
            };
            var attempts = List.of(executor.submit(start), executor.submit(start));
            int collisions = 0;
            for (var attempt : attempts) {
                try {
                    attempt.get(40, TimeUnit.SECONDS);
                } catch (ExecutionException ex) {
                    assertTrue(ex.getCause() instanceof InvalidConfigurationException, ex::toString);
                    collisions++;
                }
            }
            assertEquals(1, collisions);
            var existing = Hazelcast.getHazelcastInstanceByName(name);
            existing.getMap("orders.eu").put("sentinel", "unchanged");
            var other = orders();
            other.setTimeToLiveSeconds(90);
            var replacement = HazelcastMemberFactory.withMaps(new CompactClientConfigSupport(scanner),
                    List.of(), List.of(other));
            assertThrows(InvalidConfigurationException.class,
                    () -> replacement.createMember(name, name, 0, false, "", false, false, List.of(), null));
            assertSame(existing, new HazelcastMemberFactory(scanner)
                    .createMember(name, name, 0, false, "", false, false, List.of(), null));
            assertTrue(existing.getLifecycleService().isRunning());
            assertEquals("unchanged", existing.getMap("orders.eu").get("sentinel"));
            assertEquals(7, existing.getConfig().findMapConfig("orders.eu").getTimeToLiveSeconds());
        } finally {
            executor.shutdownNow();
            boolean stopped = executor.awaitTermination(45, TimeUnit.SECONDS);
            var member = Hazelcast.getHazelcastInstanceByName(name);
            if (member != null) member.shutdown();
            assertTrue(stopped, "Member start task did not terminate");
        }
    }

    @Test
    void invalidPortsAndSeedsFailDuringConfigCreationWithoutEchoingAddresses() {
        HazelcastMemberFactory factory = new HazelcastMemberFactory(new ReflectionsClassScanner());
        for (int port : List.of(-1, 65536)) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> factory.createMemberConfig("", "cluster", port, false, "", false, false, List.of(), null));
            assertEquals("hazelcast.toolkit.member.network.port must be in the range 0-65535", error.getMessage());
        }

        IllegalArgumentException addressError = assertThrows(IllegalArgumentException.class,
                () -> factory.createMemberConfig("", "cluster", 5701, false, "private-host:secret",
                        false, false, List.of(), null));
        assertTrue(addressError.getMessage().contains("hazelcast.toolkit.member.network.public-address"));
        assertFalse(addressError.getMessage().contains("secret"));
        assertFalse(addressError.getMessage().contains("private-host"));

        IllegalArgumentException seedError = assertThrows(IllegalArgumentException.class,
                () -> factory.createMemberConfig("", "cluster", 5701, false, "", false, false, List.of(" "), null));
        assertTrue(seedError.getMessage().contains("hazelcast.toolkit.member.network.join.tcp-ip-members[0]"));
    }

    @Test
    void customizerCanReplaceInvalidMemberPortsOrDisableTcpIp() {
        HzToolkitProperties toolkit = new HzToolkitProperties();
        toolkit.getNetwork().setSeedMembers(List.of("one:5701,two:70000"));
        List<String> seeds = HazelcastConnectionSettingsResolver.seedMembers(
                toolkit, new HazelcastClientProperties(), HzToolkitProperties.Instance.Mode.MEMBER);
        HazelcastMemberFactory replacing = new HazelcastMemberFactory(new ReflectionsClassScanner(),
                List.of(config -> config.getNetworkConfig().getJoin().getTcpIpConfig()
                        .setMembers(List.of("10.0.0.1-9:5701"))));
        Config config = replacing.createMemberConfig("", "cluster", 5701, true, "", false, false, seeds, null);
        assertEquals(List.of("10.0.0.1-9:5701"), config.getNetworkConfig().getJoin().getTcpIpConfig().getMembers());

        HazelcastMemberFactory disabling = new HazelcastMemberFactory(new ReflectionsClassScanner(),
                List.of(c -> c.getNetworkConfig().getJoin().getTcpIpConfig().setEnabled(false)));
        Config multicast = disabling.createMemberConfig("", "cluster", 5701, true, "", false, true, seeds, null);
        assertFalse(multicast.getNetworkConfig().getJoin().getTcpIpConfig().isEnabled());

        HazelcastMemberFactory plain = new HazelcastMemberFactory(new ReflectionsClassScanner());
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> plain.createMemberConfig("", "cluster", 5701, true, "", false, false, seeds, null));
        assertTrue(error.getMessage().contains("hazelcast.toolkit.network.seed-members[0]"));
    }

    @Test
    void onlyActiveCustomizedTcpIpAddressesAreValidated() {
        HazelcastMemberFactory factory = new HazelcastMemberFactory(new ReflectionsClassScanner(),
                List.of(config -> config.getNetworkConfig().getJoin().getTcpIpConfig().setMembers(List.of("host:0"))));

        Config standalone = factory.createMemberConfig("", "cluster", 5701, true, "", false, false, List.of(), null);
        assertFalse(standalone.getNetworkConfig().getJoin().getTcpIpConfig().isEnabled());
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> factory.createMemberConfig("", "cluster", 5701, true, "", false, false, List.of("host"), null));
        assertTrue(error.getMessage().contains("hazelcast.toolkit.member.network.join.tcp-ip-members[0]"));
    }

    @Test
    void rejectsMulticastAndTcpIpOnlyWhenBothRemainEnabledAfterCustomization() {
        HazelcastMemberFactory factory = new HazelcastMemberFactory(new ReflectionsClassScanner());
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> factory.createMemberConfig("", "cluster", 5701, true, "", false, true, List.of("host"), null));
        assertTrue(error.getMessage().contains("hazelcast.toolkit.member.network.join.multicast-enabled"));
        assertTrue(error.getMessage().contains("hazelcast.toolkit.network.seed-members"));
        assertTrue(error.getMessage().contains("hazelcast.toolkit.member.network.join.tcp-ip-members"));

        HazelcastMemberFactory customized = new HazelcastMemberFactory(new ReflectionsClassScanner(),
                List.of(config -> config.getNetworkConfig().getJoin().getMulticastConfig().setEnabled(false)));
        Config config = customized.createMemberConfig("", "cluster", 65535, false, "[::1]:5701",
                true, true, List.of("host:5701;other:5702"), null);
        assertTrue(config.getNetworkConfig().getJoin().getAutoDetectionConfig().isEnabled());
        assertEquals(List.of("host:5701", "other:5702"), config.getNetworkConfig().getJoin().getTcpIpConfig().getMembers());
    }

    @Test
    void createMemberConfigAppliesPropertiesCompactTypesAndCustomizers() throws Exception {
        HazelcastMemberFactory factory = new HazelcastMemberFactory(
                new ReflectionsClassScanner(),
                List.of(config -> config.setProperty("test.customizer.applied", "true"))
        );

        Config config = factory.createMemberConfig(
                "test-member",
                "test-cluster",
                0,
                false,
                "127.0.0.1",
                false,
                false,
                List.of("127.0.0.1:5701"),
                "io.github.javaquasar.hazelcast.toolkit.hazelcast.compacttest"
        );

        assertEquals("test-member", config.getInstanceName());
        assertEquals("test-cluster", config.getClusterName());
        assertFalse(config.isLiteMember());
        assertEquals(0, config.getNetworkConfig().getPort());
        assertFalse(config.getNetworkConfig().isPortAutoIncrement());
        assertEquals("127.0.0.1", config.getNetworkConfig().getPublicAddress());
        assertFalse(config.getNetworkConfig().getJoin().getAutoDetectionConfig().isEnabled());
        assertFalse(config.getNetworkConfig().getJoin().getMulticastConfig().isEnabled());
        assertTrue(config.getNetworkConfig().getJoin().getTcpIpConfig().isEnabled());
        assertEquals(List.of("127.0.0.1:5701"), config.getNetworkConfig().getJoin().getTcpIpConfig().getMembers());
        assertEquals("true", config.getProperty("test.customizer.applied"));

        CompactSerializationConfig compactConfig = config.getSerializationConfig().getCompactSerializationConfig();
        assertTrue(registeredClasses(compactConfig).containsKey(TestHzCompactEntity.class));
        assertTrue(registeredClasses(compactConfig).containsKey(TestHzCompactExplicitEntity.class));
    }

    @Test
    void createMemberConfigDisablesTcpIpJoinWhenNoMembersAreConfigured() {
        HazelcastMemberFactory factory = new HazelcastMemberFactory(new ReflectionsClassScanner());

        Config config = factory.createMemberConfig(
                "",
                "test-cluster",
                5701,
                true,
                "",
                false,
                false,
                List.of(),
                null
        );

        assertFalse(config.getNetworkConfig().getJoin().getTcpIpConfig().isEnabled());
    }

    @Test
    void createMemberConfigCreatesLiteMemberWhenEnabled() {
        HazelcastMemberFactory factory = new HazelcastMemberFactory(new ReflectionsClassScanner());

        Config config = factory.createMemberConfig(
                "",
                "test-cluster",
                true,
                5701,
                true,
                "",
                false,
                false,
                List.of(),
                null
        );

        assertTrue(config.isLiteMember());
    }

    @SuppressWarnings("unchecked")
    private Map<Class<?>, ?> registeredClasses(CompactSerializationConfig compactConfig) throws Exception {
        Field field = CompactSerializationConfig.class.getDeclaredField("classToRegistration");
        field.setAccessible(true);
        return (Map<Class<?>, ?>) field.get(compactConfig);
    }
}
