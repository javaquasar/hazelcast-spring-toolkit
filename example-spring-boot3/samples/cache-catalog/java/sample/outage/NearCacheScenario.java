package sample.outage;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.HazelcastClientOfflineException;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.config.Config;
import com.hazelcast.config.EvictionPolicy;
import com.hazelcast.config.MapConfig;
import com.hazelcast.config.NearCacheConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent.LifecycleState;
import com.hazelcast.map.IMap;
import com.hazelcast.nearcache.NearCacheStats;
import sample.catalog.TenantKey;

import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.hazelcast.core.LifecycleEvent.LifecycleState.CLIENT_CONNECTED;
import static com.hazelcast.core.LifecycleEvent.LifecycleState.CLIENT_DISCONNECTED;
import static org.assertj.core.api.Assertions.assertThat;

/** Test-only observation of tolerant reads. Strict reads use the uncached route throughout. */
public final class NearCacheScenario {
    private static final String MAP = "book-titles";
    private static final String UPDATE = TenantKey.of("tenant-a", "one");
    private static final String DELETE = TenantKey.of("tenant-a", "two");
    private static final String NEIGHBOR = TenantKey.of("tenant-b", "one");
    private static final String COLD = TenantKey.of("tenant-b", "cold");
    private static final String BEFORE_UPDATE = "original title";
    private static final String AFTER_UPDATE = "revised title";
    private static final String BEFORE_DELETE = "removed title";
    private static final String NEIGHBOR_VALUE = "other tenant title";
    private static final int WATCHDOG_SECONDS = 15;
    private static final int STABLE_SAMPLES = 3;

    private NearCacheScenario() {
    }

    public enum Status { CONVERGED, NOT_CONVERGED }

    public record Observation(Status status, int samples, int staleUpdate, int staleDelete,
                              int unavailableUpdate, int unavailableDelete) {
        public int freshUpdate() { return samples - staleUpdate - unavailableUpdate; }
        public int freshDelete() { return samples - staleDelete - unavailableDelete; }
    }

    public static Observation run() throws Exception {
        return run(null);
    }

    // The consumer baseline never sets either property or waits for a periodic scan.
    enum Trial {
        DEFAULTS(60, 10), ZERO_TOLERANCE(60, 0), SHORTER_PERIOD(30, 0), NO_PERIODIC_SCAN(0, 0);

        static final String PERIOD = "hazelcast.invalidation.reconciliation.interval.seconds";
        static final String TOLERANCE = "hazelcast.invalidation.max.tolerated.miss.count";
        final int seconds;
        final int misses;

        Trial(int seconds, int misses) {
            this.seconds = seconds;
            this.misses = misses;
        }

        void configure(ClientConfig reader) {
            reader.setProperty(PERIOD, Integer.toString(seconds));
            reader.setProperty(TOLERANCE, Integer.toString(misses));
        }

        void verifyInputs(ClientConfig reader) {
            assertThat(reader.getProperty(PERIOD)).isEqualTo(Integer.toString(seconds));
            assertThat(reader.getProperty(TOLERANCE)).isEqualTo(Integer.toString(misses));
        }
    }

