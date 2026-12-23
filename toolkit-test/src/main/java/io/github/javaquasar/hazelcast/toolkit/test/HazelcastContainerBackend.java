package io.github.javaquasar.hazelcast.toolkit.test;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;

final class HazelcastContainerBackend {

    private static final int HAZELCAST_PORT = 5701;

    private HazelcastContainerBackend() {
    }

    static HazelcastTestCluster start(String clusterName, String image) {
        var container = new GenericContainer<>(DockerImageName.parse(image))
                .withEnv("HZ_CLUSTERNAME", clusterName)
                .withEnv("HZ_NETWORK_JOIN_AUTODETECTION_ENABLED", "false")
                .withEnv("HZ_NETWORK_JOIN_MULTICAST_ENABLED", "false")
                .withEnv("HZ_NETWORK_JOIN_TCPIP_ENABLED", "false")
                .withExposedPorts(HAZELCAST_PORT)
                .withStartupAttempts(1)
                .waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(60)));

        return HazelcastTestCluster.start(clusterName, true, () -> {
            container.start();
            String host = container.getHost();
            if (host.indexOf(':') >= 0 && !host.startsWith("[")) {
                host = "[" + host + "]";
            }
            return host + ":" + container.getMappedPort(HAZELCAST_PORT);
        }, container::stop);
    }
}
