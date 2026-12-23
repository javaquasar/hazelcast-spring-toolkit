package io.github.javaquasar.hazelcast.toolkit.test;

import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import org.springframework.test.context.DynamicPropertyRegistry;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static java.util.concurrent.TimeUnit.SECONDS;

/**
 * An isolated, started single-member Hazelcast cluster for use in tests.
 * The caller owns its lifecycle and must close it after its clients are closed.
 */
public final class HazelcastTestCluster implements AutoCloseable {

    private static final String LOOPBACK = "127.0.0.1";
    private static final long FAILED_START_CLEANUP_SECONDS = 5;

    private final String clusterName;
    private final String address;
    private final Map<String, String> properties;
    private final Runnable cleanup;
    private final AtomicBoolean closed = new AtomicBoolean();

    private HazelcastTestCluster(String clusterName, String address, boolean container, Runnable cleanup) {
        this.clusterName = clusterName;
        this.address = address;
        this.cleanup = cleanup;
        this.properties = container
                ? Map.of("hazelcast.toolkit.cluster-name", clusterName,
                         "hazelcast.toolkit.client.base-name", clusterName + "-client",
                         "hazelcast.toolkit.network.seed-members", address,
                         "hazelcast.toolkit.instance.mode", "client",
                         "hazelcast.client.network.smart-routing", "false")
                : Map.of("hazelcast.toolkit.cluster-name", clusterName,
                         "hazelcast.toolkit.client.base-name", clusterName + "-client",
                         "hazelcast.toolkit.network.seed-members", address,
                         "hazelcast.toolkit.instance.mode", "client");
    }

    /** Starts a member bound to an OS-assigned port on IPv4 loopback. */
    public static HazelcastTestCluster embedded() {
        String clusterName = uniqueName();
        var config = new Config().setClusterName(clusterName).setInstanceName(clusterName);
        config.setProperty("hazelcast.shutdownhook.enabled", "false");
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface(LOOPBACK);
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);

        return start(clusterName, false, () -> {
            var member = Hazelcast.newHazelcastInstance(config);
            return LOOPBACK + ":" + member.getCluster().getLocalMember().getAddress().getPort();
        }, () -> {
            var member = Hazelcast.getHazelcastInstanceByName(clusterName);
            if (member != null) {
                member.getLifecycleService().terminate();
            }
        });
    }

    /**
     * Starts a Hazelcast image that accepts Hazelcast environment overrides and
     * listens on port 5701. Requires Testcontainers and a working Docker environment.
     *
     * @param image Docker image reference, including the desired tag
     */
    public static HazelcastTestCluster container(String image) {
        if (image == null || image.isBlank()) {
            throw new IllegalArgumentException("A Hazelcast Docker image is required");
        }
        return HazelcastContainerBackend.start(uniqueName(), image);
    }

    public String clusterName() {
        return clusterName;
    }

    /** Returns the client seed address as host:port. */
    public String address() {
        return address;
    }

    /** Returns immutable Spring properties for connecting in client mode. */
    public Map<String, String> properties() {
        return properties;
    }

    /** Registers the connection properties for a Spring test context. */
    public void registerProperties(DynamicPropertyRegistry registry) {
        properties.forEach((name, value) -> registry.add(name, () -> value));
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            cleanup.run();
        }
    }

    static HazelcastTestCluster start(String clusterName, boolean container,
                                      Supplier<String> startup, Runnable cleanup) {
        try {
            return new HazelcastTestCluster(clusterName, startup.get(), container, cleanup);
        } catch (RuntimeException | Error failure) {
            cleanUpFailedStart(clusterName, cleanup, failure);
            throw failure;
        }
    }

    private static String uniqueName() {
        return "hazelcast-toolkit-test-" + UUID.randomUUID();
    }

    private static void cleanUpFailedStart(String clusterName, Runnable cleanup, Throwable failure) {
        // A stuck backend must not hold up the caller or keep the JVM alive.
        var task = new FutureTask<Void>(cleanup, null);
        try {
            var thread = new Thread(task, clusterName + "-failed-start-cleanup");
            thread.setDaemon(true);
            thread.start();
            task.get(FAILED_START_CLEANUP_SECONDS, SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            failure.addSuppressed(interrupted);
        } catch (ExecutionException cleanupFailure) {
            if (cleanupFailure.getCause() != failure) {
                failure.addSuppressed(cleanupFailure.getCause());
            }
        } catch (TimeoutException | RuntimeException | Error cleanupFailure) {
            if (cleanupFailure != failure) {
                failure.addSuppressed(cleanupFailure);
            }
        }
    }
}
