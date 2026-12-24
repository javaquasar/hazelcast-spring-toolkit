package io.github.javaquasar.hazelcast.toolkit.hazelcast;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientNetworkConfig;
import com.hazelcast.client.config.RoutingMode;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastClientProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastConnectionSettingsResolver;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HazelcastClientFactoryTest {

    private final HazelcastClientFactory factory = new HazelcastClientFactory(new ReflectionsClassScanner());

    @Test
    void customizerCanReplaceBadClientPortButNotBlankEntries() {
        HazelcastClientProperties client = new HazelcastClientProperties();
        client.getNetwork().setClusterMembers(List.of("host:65536"));
        List<String> seeds = HazelcastConnectionSettingsResolver.seedMembers(
                new HzToolkitProperties(), client, HzToolkitProperties.Instance.Mode.CLIENT);
        HazelcastClientFactory customized = new HazelcastClientFactory(new ReflectionsClassScanner(),
                List.of(config -> config.getNetworkConfig().setAddresses(List.of("host:5701"))));

        ClientConfig config = customized.createClientConfig("client", "cluster", seeds, true, null);
        assertEquals(List.of("host:5701"), config.getNetworkConfig().getAddresses());
        assertThrows(IllegalArgumentException.class,
                () -> customized.createClientConfig("client", "cluster", List.of(" "), true, null));
    }

    @Test
    void rejectsInvalidDirectAddressesDuringConfigCreation() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> factory.createClientConfig("client", "cluster", List.of("host:65536"), true, null));
        assertTrue(error.getMessage().contains("hazelcast.client.network.cluster-members[0]"));
    }

    @Test
    void emptySeedsAllowCustomizerDiscovery() {
        HazelcastClientFactory customized = new HazelcastClientFactory(new ReflectionsClassScanner(),
                List.of(config -> config.getNetworkConfig().getKubernetesConfig().setEnabled(true)));

        ClientConfig config = customized.createClientConfig("client", "cluster", List.of(), true, null);

        assertTrue(config.getNetworkConfig().getKubernetesConfig().isEnabled());
        assertTrue(config.getNetworkConfig().getAddresses().isEmpty());
    }

    @Test
    void smartRoutingUsesDefaultAllMembersRoutingMode() {
        ClientConfig config = createClientConfig(true);

        assertEquals(RoutingMode.ALL_MEMBERS,
                config.getNetworkConfig().getClusterRoutingConfig().getRoutingMode());
    }

    @Test
    @SuppressWarnings("removal")
    void publicRoutingDoesNotRequireTheDeprecatedSetter() {
        var network = new ClientNetworkConfig() {
            @Override
            public ClientNetworkConfig setSmartRouting(boolean enabled) {
                throw new AssertionError("Unexpected legacy routing path");
            }
        };
        ClientRouting.singleMember(network);
        assertEquals(RoutingMode.SINGLE_MEMBER, network.getClusterRoutingConfig().getRoutingMode());
    }

    @Test
    void disabledSmartRoutingUsesSingleMemberRoutingMode() {
        ClientConfig config = createClientConfig(false);

        assertEquals(RoutingMode.SINGLE_MEMBER,
                config.getNetworkConfig().getClusterRoutingConfig().getRoutingMode());
    }

    private ClientConfig createClientConfig(boolean smartRouting) {
        return factory.createClientConfig(
                "test-client",
                "test-cluster",
                List.of("127.0.0.1:5701"),
                smartRouting,
                null
        );
    }
}