    static Observation run(Trial trial) throws Exception {
        var log = new Observations();
        log.trial = trial;
        String clusterName = "near-cache-outage-" + log.id;
        var member = Hazelcast.newHazelcastInstance(memberConfig(clusterName));
        try {
            var local = member.getCluster().getLocalMember();
            int port = local.getAddress().getPort();
            var writerConfig = clientConfig(clusterName, "writer");
            writerConfig.getNetworkConfig().addAddress("127.0.0.1:" + port);
            var writer = HazelcastClient.newHazelcastClient(writerConfig);
            try (var relay = new LoopbackRelay(port)) {
                IMap<String, String> direct = writer.getMap(MAP);
                assertThat(writerConfig.getNearCacheConfigMap()).isEmpty();
                assertThat(direct.getLocalMapStats().getNearCacheStats()).isNull();
                assertFixtureConfig(member);
                direct.set(UPDATE, BEFORE_UPDATE);
                direct.set(DELETE, BEFORE_DELETE);
                direct.set(NEIGHBOR, NEIGHBOR_VALUE);
                assertThat(direct.get(COLD)).isNull();

                var readerConfig = clientConfig(clusterName, "reader");
                relay.route(readerConfig);
                readerConfig.getConnectionStrategyConfig().setReconnectMode(ReconnectMode.ASYNC);
                var nearCache = new NearCacheConfig(MAP).setInvalidateOnChange(true)
                        .setTimeToLiveSeconds(0).setMaxIdleSeconds(0);
                nearCache.getEvictionConfig().setEvictionPolicy(EvictionPolicy.NONE);
                readerConfig.addNearCacheConfig(nearCache);
                if (trial != null) trial.configure(readerConfig);
                var reader = HazelcastClient.newHazelcastClient(readerConfig);
                try {
                    if (trial != null) {
                        trial.verifyInputs(readerConfig);
                        log.record("reader=" + reader.getName() + " requestedSeconds=" + trial.seconds
                                + " requestedMisses=" + trial.misses);
                    }
                    log.record("versions member=" + local.getVersion()
                            + " client=" + HazelcastClient.class.getPackage().getImplementationVersion()
                            + " java=" + Runtime.version() + " memberId=" + local.getUuid()
                            + " direct=" + local.getAddress() + " relay=" + relay.address());
                    var strictConfig = clientConfig(clusterName, "uncached");
                    strictConfig.getNetworkConfig().addAddress("127.0.0.1:" + port);
                    var strict = HazelcastClient.newHazelcastClient(strictConfig);
                    try {
                        assertThat(strict.getLocalEndpoint().getUuid()).isNotIn(writer.getLocalEndpoint().getUuid(),
                                reader.getLocalEndpoint().getUuid());
                        assertThat(strictConfig.getNearCacheConfigMap()).isEmpty();
                        IMap<String, String> control = strict.getMap(MAP);
                        assertThat(control.getLocalMapStats().getNearCacheStats()).isNull();
                        return observe(member, local.getUuid(), writer, control, reader, readerConfig, relay, log);
                    } finally {
                        strict.shutdown();
                    }
                } finally {
                    reader.shutdown();
                }
            } finally {
                writer.shutdown();
            }
        } finally {
            member.shutdown();
        }
    }

