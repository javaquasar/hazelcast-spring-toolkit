package sample.outage;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.HazelcastClientOfflineException;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.config.EvictionPolicy;
import com.hazelcast.config.ListenerConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent.LifecycleState;
import com.hazelcast.core.LifecycleListener;
import com.hazelcast.map.IMap;
import com.hazelcast.nearcache.NearCacheStats;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.NearCacheProperties;
import sample.catalog.TenantKey;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.hazelcast.core.LifecycleEvent.LifecycleState.CLIENT_CONNECTED;
import static com.hazelcast.core.LifecycleEvent.LifecycleState.CLIENT_DISCONNECTED;
import static org.assertj.core.api.Assertions.assertThat;

/** Test-only comparison of local TTL with an otherwise identical outage control. */
public final class LocalExpiryScenario {
    private static final String MAP = "book-titles";
    private static final String UPDATE = TenantKey.of("tenant-a", "one");
    private static final String DELETE = TenantKey.of("tenant-a", "two");
    private static final String NEIGHBOR = TenantKey.of("tenant-b", "one");
    private static final String COLD = TenantKey.of("tenant-b", "cold");
    private static final String ORIGINAL = "original title";
    private static final String REVISED = "revised title";
    private static final String REMOVED = "removed title";
    private static final String UNCHANGED = "other tenant title";
    private static final String BATCH = "hazelcast.map.invalidation.batch.enabled";
    private static final int TTL = 5;
    private static final int WINDOW = 7;

    private LocalExpiryScenario() {
    }

