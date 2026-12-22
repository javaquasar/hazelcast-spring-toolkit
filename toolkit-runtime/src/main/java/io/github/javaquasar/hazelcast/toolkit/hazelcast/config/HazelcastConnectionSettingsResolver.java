package io.github.javaquasar.hazelcast.toolkit.hazelcast.config;

import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.internal.HazelcastConnectionValidator;

import java.util.List;

/**
 * Resolves shared client/member connection settings while retaining legacy
 * mode-specific properties as fallbacks.
 *
 * @since 0.12.0
 */
public final class HazelcastConnectionSettingsResolver {

    private HazelcastConnectionSettingsResolver() {
    }

    public static String clusterName(
            HzToolkitProperties toolkitProperties,
            HazelcastClientProperties clientProperties,
            Mode mode) {
        if (hasText(toolkitProperties.getClusterName())) {
            return toolkitProperties.getClusterName();
        }
        return mode == Mode.MEMBER
                ? toolkitProperties.getMember().getClusterName()
                : clientProperties.getClusterName();
    }

    public static List<String> seedMembers(
            HzToolkitProperties toolkitProperties,
            HazelcastClientProperties clientProperties,
            Mode mode) {
        if (mode == Mode.NONE) {
            return List.of();
        }
        List<String> seeds = toolkitProperties.getNetwork().getSeedMembers();
        String path = HazelcastConnectionValidator.SHARED_SEEDS;
        if (seeds == null || seeds.isEmpty()) {
            if (mode == Mode.MEMBER) {
                seeds = toolkitProperties.getMember().getNetwork().getJoin().getTcpIpMembers();
                path = HazelcastConnectionValidator.MEMBER_SEEDS;
            } else {
                seeds = clientProperties.getNetwork().getClusterMembers();
                path = HazelcastConnectionValidator.CLIENT_SEEDS;
            }
        }
        if (seeds == null) {
            return List.of();
        }
        return HazelcastConnectionValidator.resolvedSeeds(seeds, path);
    }

    public static String enterpriseLicenseKey(
            HzToolkitProperties toolkitProperties,
            HazelcastClientProperties clientProperties) {
        return hasText(toolkitProperties.getEnterpriseLicenseKey())
                ? toolkitProperties.getEnterpriseLicenseKey()
                : clientProperties.getEnterpriseLicenseKey();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