    private static Observation observe(HazelcastInstance member, UUID memberId, HazelcastInstance writer,
                                IMap<String, String> direct, HazelcastInstance reader, ClientConfig readerConfig,
                                LoopbackRelay relay, Observations log) throws Exception {
        var readerEvents = new Events("reader", log);
        var writerEvents = new Events("writer", log);
        var readerListener = reader.getLifecycleService().addLifecycleListener(event -> readerEvents.add(event.getState()));
        var writerListener = writer.getLifecycleService().addLifecycleListener(event -> writerEvents.add(event.getState()));
        try {
            IMap<String, String> cached = reader.getMap(MAP);
            var effective = readerConfig.getNearCacheConfig(MAP);
            assertThat(effective.getName()).isEqualTo(cached.getName());
            assertThat(effective.isInvalidateOnChange()).isTrue();
            assertThat(effective.getTimeToLiveSeconds()).isZero();
            assertThat(effective.getMaxIdleSeconds()).isZero();
            assertThat(effective.getEvictionConfig().getEvictionPolicy()).isEqualTo(EvictionPolicy.NONE);
            var stats = cached.getLocalMapStats().getNearCacheStats();
            assertThat(stats).as("reader Near Cache stats").isNotNull();
            warm(cached, stats, UPDATE, BEFORE_UPDATE, "update", log);
            warm(cached, stats, DELETE, BEFORE_DELETE, "delete", log);
            warm(cached, stats, NEIGHBOR, NEIGHBOR_VALUE, "neighbor", log);
            assertThat(reader.getCluster().getMembers()).extracting(m -> m.getUuid()).containsExactly(memberId);
            UUID readerId = reader.getLocalEndpoint().getUuid();
            long opened = relay.openedConnections();
            long rejected = relay.rejectedConnections();
            assertThat(opened).as("initial connection traversed relay").isPositive();

            log.record("blocking relay opened=" + opened + " rejected=" + rejected);
            relay.block();
            readerEvents.await(CLIENT_DISCONNECTED);
            requireRejectedRetry(relay, rejected);
            requireRejectedRetry(relay, relay.rejectedConnections());
            readerEvents.requireQuiet();
            assertThat(relay.openedConnections()).isEqualTo(opened);
            long coldHits = stats.getHits();
            var cold = probe(cached, COLD);
            log.record("isolation cold reader=" + cold + " relayRejected=" + relay.rejectedConnections());
            assertThat(cold.offline()).as("uncached reader key must not reach the live member").isTrue();
            assertThat(stats.getHits()).isEqualTo(coldHits);
            assertThat(direct.get(UPDATE)).isEqualTo(BEFORE_UPDATE);
            assertThat(direct.get(DELETE)).isEqualTo(BEFORE_DELETE);
            assertThat(direct.get(NEIGHBOR)).isEqualTo(NEIGHBOR_VALUE);
            requireContinuity(member, memberId, writer, writerEvents);
            readerEvents.requireQuiet();

            IMap<String, String> mutations = writer.getMap(MAP);
            String updated = mutations.put(UPDATE, AFTER_UPDATE);
            log.updateAck = System.nanoTime();
            log.record("update acknowledged previous=" + updated);
            assertThat(updated).isEqualTo(BEFORE_UPDATE);
            String removed = mutations.remove(DELETE);
            log.deleteAck = System.nanoTime();
            log.record("delete acknowledged previous=" + removed);
            assertThat(removed).isEqualTo(BEFORE_DELETE);
            requireDirectState(direct);
            sample("offline", cached, stats, log);
            readerEvents.requireQuiet();
            requireContinuity(member, memberId, writer, writerEvents);
            assertThat(relay.openedConnections()).isEqualTo(opened);

            log.record("reopening relay");
            relay.reopen();
            log.reconnect = readerEvents.await(CLIENT_CONNECTED);
            var first = sample("first", cached, stats, log);
            assertThat(relay.openedConnections()).as("reconnect traversed a new relay connection")
                    .isGreaterThan(opened);
            log.record("reconnect routing proved opened=" + relay.openedConnections()
                    + " rejected=" + relay.rejectedConnections());
            assertThat(reader.getLocalEndpoint().getUuid()).isEqualTo(readerId);
            requireDirectState(direct);
            var result = observeConvergence(first, direct, cached, stats, readerEvents, log);
            requireDirectState(direct);
            requireContinuity(member, memberId, writer, writerEvents);
            assertThat(direct.getLocalMapStats().getNearCacheStats()).isNull();
            readerEvents.requireQuiet();
            log.record("verified direct route: updated, absent, neighbor intact; " + result);
            return result;
        } finally {
            reader.getLifecycleService().removeLifecycleListener(readerListener);
            writer.getLifecycleService().removeLifecycleListener(writerListener);
        }
    }

    private static void requireRejectedRetry(LoopbackRelay relay, long rejected) throws InterruptedException {
        assertThat(relay.awaitRejectionAfter(rejected, WATCHDOG_SECONDS, TimeUnit.SECONDS))
                .as("blocked relay must reject a new reader connection, not permit direct reconnect").isTrue();
    }

    private static Observation observeConvergence(Reading first, IMap<String, String> direct, IMap<String, String> cached,
                                           NearCacheStats stats, Events readerEvents, Observations log)
            throws InterruptedException {
        boolean diagnostic = log.trial != null;
        long cutoff = log.reconnect + TimeUnit.SECONDS.toNanos(diagnostic ? 130 : WATCHDOG_SECONDS);
        int consecutive = first.agrees() ? 1 : 0;
        while ((diagnostic || consecutive < STABLE_SAMPLES) && System.nanoTime() < cutoff) {
            readerEvents.requireQuiet(diagnostic ? 500 : 100);
            if (!diagnostic && System.nanoTime() >= cutoff) {
                break;
            }
            var current = sample("poll", cached, stats, log);
            requireDirectState(direct);
            consecutive = current.agrees() ? consecutive + 1 : 0;
        }
        readerEvents.requireQuiet();
        boolean converged = consecutive >= STABLE_SAMPLES;
        log.record("observation end converged=" + converged + " consecutive=" + consecutive
                + " staleUpdate=" + log.staleUpdate + " staleDelete=" + log.staleDelete
                + " failedUpdate=" + log.failedUpdate + " failedDelete=" + log.failedDelete
                + " firstUpdateAgreement=" + log.offsets(log.firstUpdateAgreement)
                + " firstDeleteAgreement=" + log.offsets(log.firstDeleteAgreement)
                + " updateDiverged=" + log.updateDiverged + " deleteDiverged=" + log.deleteDiverged);
        return log.result(consecutive);
    }