    public static String run() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(75);
        runCase("connected", 0, false, false, deadline);
        runCase("connected-hot", TTL, false, true, deadline);
        for (int attempt = 1; attempt <= 2; attempt++) {
            runCase("outage-no-ttl-" + attempt, 0, true, false, deadline);
            runCase("outage-ttl-" + attempt, TTL, true, false, deadline);
        }
        requireTime(deadline);
        return "connected=verified isolated=true direct=verified ttlSeconds=5 expiry=verified";
    }

    private static ClientConfig readerConfig(String cluster, int ttl, LoopbackRelay relay) {
        var properties = new HzToolkitProperties();
        properties.getInstance().setMode(HzToolkitProperties.Instance.Mode.CLIENT);
        properties.getNearCache().setEnabled(true);
        var rule = new NearCacheProperties.MapSettings();
        rule.setTimeToLiveSeconds(ttl);
        rule.setMaxIdleSeconds(0);
        rule.setInvalidateOnChange(true);
        rule.getEviction().setPolicy(EvictionPolicy.NONE);
        properties.getNearCache().getMaps().put(MAP, rule);
        // String keys and values only: there are no Compact packages to scan.
        var factory = new HazelcastClientFactory(null, properties, List.of());
        var config = factory.createClientConfig(cluster + "-cached", cluster, List.of(relay.address()), false, null);
        config.setProperty("hazelcast.client.invocation.timeout.seconds", "3");
        config.getNetworkConfig().setConnectionTimeout(1_000);
        config.getConnectionStrategyConfig().setReconnectMode(ReconnectMode.ASYNC)
                .getConnectionRetryConfig().setClusterConnectTimeoutMillis(5_000)
                .setInitialBackoffMillis(100).setMaxBackoffMillis(300);
        config.setProperty(NearCacheScenario.Trial.PERIOD, "0");
        config.setProperty(NearCacheScenario.Trial.TOLERANCE, "10");
        relay.route(config);
        return config;
    }

    private static void runCase(String label, int ttl, boolean outage, boolean hot, long deadline) throws Exception {
        runCase(label, ttl, outage, hot, deadline, relay -> {});
    }

    interface WarmControl {
        void exercise(LoopbackRelay relay) throws Exception;
    }

    record Window(long original, long current) {
        void verify(boolean outage) {
            assertThat(original != current).as("inconclusive: reader pair %s -> %s, outage=%s",
                    original, current, outage).isEqualTo(outage);
        }
    }

    static Window runCase(String label, int ttl, boolean outage, boolean hot, long deadline, WarmControl control)
            throws Exception {
        requireTime(deadline);
        var log = new Log(label, UUID.randomUUID(), System.nanoTime());
        String cluster = "local-expiry-" + log.id();
        var member = Hazelcast.newHazelcastInstance(NearCacheScenario.memberConfig(cluster));
        try {
            var local = member.getCluster().getLocalMember();
            int port = local.getAddress().getPort();
            var memberConfig = member.getConfig().findMapConfig(MAP);
            assertThat(memberConfig.getTimeToLiveSeconds()).isZero();
            assertThat(memberConfig.getMaxIdleSeconds()).isZero();
            assertThat(memberConfig.getEvictionConfig().getEvictionPolicy()).isEqualTo(EvictionPolicy.NONE);
            assertThat(memberConfig.getMapStoreConfig() == null || !memberConfig.getMapStoreConfig().isEnabled())
                    .isTrue();
            assertThat(member.getConfig().getProperty(BATCH)).isEqualTo("false");
            var writerConfig = NearCacheScenario.clientConfig(cluster, "direct");
            writerConfig.getNetworkConfig().addAddress("127.0.0.1:" + port);
            writerConfig.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(5_000);
            var relay = new LoopbackRelay(port);
            var writerEvents = new Events(log, "direct", writerConfig, relay);
            Window window;
            try (relay; var owner = new ClientOwner(HazelcastClient.newHazelcastClient(writerConfig), writerEvents)) {
                var writer = owner.client();
                writerEvents.awaitInitialConnection();
                var writerId = writer.getLocalEndpoint().getUuid();
                IMap<String, String> direct = writer.getMap(MAP);
                IMap<String, String> memberMap = member.getMap(MAP);
                assertThat(writerConfig.getNearCacheConfigMap()).isEmpty();
                assertThat(direct.getLocalMapStats().getNearCacheStats()).isNull();
                direct.set(UPDATE, ORIGINAL);
                direct.set(DELETE, REMOVED);
                direct.set(NEIGHBOR, UNCHANGED);

                var readerConfig = readerConfig(cluster, ttl, relay);
                var readerEvents = new Events(log, "reader", readerConfig, relay);
                try (var cachedOwner = new ClientOwner(HazelcastClient.newHazelcastClient(readerConfig), readerEvents)) {
                    var reader = cachedOwner.client();
                    readerEvents.awaitInitialConnection();
                    IMap<String, String> cached = reader.getMap(MAP);
                    var effective = readerConfig.getNearCacheConfig(cached.getName());
                    assertThat(effective.getTimeToLiveSeconds()).isEqualTo(ttl);
                    assertThat(effective.getMaxIdleSeconds()).isZero();
                    assertThat(effective.isInvalidateOnChange()).isTrue();
                    assertThat(effective.getEvictionConfig().getEvictionPolicy()).isEqualTo(EvictionPolicy.NONE);
                    assertThat(readerConfig.getProperty(NearCacheScenario.Trial.PERIOD)).isEqualTo("0");
                    assertThat(readerConfig.getProperty(NearCacheScenario.Trial.TOLERANCE)).isEqualTo("10");
                    var stats = cached.getLocalMapStats().getNearCacheStats();
                    assertThat(stats).isNotNull();
                    var readerId = reader.getLocalEndpoint().getUuid();
                    assertThat(readerId).isNotEqualTo(writer.getLocalEndpoint().getUuid());
                    assertThat(reader.getCluster().getMembers()).extracting(m -> m.getUuid()).containsExactly(local.getUuid());
                    log.at("config provider=" + local.getVersion() + " ttl=" + ttl + " idle=0 eviction=NONE"
                            + " invalidate=true reconciliation=0 missTolerance=10 memberTtl=0 memberIdle=0"
                            + " memberEviction=NONE loader=false batching=false directNearCache=false"
                            + " member=" + local.getUuid() + " reader=" + readerId + " relay=" + relay.address());

                    warm(cached, stats, UPDATE, ORIGINAL, log);
                    if (!hot) warm(cached, stats, DELETE, REMOVED, log);
                    assertThat(stats.getOwnedEntryCount()).isEqualTo(hot ? 1 : 2);
                    long warmInvalidations = stats.getInvalidationRequests();
                    long opened = relay.openedConnections();
                    assertThat(opened).isPositive();
                    long original = relay.checkpoint("BASE", endpoint(member, readerId));
                    control.exercise(relay);
                    if (outage) {
                        long rejected = relay.rejectedConnections();
                        log.at("blocking relay opened=" + opened + " rejected=" + rejected);
                        relay.block(original);
                        readerEvents.await(CLIENT_DISCONNECTED);
                        assertThat(relay.awaitRejectionAfter(rejected, 2, TimeUnit.SECONDS)).isTrue();
                        var cold = read(cached, stats, COLD, "offline-cold", log);
                        assertThat(cold.offline()).as("cold read must not bypass the blocked relay").isTrue();
                        assertThat(cold.delta().hits()).isZero();
                        requireDirect(direct, memberMap, false, log);
                    }
                    if (!hot) {
                        String previous = direct.put(UPDATE, REVISED);
                        log.at("update-ack previous=" + previous);
                        assertThat(previous).isEqualTo(ORIGINAL);
                        previous = direct.remove(DELETE);
                        log.at("delete-ack previous=" + previous);
                        assertThat(previous).isEqualTo(REMOVED);
                    }
                    requireDirect(direct, memberMap, !hot, log);
                    if (outage) {
                        read(cached, stats, UPDATE, "offline", log);
                        read(cached, stats, DELETE, "offline", log);
                        readerEvents.requireQuiet();
                        writerEvents.requireQuiet();
                        assertThat(relay.openedConnections()).isEqualTo(opened);
                        log.at("isolated rejected=" + relay.rejectedConnections() + " reopening relay");
                        relay.reopen();
                        readerEvents.await(CLIENT_CONNECTED);
                    }
                    observe(cached, stats, direct, memberMap, ttl, hot, outage, deadline, log);
                    requireDirect(direct, memberMap, !hot, log);
                    if (!outage && !hot) {
                        long invalidations = stats.getInvalidationRequests() - warmInvalidations;
                        log.at("connected-invalidation-control requests=" + invalidations);
                        assertThat(invalidations).as("connected invalidations for update and deletion").isGreaterThanOrEqualTo(2);
                    }
                    direct.set(COLD, cluster);
                    assertThat(cached.get(COLD)).as("live reader sentinel").isEqualTo(cluster);
                    assertThat(writer.getLocalEndpoint().getUuid()).isEqualTo(writerId);
                    assertThat(reader.getLocalEndpoint().getUuid()).isEqualTo(readerId);
                    assertThat(reader.getCluster().getMembers()).extracting(m -> m.getUuid()).containsExactly(local.getUuid());
                    assertThat(member.getCluster().getMembers()).extracting(m -> m.getUuid()).containsExactly(local.getUuid());
                    assertThat(writer.getCluster().getMembers()).extracting(m -> m.getUuid()).containsExactly(local.getUuid());
                    long current = relay.checkpoint("END", endpoint(member, readerId));
                    window = new Window(original, current);
                    window.verify(outage);
                }
            } finally {
                for (String event : relay.history()) {
                    System.out.println("EXPIRY_TRACE case=" + label + " run=" + log.id()
                            + " invocation=" + System.getProperty("freshness.run", "local") + " " + event);
                }
            }
            return window;
        } catch (Exception | AssertionError failure) {
            log.at("failed reason=" + failure.getMessage());
            throw failure;
        } finally {
            member.shutdown();
        }
    }

    private static InetSocketAddress endpoint(HazelcastInstance member, UUID readerId) {
        var matches = member.getClientService().getConnectedClients().stream()
                .filter(client -> readerId.equals(client.getUuid())).toList();
        assertThat(matches).as("inconclusive: member-side reader identity").hasSize(1);
        return matches.get(0).getSocketAddress();
    }

    private record ClientOwner(HazelcastInstance client, Events events) implements AutoCloseable {
        @Override public void close() throws InterruptedException {
            events.beginShutdown();
            client.shutdown();
            events.requireDrained();
        }
    }

    private static void observe(IMap<String, String> cached, NearCacheStats stats,
                                IMap<String, String> direct, IMap<String, String> member,
                                int ttl, boolean hot, boolean outage, long deadline, Log log) throws InterruptedException {
        boolean expiry = ttl > 0;
        var update = new KeyEvidence(hot ? ORIGINAL : REVISED);
        var deletion = new KeyEvidence(null);
        int keys = hot ? 1 : 2;
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(outage || hot ? WINDOW : 3);
        int consecutive = 0;
        boolean attributed = false;
        boolean stable = false;
        boolean diverged = false;
        long lastExpirations = 0;
        boolean first = true;
        var initial = Stats.capture(stats);
        while (true) {
            requireTime(deadline);
            String phase = first ? "first" : "poll";
            var updated = read(cached, stats, UPDATE, phase, log);
            var deleted = hot ? null : read(cached, stats, DELETE, phase, log);
            var delta = Stats.capture(stats).since(initial);
            if (first && expiry) {
                updated.requireInitialHit(UPDATE, ORIGINAL, stats.getExpirations());
                if (!hot) deleted.requireInitialHit(DELETE, REMOVED, stats.getExpirations());
                assertThat(stats.getOwnedEntryCount()).as("inconclusive: warm entries after first reads").isEqualTo(keys);
            }
            if (delta.expirations() != lastExpirations) {
                log.at("expiration-observed totalDelta=" + delta.expirations());
                lastExpirations = delta.expirations();
            }
            boolean agrees = update.record(updated, expiry, !attributed, UPDATE, log);
            if (!hot) agrees &= deletion.record(deleted, expiry, !attributed, DELETE, log);
            int refetches = (update.refetched ? 1 : 0) + (deletion.refetched ? 1 : 0);
            if (expiry && !attributed && refetches == keys) {
                requireExpiry(keys, refetches, delta.expirations(), delta.invalidations(), delta.evictions());
                attributed = true;
                log.at("expiry-attributed keys=" + keys + " delta=" + delta);
            }
            diverged |= stable && !agrees;
            consecutive = agrees && (!expiry || attributed) ? consecutive + 1 : 0;
            if (!stable && consecutive >= 3) {
                stable = true;
                log.at("first-stable-agreement");
            }
            if (first) requireDirect(direct, member, !hot, log);
            first = false;
            if (System.nanoTime() >= end) break;
            Thread.sleep(100);
        }
        var delta = Stats.capture(stats).since(initial);
        log.at("observation-end stable=" + stable + " diverged=" + diverged + " consecutive=" + consecutive
                + " update=" + update + " delete=" + deletion + " delta=" + delta);
        if (expiry && !attributed) {
            requireExpiry(keys, (update.refetched ? 1 : 0) + (deletion.refetched ? 1 : 0),
                    delta.expirations(), delta.invalidations(), delta.evictions());
            throw new AssertionError("inconclusive: no attributed expiry during observation");
        }
        if (expiry || !outage) {
            assertThat(stable && !diverged && !update.diverged && !deletion.diverged && consecutive >= 3)
                    .as("inconclusive: no sustained agreement through observation end").isTrue();
        }
    }

    private static void requireTime(long deadline) {
        assertThat(System.nanoTime() - deadline).as("inconclusive: expiry scenario watchdog").isNegative();
    }

    private static void warm(IMap<String, String> cached, NearCacheStats stats, String key, String value, Log log) {
        log.at("fill-start key=" + key);
        assertThat(cached.get(key)).isEqualTo(value);
        log.at("fill-end key=" + key);
        read(cached, stats, key, "warm", log).requireInitialHit(key, value, stats.getExpirations());
    }

    private static Read read(IMap<String, String> cached, NearCacheStats stats, String key, String phase, Log log) {
        var before = Stats.capture(stats);
        String value = null;
        boolean offline = false;
        try {
            value = cached.get(key);
        } catch (HazelcastClientOfflineException unavailable) {
            offline = true;
        }
        var reading = new Read(value, offline, Stats.capture(stats).since(before));
        log.at(phase + " key=" + key + " " + reading);
        if (!offline && UPDATE.equals(key)) requireValue(ORIGINAL, REVISED, value);
        if (!offline && DELETE.equals(key)) requireValue(REMOVED, null, value);
        return reading;
    }

    static void requireValue(String original, String revised, String actual) {
        assertThat(original.equals(actual) || Objects.equals(revised, actual))
                .as("unexpected cached title: %s", actual).isTrue();
    }

    private static void requireDirect(IMap<String, String> direct, IMap<String, String> member, boolean revised, Log log) {
        for (var map : List.of(direct, member)) {
            String update = map.get(UPDATE);
            String deleted = map.get(DELETE);
            String neighbor = map.get(NEIGHBOR);
            log.at("route=" + (map == direct ? "direct" : "member") + " update=" + update
                    + " delete=" + deleted + " neighbor=" + neighbor);
            assertThat(update).isEqualTo(revised ? REVISED : ORIGINAL);
            assertThat(deleted).isEqualTo(revised ? null : REMOVED);
            assertThat(neighbor).isEqualTo(UNCHANGED);
        }
    }

    static void requireInitialHit(String key, String expected, String value, boolean offline,
                                  long hits, long misses, long expirations) {
        assertThat(!offline && expected.equals(value) && hits == 1 && misses == 0 && expirations == 0)
                .as("inconclusive: %s must still be a local hit before expiry", key).isTrue();
    }

    static void requireExpiry(int keys, int refetches, long expirations, long invalidations, long evictions) {
        // On the tested heap providers both on-read and background expiry invalidate
        // once per expired entry. An extra request could be a competing invalidation.
        assertThat(refetches == keys && expirations == keys && invalidations == expirations && evictions == 0)
                .as("inconclusive: keys=%s refetches=%s expirations=%s invalidations=%s evictions=%s",
                        keys, refetches, expirations, invalidations, evictions).isTrue();
    }

    static final class KeyEvidence {
        private final String expected;
        private boolean refetched;
        int demandExpiry;
        private int stale;
        private int offline;
        private boolean agreed;
        boolean diverged;

        KeyEvidence(String expected) {
            this.expected = expected;
        }

        boolean record(Read reading, boolean expiry, boolean proving, String key, Log log) {
            if (reading.offline()) {
                offline++;
                diverged |= agreed;
                assertThat(expiry && !refetched).as("inconclusive: %s unavailable before expiry proof", key).isFalse();
                return false;
            }
            boolean fresh = Objects.equals(expected, reading.value());
            if (!fresh) stale++;
            diverged |= agreed && !fresh;
            agreed |= fresh;
            if (expiry && proving && reading.delta().hits() == 0) {
                var delta = reading.delta();
                boolean demand = delta.misses() == 0 && delta.expirations() == 1 && delta.invalidations() == 1;
                assertThat(!refetched && fresh && (delta.misses() > 0 || demand))
                        .as("inconclusive: %s requires one evidenced fresh refetch before attribution", key).isTrue();
                refetched = true;
                if (demand) demandExpiry++;
                log.at("first-refetch key=" + key + " demandExpiry=" + demand);
            }
            return fresh;
        }

        @Override
        public String toString() {
            return "refetched=" + refetched + ",demandExpiry=" + demandExpiry + ",stale=" + stale
                    + ",offline=" + offline + ",diverged=" + diverged;
        }
    }

    record Stats(long hits, long misses, long expirations, long invalidations, long evictions) {
        static Stats capture(NearCacheStats stats) {
            return new Stats(stats.getHits(), stats.getMisses(), stats.getExpirations(),
                    stats.getInvalidationRequests(), stats.getEvictions());
        }

        Stats since(Stats before) {
            return new Stats(hits - before.hits, misses - before.misses, expirations - before.expirations,
                    invalidations - before.invalidations, evictions - before.evictions);
        }
    }

    record Read(String value, boolean offline, Stats delta) {
        void requireInitialHit(String key, String expected, long expirations) {
            LocalExpiryScenario.requireInitialHit(key, expected, value, offline, delta.hits(), delta.misses(), expirations);
        }
    }

    record Event(LifecycleState state, long at) {}

    record Events(Log log, String route, LoopbackRelay relay, LinkedBlockingQueue<Event> queue) {
        Events(Log log, String route, ClientConfig config, LoopbackRelay relay) {
            this(log, route, relay, new LinkedBlockingQueue<>());
            config.addListenerConfig(new ListenerConfig((LifecycleListener) e -> add(e.getState())));
        }

        void awaitInitialConnection() throws InterruptedException {
            var first = queue.poll(5, TimeUnit.SECONDS);
            assertThat(first).as("%s initial connection", route).isNotNull();
            assertThat(first.state()).isEqualTo(CLIENT_CONNECTED);
            log.at(first.at(), route + " initial=CLIENT_CONNECTED");
        }

        synchronized void add(LifecycleState state) {
            if (state == CLIENT_CONNECTED || state == CLIENT_DISCONNECTED || state == LifecycleState.SHUTTING_DOWN) {
                relay.trace(route + " " + state);
                queue.add(new Event(state, System.nanoTime()));
            }
        }

        void await(LifecycleState expected) throws InterruptedException {
            var event = queue.poll(2, TimeUnit.SECONDS);
            assertThat(event).as("%s lifecycle expected %s", route, expected).isNotNull();
            log.at(event.at(), route + " lifecycle=" + event.state());
            assertThat(event.state()).isEqualTo(expected);
        }

        void requireQuiet() {
            assertThat(queue.peek()).as("unexpected %s lifecycle event", route).isNull();
        }

        synchronized void beginShutdown() {
            relay.trace(route + " STOP");
            queue.add(new Event(null, System.nanoTime()));
        }

        void requireDrained() throws InterruptedException {
            // Shutdown drains the client's serialized callbacks. An earlier disconnect cannot
            // disappear just because it had not reached the listener at the last map read.
            var boundary = queue.poll();
            assertThat(boundary).as("missing %s stop", route).isNotNull();
            assertThat(boundary.state()).as("unexpected %s lifecycle event", route).isNull();
            var next = queue.poll(2, TimeUnit.SECONDS);
            assertThat(next).as("inconclusive: %s shutdown boundary", route).isNotNull();
            assertThat(next.state()).as("unexpected %s lifecycle event", route).isEqualTo(LifecycleState.SHUTTING_DOWN);
            var teardown = queue.poll();
            if (teardown != null) {
                assertThat(teardown.state()).as("unexpected %s teardown", route).isEqualTo(CLIENT_DISCONNECTED);
            }
            requireQuiet();
        }
    }

    record Log(String label, UUID id, long start) {
        void at(String message) {
            at(System.nanoTime(), message);
        }

        void at(long time, String message) {
            System.out.println("EXPIRY_SAMPLE case=" + label + " run=" + id
                    + " invocation=" + System.getProperty("freshness.run", "local")
                    + " elapsedNs=" + (time - start) + " " + message);
        }
    }
}
