package sample.outage;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.config.NearCacheConfig;
import com.hazelcast.core.Hazelcast;
import sample.outage.NearCacheScenario.Trial;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in experiment only. Each arm owns a fresh member, writer, reader and relay. */
public final class ReconciliationExperiment {
    private ReconciliationExperiment() {}

    public static void main(String[] args) throws Exception {
        var provider = HazelcastClient.class.getProtectionDomain().getCodeSource().getLocation();
        assertThat(provider.getPath()).endsWith("/hazelcast-" + args[0] + ".jar");
        System.out.println("PROVIDER " + provider);
        checkPropertyRecognition();
        // Keep only provider diagnostics for repair. Their absence is not evidence of no scan.
        var logger = Logger.getLogger("com.hazelcast.internal.nearcache.impl.invalidation");
        var handler = new ConsoleHandler();
        handler.setLevel(Level.FINEST);
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.FINEST);
        logger.addHandler(handler);
        var arms = Arrays.stream(NearCacheScenario.Trial.values())
                .map(trial -> (Callable<NearCacheScenario.Observation>) () -> NearCacheScenario.run(trial))
                .toList();
        var pool = Executors.newFixedThreadPool(arms.size());
        try {
            for (var result : pool.invokeAll(arms)) result.get();
        } finally {
            pool.shutdownNow();
            logger.removeHandler(handler);
            handler.close();
        }
    }

    // Rejection demonstrates provider-side parsing, not that any particular scan completed.
    private static void checkPropertyRecognition() {
        String cluster = "reconciliation-probe-" + UUID.randomUUID();
        var member = Hazelcast.newHazelcastInstance(NearCacheScenario.memberConfig(cluster));
        try {
            int port = member.getCluster().getLocalMember().getAddress().getPort();
            reject(cluster, port, Trial.PERIOD, "Reconciliation interval");
            reject(cluster, port, Trial.TOLERANCE, "max-tolerated-miss-count");
        } finally {
            member.shutdown();
        }
    }

    private static void reject(String cluster, int port, String property, String diagnostic) {
        var config = NearCacheScenario.clientConfig(cluster, UUID.randomUUID().toString());
        config.getNetworkConfig().addAddress("127.0.0.1:" + port);
        config.addNearCacheConfig(new NearCacheConfig("book-titles"));
        config.setProperty(property, "-1");
        // A provider can log listener registration failure and still complete the remote get.
        var root = Logger.getLogger("");
        var rejection = new Handler() {
            volatile boolean observed;

            @Override
            public void publish(LogRecord record) {
                if (record.getMessage().contains(config.getInstanceName())) inspect(record.getThrown());
            }

            void inspect(Throwable cause) {
                while (cause != null) {
                    if (cause instanceof IllegalArgumentException && cause.getMessage().contains(diagnostic)) {
                        observed = true;
                    }
                    cause = cause.getCause();
                }
            }

            @Override public void flush() {}
            @Override public void close() {}
        };
        root.addHandler(rejection);
        try {
            var client = HazelcastClient.newHazelcastClient(config);
            try {
                client.getMap("book-titles").get("probe");
            } finally {
                client.shutdown();
            }
        } catch (RuntimeException failure) {
            rejection.inspect(failure);
            if (!rejection.observed) throw failure;
        } finally {
            root.removeHandler(rejection);
        }
        assertThat(rejection.observed).as("No provider rejection for %s", property).isTrue();
        System.out.println("REJECTED " + property + "=-1");
    }
}