    private static Reading sample(String phase, IMap<String, String> cached, NearCacheStats stats, Observations log) {
        var update = read(phase, "update", cached, UPDATE, stats, log);
        var delete = read(phase, "delete", cached, DELETE, stats, log);
        var neighbor = read(phase, "neighbor", cached, NEIGHBOR, stats, log);
        assertThat(update.offline() || BEFORE_UPDATE.equals(update.value()) || AFTER_UPDATE.equals(update.value()))
                .as("unexpected update value: %s", update).isTrue();
        assertThat(delete.offline() || delete.value() == null || BEFORE_DELETE.equals(delete.value()))
                .as("unexpected deletion value: %s", delete).isTrue();
        if (!phase.equals("offline") || !neighbor.offline()) {
            assertThat(neighbor.value()).as("untouched tenant neighbor").isEqualTo(NEIGHBOR_VALUE);
        }
        boolean updated = !update.offline() && AFTER_UPDATE.equals(update.value());
        boolean deleted = !delete.offline() && delete.value() == null;
        log.count(phase, update, delete, updated, deleted);
        return new Reading(updated && deleted);
    }

    private static Probe read(String phase, String keyName, IMap<String, String> cached, String key,
                              NearCacheStats stats, Observations log) {
        long hits = stats.getHits();
        var result = probe(cached, key);
        log.recordAt(result.at(), phase + " key=" + keyName + " value=" + result
                + " hitDelta=" + (stats.getHits() - hits));
        return result;
    }

    private static Probe probe(IMap<String, String> map, String key) {
        try {
            return new Probe(map.get(key), false, System.nanoTime());
        } catch (HazelcastClientOfflineException offline) {
            return new Probe(null, true, System.nanoTime());
        }
    }

    private static void warm(IMap<String, String> cached, NearCacheStats stats, String key, String value,
                             String keyName, Observations log) {
        assertThat(cached.get(key)).isEqualTo(value);
        long hits = stats.getHits();
        assertThat(cached.get(key)).isEqualTo(value);
        long delta = stats.getHits() - hits;
        log.record("warm key=" + keyName + " value=" + value + " hitDelta=" + delta);
        assertThat(delta).as("warm %s must hit Near Cache", keyName).isEqualTo(1);
    }

    private static void requireDirectState(IMap<String, String> direct) {
        requireDirectValues(direct.get(UPDATE), direct.get(DELETE), direct.get(NEIGHBOR));
    }

    static void requireDirectValues(String update, String deletion, String neighbor) {
        assertThat(update).as("direct update").isEqualTo(AFTER_UPDATE);
        assertThat(deletion).as("direct deletion").isNull();
        assertThat(neighbor).as("direct neighbor").isEqualTo(NEIGHBOR_VALUE);
    }

    private static void requireContinuity(HazelcastInstance member, UUID memberId, HazelcastInstance writer,
                                          Events writerEvents) {
        assertThat(member.getCluster().getMembers()).extracting(m -> m.getUuid()).containsExactly(memberId);
        assertThat(writer.getCluster().getMembers()).extracting(m -> m.getUuid()).containsExactly(memberId);
        assertThat(writer.getLifecycleService().isRunning()).isTrue();
        writerEvents.requireQuiet();
    }

    static ClientConfig clientConfig(String cluster, String name) {
        var config = new ClientConfig().setClusterName(cluster).setInstanceName(cluster + "-" + name);
        config.setProperty("hazelcast.client.invocation.timeout.seconds", "3");
        config.getNetworkConfig().setSmartRouting(false).setConnectionTimeout(1_000)
                .getAutoDetectionConfig().setEnabled(false);
        config.getConnectionStrategyConfig().getConnectionRetryConfig()
                .setClusterConnectTimeoutMillis(30_000).setInitialBackoffMillis(100).setMaxBackoffMillis(300);
        return config;
    }

    static Config memberConfig(String cluster) {
        var config = new Config().setClusterName(cluster).setInstanceName(cluster);
        config.setProperty("hazelcast.map.invalidation.batch.enabled", "false");
        config.setProperty("hazelcast.socket.bind.any", "false");
        config.addMapConfig(new MapConfig(MAP).setTimeToLiveSeconds(0).setMaxIdleSeconds(0));
        var network = config.getNetworkConfig().setPort(0);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        return config;
    }

