package io.github.javaquasar.hazelcast.toolkit.hazelcast;

import com.hazelcast.client.config.ClientNetworkConfig;
import com.hazelcast.client.config.RoutingMode;

final class ClientRouting {
    private static final boolean PUBLIC_ROUTING = hasPublicRouting();

    private ClientRouting() {}

    private static boolean hasPublicRouting() {
        try {
            Class.forName("com.hazelcast.client.config.RoutingMode", false, ClientNetworkConfig.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException legacy) {
            return false;
        }
    }

    @SuppressWarnings("removal") // Remove the fallback when dropping Hazelcast 5.5.
    static void singleMember(ClientNetworkConfig network) {
        if (PUBLIC_ROUTING) {
            network.getClusterRoutingConfig().setRoutingMode(RoutingMode.SINGLE_MEMBER);
        } else {
            network.setSmartRouting(false);
        }
    }
}
