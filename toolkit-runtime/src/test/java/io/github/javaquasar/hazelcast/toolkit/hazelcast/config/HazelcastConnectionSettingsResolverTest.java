package io.github.javaquasar.hazelcast.toolkit.hazelcast.config;

import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HazelcastConnectionSettingsResolverTest {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" \t"})
    void missingSharedSeedFailsBeforeCustomization(String seed) {
        HzToolkitProperties toolkit = new HzToolkitProperties();
        toolkit.getNetwork().setSeedMembers(Arrays.asList("private-host", seed));
        for (Mode mode : List.of(Mode.CLIENT, Mode.MEMBER)) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> HazelcastConnectionSettingsResolver.seedMembers(toolkit, legacyProperties(), mode));
            assertTrue(error.getMessage().contains("hazelcast.toolkit.network.seed-members[1]"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"private-host:", "private-host:0", "private-host:-1",
            "private-host:65536", "private-host:999999999999", "[::1]:secret"})
    void uncorrectedSharedPortFailsWithIndexAndNoSensitiveValues(String seed) {
        HzToolkitProperties toolkit = new HzToolkitProperties();
        toolkit.getNetwork().setSeedMembers(List.of("private-host", seed));
        toolkit.setEnterpriseLicenseKey("private-license");

        for (Mode mode : List.of(Mode.CLIENT, Mode.MEMBER)) {
            List<String> seeds = HazelcastConnectionSettingsResolver.seedMembers(toolkit, legacyProperties(), mode);
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> {
                if (mode == Mode.CLIENT) {
                    new HazelcastClientFactory(new ReflectionsClassScanner())
                            .createClientConfig("", "cluster", seeds, true, null);
                } else {
                    new HazelcastMemberFactory(new ReflectionsClassScanner())
                            .createMemberConfig("", "cluster", 5701, true, "", false, false, seeds, null);
                }
            });
            assertEquals("hazelcast.toolkit.network.seed-members[1] must be a non-blank address "
                    + "with an optional port in the range 1-65535", error.getMessage());
            assertNull(error.getCause());
        }
    }

    @Test
    void onlySelectedModeAndWinningAliasAreValidated() {
        HzToolkitProperties toolkit = new HzToolkitProperties();
        HazelcastClientProperties client = new HazelcastClientProperties();
        toolkit.getMember().getNetwork().getJoin().setTcpIpMembers(List.of(" "));

        assertEquals(List.of(), HazelcastConnectionSettingsResolver.seedMembers(toolkit, client, Mode.CLIENT));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> HazelcastConnectionSettingsResolver.seedMembers(toolkit, client, Mode.MEMBER))
                .getMessage().contains("hazelcast.toolkit.member.network.join.tcp-ip-members[0]"));

        client.getNetwork().setClusterMembers(List.of(" "));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> HazelcastConnectionSettingsResolver.seedMembers(toolkit, client, Mode.CLIENT))
                .getMessage().contains("hazelcast.client.network.cluster-members[0]"));

        List<String> seeds = List.of("host", "host:1", "2001:db8::1", "[::1]:65535");
        toolkit.getNetwork().setSeedMembers(seeds);
        assertEquals(seeds, HazelcastConnectionSettingsResolver.seedMembers(toolkit, client, Mode.CLIENT));
        assertEquals(seeds, HazelcastConnectionSettingsResolver.seedMembers(toolkit, client, Mode.MEMBER));

        toolkit.getNetwork().setSeedMembers(Arrays.asList(" ", null));
        assertEquals(List.of(), HazelcastConnectionSettingsResolver.seedMembers(toolkit, client, Mode.NONE));
    }

    @Test
    void sharedSettingsApplyToClientAndMemberModes() {
        HzToolkitProperties toolkit = new HzToolkitProperties();
        toolkit.setClusterName("shared-cluster");
        toolkit.setEnterpriseLicenseKey("shared-license");
        toolkit.getNetwork().setSeedMembers(List.of("10.0.0.1:5701", "10.0.0.2:5701"));

        HazelcastClientProperties client = legacyProperties();

        assertEquals("shared-cluster",
                HazelcastConnectionSettingsResolver.clusterName(toolkit, client, Mode.CLIENT));
        assertEquals("shared-cluster",
                HazelcastConnectionSettingsResolver.clusterName(toolkit, client, Mode.MEMBER));
        assertEquals(List.of("10.0.0.1:5701", "10.0.0.2:5701"),
                HazelcastConnectionSettingsResolver.seedMembers(toolkit, client, Mode.CLIENT));
        assertEquals(List.of("10.0.0.1:5701", "10.0.0.2:5701"),
                HazelcastConnectionSettingsResolver.seedMembers(toolkit, client, Mode.MEMBER));
        assertEquals("shared-license",
                HazelcastConnectionSettingsResolver.enterpriseLicenseKey(toolkit, client));
    }

    @Test
    void modeSpecificSettingsRemainBackwardCompatibleFallbacks() {
        HzToolkitProperties toolkit = new HzToolkitProperties();
        toolkit.getMember().setClusterName("legacy-member-cluster");
        toolkit.getMember().getNetwork().getJoin().setTcpIpMembers(List.of("10.0.1.1:5701"));

        HazelcastClientProperties client = legacyProperties();

        assertEquals("legacy-client-cluster",
                HazelcastConnectionSettingsResolver.clusterName(toolkit, client, Mode.CLIENT));
        assertEquals("legacy-member-cluster",
                HazelcastConnectionSettingsResolver.clusterName(toolkit, client, Mode.MEMBER));
        assertEquals(List.of("10.0.2.1:5701"),
                HazelcastConnectionSettingsResolver.seedMembers(toolkit, client, Mode.CLIENT));
        assertEquals(List.of("10.0.1.1:5701"),
                HazelcastConnectionSettingsResolver.seedMembers(toolkit, client, Mode.MEMBER));
        assertEquals("legacy-license",
                HazelcastConnectionSettingsResolver.enterpriseLicenseKey(toolkit, client));
    }

    private static HazelcastClientProperties legacyProperties() {
        HazelcastClientProperties client = new HazelcastClientProperties();
        client.setClusterName("legacy-client-cluster");
        client.setEnterpriseLicenseKey("legacy-license");
        client.getNetwork().setClusterMembers(List.of("10.0.2.1:5701"));
        return client;
    }
}
