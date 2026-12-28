package io.github.javaquasar.hazelcast.toolkit.hazelcast;

import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.NetworkConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compact.CompactClientConfigSupport;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.MemberMapProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.internal.HazelcastConnectionValidator;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.internal.MemberMapSettings;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Builds and returns a configured Hazelcast member {@link HazelcastInstance}.
 *
 * @since 0.10.0
 */
public class HazelcastMemberFactory {

    private static final Logger logger = LoggerFactory.getLogger(HazelcastMemberFactory.class);

    private final CompactClientConfigSupport compactSupport;
    private final List<HazelcastMemberConfigCustomizer> customizers;
    private final List<MemberMapSettings> maps;

    public HazelcastMemberFactory(ClassScanner classScanner) {
        this(new CompactClientConfigSupport(classScanner), List.of());
    }

    public HazelcastMemberFactory(ClassScanner classScanner,
                                  List<HazelcastMemberConfigCustomizer> customizers) {
        this(new CompactClientConfigSupport(classScanner), customizers);
    }

    public HazelcastMemberFactory(CompactClientConfigSupport compactSupport,
                                  List<HazelcastMemberConfigCustomizer> customizers) {
        this(compactSupport, customizers, List.of());
    }

    /** Validate and snapshot map settings before any member is created. */
    public static HazelcastMemberFactory withMaps(CompactClientConfigSupport compactSupport,
                                                  List<HazelcastMemberConfigCustomizer> customizers,
                                                  List<MemberMapProperties> maps) {
        return new HazelcastMemberFactory(compactSupport, customizers, MemberMapSettings.validate(maps));
    }

    private HazelcastMemberFactory(CompactClientConfigSupport compactSupport,
                                   List<HazelcastMemberConfigCustomizer> customizers,
                                   List<MemberMapSettings> maps) {
        this.compactSupport = compactSupport;
        this.customizers = List.copyOf(customizers);
        this.maps = maps;
    }

    public HazelcastInstance createMember(String instanceName,
                                          String clusterName,
                                          int port,
                                          boolean portAutoIncrement,
                                          String publicAddress,
                                          boolean autoDetectionEnabled,
                                          boolean multicastEnabled,
                                          List<String> tcpIpMembers,
                                          String compactBasePackage) {
        return createMember(
                instanceName,
                clusterName,
                false,
                port,
                portAutoIncrement,
                publicAddress,
                autoDetectionEnabled,
                multicastEnabled,
                tcpIpMembers,
                compactBasePackage
        );
    }

    public HazelcastInstance createMember(String instanceName,
                                          String clusterName,
                                          boolean liteMember,
                                          int port,
                                          boolean portAutoIncrement,
                                          String publicAddress,
                                          boolean autoDetectionEnabled,
                                          boolean multicastEnabled,
                                          List<String> tcpIpMembers,
                                          String compactBasePackage) {
        Config config = createMemberConfig(
                instanceName,
                clusterName,
                liteMember,
                port,
                portAutoIncrement,
                publicAddress,
                autoDetectionEnabled,
                multicastEnabled,
                tcpIpMembers,
                compactBasePackage
        );
        return startMember(config);
    }

    public Config createMemberConfig(String instanceName,
                                     String clusterName,
                                     int port,
                                     boolean portAutoIncrement,
                                     String publicAddress,
                                     boolean autoDetectionEnabled,
                                     boolean multicastEnabled,
                                     List<String> tcpIpMembers,
                                     String compactBasePackage) {
        return createMemberConfig(
                instanceName,
                clusterName,
                false,
                port,
                portAutoIncrement,
                publicAddress,
                autoDetectionEnabled,
                multicastEnabled,
                tcpIpMembers,
                compactBasePackage
        );
    }

    public Config createMemberConfig(String instanceName,
                                     String clusterName,
                                     boolean liteMember,
                                     int port,
                                     boolean portAutoIncrement,
                                     String publicAddress,
                                     boolean autoDetectionEnabled,
                                     boolean multicastEnabled,
                                     List<String> tcpIpMembers,
                                     String compactBasePackage) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("hazelcast.toolkit.member.network.port must be in the range 0-65535");
        }
        Config config = new Config();
        if (hasText(instanceName)) {
            config.setInstanceName(instanceName);
        }
        if (hasText(clusterName)) {
            config.setClusterName(clusterName);
        }
        config.setLiteMember(liteMember);

        NetworkConfig networkConfig = config.getNetworkConfig();
        networkConfig.setPort(port);
        networkConfig.setPortAutoIncrement(portAutoIncrement);
        if (hasText(publicAddress)) {
            networkConfig.setPublicAddress(publicAddress);
        }

        JoinConfig joinConfig = networkConfig.getJoin();
        joinConfig.getAutoDetectionConfig().setEnabled(autoDetectionEnabled);
        joinConfig.getMulticastConfig().setEnabled(multicastEnabled);
        if (tcpIpMembers != null && !tcpIpMembers.isEmpty()) {
            // TcpIpConfig rejects blank entries before customizers run, without naming the property.
            HazelcastConnectionValidator.validateEntries(tcpIpMembers, HazelcastConnectionValidator.MEMBER_SEEDS);
            joinConfig.getTcpIpConfig().setEnabled(true);
            joinConfig.getTcpIpConfig().setMembers(tcpIpMembers);
        } else {
            joinConfig.getTcpIpConfig().setEnabled(false);
        }

        compactSupport.registerCompactTypes(config.getSerializationConfig(), compactBasePackage);
        maps.forEach(map -> config.addMapConfig(map.toConfig()));
        customizers.forEach(customizer -> customizer.customize(config));
        if (!maps.isEmpty() && (liteMember || config.isLiteMember())) {
            throw new IllegalArgumentException(MemberMapSettings.PREFIX + " requires a non-lite data member");
        }
        if (!config.getAdvancedNetworkConfig().isEnabled()) {
            validateNetwork(config.getNetworkConfig(), tcpIpMembers);
        }
        return config;
    }

    private static void validateNetwork(NetworkConfig network, List<String> tcpIpMembers) {
        if (hasText(network.getPublicAddress())) {
            HazelcastConnectionValidator.validateAddress(network.getPublicAddress().strip(),
                    "hazelcast.toolkit.member.network.public-address");
        }
        JoinConfig join = network.getJoin();
        if (!join.getTcpIpConfig().isEnabled()) {
            return;
        }
        if (join.getMulticastConfig().isEnabled()) {
            throw new IllegalArgumentException("hazelcast.toolkit.member.network.join.multicast-enabled "
                    + "must be false when TCP/IP discovery is enabled ("
                    + HazelcastConnectionValidator.SHARED_SEEDS + " or " + HazelcastConnectionValidator.MEMBER_SEEDS + ")");
        }
        HazelcastConnectionValidator.validateEffectiveSeeds(tcpIpMembers,
                join.getTcpIpConfig().getMembers(), HazelcastConnectionValidator.MEMBER_SEEDS);
    }

    private HazelcastInstance startMember(Config config) {
        // Reusing a named member would silently discard the requested retention rules.
        HazelcastInstance instance = maps.isEmpty() && hasText(config.getInstanceName())
                ? Hazelcast.getOrCreateHazelcastInstance(config)
                : Hazelcast.newHazelcastInstance(config);
        logger.info(
                "Hazelcast member started - configured instance name: '{}', actual instance name: '{}', cluster: '{}'",
                config.getInstanceName(),
                instance.getName(),
                config.getClusterName()
        );
        return instance;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