    private static void assertFixtureConfig(HazelcastInstance member) {
        var config = member.getConfig().findMapConfig(MAP);
        assertThat(config.getTimeToLiveSeconds()).isZero();
        assertThat(config.getMaxIdleSeconds()).isZero();
        assertThat(config.getEvictionConfig().getEvictionPolicy()).isEqualTo(EvictionPolicy.NONE);
        assertThat(config.getMapStoreConfig() == null || !config.getMapStoreConfig().isEnabled()).isTrue();
    }

    private record Reading(boolean agrees) {
    }

    record Probe(String value, boolean offline, long at) {
        @Override
        public String toString() {
            return offline ? "HazelcastClientOfflineException" : String.valueOf(value);
        }
    }

    private record Event(LifecycleState state, long at) {
    }

    private static final class Events {
        private final LinkedBlockingQueue<Event> queue = new LinkedBlockingQueue<>();
        private final String route;
        private final Observations log;

        Events(String route, Observations log) {
            this.route = route;
            this.log = log;
        }

        void add(LifecycleState state) {
            long at = System.nanoTime();
            log.recordAt(at, route + " lifecycle=" + state);
            queue.add(new Event(state, at));
        }

        long await(LifecycleState state) throws InterruptedException {
            var event = queue.poll(WATCHDOG_SECONDS, TimeUnit.SECONDS);
            assertThat(event).as("%s lifecycle expected %s", route, state).isNotNull();
            assertThat(event.state()).as("%s lifecycle order", route).isEqualTo(state);
            return event.at();
        }

        void requireQuiet() {
            assertThat(queue.poll()).as("%s unexpected lifecycle event", route).isNull();
        }

        void requireQuiet(long millis) throws InterruptedException {
            assertThat(queue.poll(millis, TimeUnit.MILLISECONDS)).as("%s unexpected lifecycle event", route).isNull();
        }
    }

    static final class Observations {
        private Trial trial;
        private final UUID id = UUID.randomUUID();
        private final long start = System.nanoTime();
        private volatile long updateAck;
        private volatile long deleteAck;
        private volatile long reconnect;
        private long firstUpdateAgreement;
        private long firstDeleteAgreement;
        private int staleUpdate;
        private int staleDelete;
        private int failedUpdate;
        private int failedDelete;
        private boolean updateDiverged;
        private boolean deleteDiverged;

        private int samples;

        Observation result(int consecutive) {
            return new Observation(consecutive >= STABLE_SAMPLES ? Status.CONVERGED : Status.NOT_CONVERGED,
                    samples, staleUpdate, staleDelete, failedUpdate, failedDelete);
        }

        void count(String phase, Probe update, Probe delete, boolean updated, boolean deleted) {
            if (phase.equals("offline")) return;
            samples++;
            if (update.offline()) {
                failedUpdate++;
            } else if (!updated) {
                staleUpdate++;
            } else if (firstUpdateAgreement == 0) {
                firstUpdateAgreement = update.at();
            }
            if (delete.offline()) {
                failedDelete++;
            } else if (!deleted) {
                staleDelete++;
            } else if (firstDeleteAgreement == 0) {
                firstDeleteAgreement = delete.at();
            }
            updateDiverged |= firstUpdateAgreement != 0 && !updated && !update.offline();
            deleteDiverged |= firstDeleteAgreement != 0 && !deleted && !delete.offline();
        }

        void record(String message) {
            recordAt(System.nanoTime(), message);
        }

        void recordAt(long at, String message) {
            String label = trial == null ? "B3_NEAR_CACHE" : "RECONCILIATION trial=" + trial;
            System.out.printf("%s run=%s %s %s%n", label, id, offsets(at), message);
        }

        String offsets(long at) {
            return "elapsedNs=" + offset(at, start) + " sinceUpdateAckNs=" + offset(at, updateAck)
                    + " sinceDeleteAckNs=" + offset(at, deleteAck) + " sinceReconnectNs=" + offset(at, reconnect);
        }

        private static String offset(long at, long origin) {
            return at == 0 || origin == 0 ? "n/a" : Long.toString(at - origin);
        }
    }
}
