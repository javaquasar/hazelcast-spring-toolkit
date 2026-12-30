package sample.outage;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.config.EvictionPolicy;
import com.hazelcast.config.ListenerConfig;
import com.hazelcast.config.NearCacheConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent.LifecycleState;
import com.hazelcast.core.LifecycleListener;
import com.hazelcast.map.IMap;
import sample.books.BoundedBookRead;
import sample.books.TenantRead;
import sample.catalog.TenantKey;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.hazelcast.core.LifecycleEvent.LifecycleState.CLIENT_CONNECTED;
import static com.hazelcast.core.LifecycleEvent.LifecycleState.CLIENT_DISCONNECTED;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Evidence for an application-owned read route that never uses the warmed Near Cache. */
public final class StrictReadScenario {
    private static final String MAP = BoundedBookRead.MAP;
    private static final String TENANT = "tenant-a";
    private static final String OTHER = "tenant-b";
    private static final String UPDATE = TenantKey.of(TENANT, "one");
    private static final String DELETE = TenantKey.of(TENANT, "two");
    private static final String NEIGHBOR = TenantKey.of(OTHER, "one");
    private static final String NEIGHBOR_TITLE = "other tenant";
    private static final Duration BUDGET = Duration.ofSeconds(2);
    private static final int WAIT_SECONDS = 6;

    private StrictReadScenario() {}

    public static String run() throws Exception {
        String cluster = "strict-freshness-" + UUID.randomUUID();
        var member = Hazelcast.newHazelcastInstance(NearCacheScenario.memberConfig(cluster));
        try {
            var local = member.getCluster().getLocalMember();
            int port = local.getAddress().getPort();
            var writerConfig = config(cluster, "writer");
            writerConfig.getNetworkConfig().addAddress("127.0.0.1:" + port);
            try (var writer = new Client(writerConfig)) {
                // Finish seeding before the reader subscribes: a delayed initial invalidation
                // could otherwise race the second warm read.
                writer.map.set(UPDATE, "original");
                writer.map.set(DELETE, "remove me");
                writer.map.set(NEIGHBOR, NEIGHBOR_TITLE);
                try (var readerRelay = new LoopbackRelay(port);
                     var strictRelay = new LoopbackRelay(port);
                     var reader = new Client(readerConfig(cluster, readerRelay));
                     var strict = new Client(strictConfig(cluster, strictRelay::route))) {
                    exercise(member.getMap(MAP), local.getUuid(), writer, reader, strict, readerRelay, strictRelay);
                }
            }
        } finally {
            member.shutdown();
        }
        return "cycles=2 isolated=true strict=verified reinsert=verified offline=verified fallback=0";
    }

    private static ClientConfig config(String cluster, String name) {
        var config = NearCacheScenario.clientConfig(cluster, name);
        config.getConnectionStrategyConfig().setReconnectMode(ReconnectMode.ASYNC)
                .getConnectionRetryConfig().setClusterConnectTimeoutMillis(12_000);
        return config;
    }

    static ClientConfig strictConfig(String cluster, Consumer<ClientConfig> customize) {
        var config = config(cluster, "strict");
        customize.accept(config);
        var selected = config.getNearCacheConfig(MAP);
        if (selected != null) {
            throw new IllegalArgumentException("Strict map " + MAP + " matches Near Cache " + selected.getName());
        }
        return config;
    }

    private static ClientConfig readerConfig(String cluster, LoopbackRelay relay) {
        var config = config(cluster, "cached");
        relay.route(config);
        var cache = new NearCacheConfig(MAP).setInvalidateOnChange(true)
                .setTimeToLiveSeconds(0).setMaxIdleSeconds(0);
        cache.getEvictionConfig().setEvictionPolicy(EvictionPolicy.NONE);
        return config.addNearCacheConfig(cache);
    }

    private static void exercise(IMap<String, String> member, UUID memberId, Client writer, Client reader,
                                 Client strict, LoopbackRelay readerRelay, LoopbackRelay strictRelay) throws Exception {
        assertThat(Set.of(writer.id, reader.id, strict.id)).hasSize(3);
        for (var client : new Client[]{writer, reader, strict}) {
            client.requireMember(memberId);
        }
        assertThat(writer.map.getLocalMapStats().getNearCacheStats()).isNull();
        assertThat(strict.map.getLocalMapStats().getNearCacheStats()).isNull();
        warm(reader.map, UPDATE, "original");
        warm(reader.map, DELETE, "remove me");
        warm(reader.map, NEIGHBOR, NEIGHBOR_TITLE);

        var pool = BoundedBookRead.newExecutor(1, 1);
        try {
            var dispatch = new StrictDispatch(strict);
            var service = new TenantRead(new BoundedBookRead(dispatch.client, pool, 1));
            verify("initial", service, member, writer.map, "original", "remove me", NEIGHBOR_TITLE);
            for (int cycle = 1; cycle <= 2; cycle++) {
                var cut = new Cut(reader, readerRelay);
                String revised = "revised-" + cycle;
                String second = cycle == 1 ? null : "reinserted";
                assertThat(writer.map.put(UPDATE, revised)).isEqualTo(cycle == 1 ? "original" : "revised-1");
                if (cycle == 1) {
                    assertThat(writer.map.remove(DELETE)).isEqualTo("remove me");
                } else {
                    assertThat(writer.map.putIfAbsent(DELETE, second)).isNull();
                }
                verify("cycle-" + cycle + "-isolated", service, member, writer.map, revised, second, NEIGHBOR_TITLE);
                cut.requireIsolated();
                cut.restore(memberId);
                verify("cycle-" + cycle + "-first-reconnect", service, member, writer.map,
                        revised, second, NEIGHBOR_TITLE);
                for (var client : new Client[]{writer, reader, strict}) {
                    client.requireMember(memberId);
                    client.requireQuiet();
                }
            }

            verifyStrictOutage(service, dispatch, member, memberId, writer, reader, strict, strictRelay);
            verify("end", service, member, writer.map, "revised-2", "reinserted", NEIGHBOR_TITLE);
            assertThat(strict.map.getLocalMapStats().getNearCacheStats()).isNull();
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(5, SECONDS)).as("strict read executor terminated").isTrue();
        }
    }

    private static void verifyStrictOutage(TenantRead service, StrictDispatch dispatch, IMap<String, String> member,
                                           UUID memberId, Client writer, Client reader, Client strict,
                                           LoopbackRelay relay) throws Exception {
        warm(reader.map, NEIGHBOR, NEIGHBOR_TITLE);
        var stats = reader.map.getLocalMapStats().getNearCacheStats();
        long hits = stats.getHits();
        var cut = new Cut(strict, relay);
        int attempts = dispatch.reads.get();
        long started = System.nanoTime();
        var offline = service.find(OTHER, "one", BUDGET);
        long elapsed = System.nanoTime() - started;
        assertThat(offline).isInstanceOf(TenantRead.Offline.class);
        assertThat(dispatch.reads.get()).isEqualTo(attempts + 1);
        assertThat(stats.getHits()).as("no read fell back to the warmed route").isEqualTo(hits);
        warm(reader.map, NEIGHBOR, NEIGHBOR_TITLE);
        reader.requireMember(memberId);
        reader.requireQuiet();
        String sentinel = TenantKey.of(TENANT, "sentinel");
        assertThat(writer.map.putIfAbsent(sentinel, "written while strict was offline")).isNull();
        assertThat(member.get(sentinel)).isEqualTo(writer.map.get(sentinel)).isNotNull();
        cut.requireIsolated();
        cut.restore(memberId);
        assertThat(service.find(TENANT, "sentinel", BUDGET))
                .isEqualTo(new TenantRead.Found("written while strict was offline"));
        assertThat(member.get(sentinel)).isEqualTo("written while strict was offline");
        assertThat(writer.map.get(sentinel)).isEqualTo(member.get(sentinel));
        strict.requireQuiet();
        writer.requireMember(memberId);
        writer.requireQuiet();
        sample("strict-offline result=Offline budgetNs=" + BUDGET.toNanos()
                + " elapsedNs=" + elapsed + " dispatches=1 fallback=0 recovered=sentinel strictId=" + strict.id);
    }

    static void verify(String phase, TenantRead service, IMap<String, String> member, IMap<String, String> writer,
                       String update, String deletion, String neighbor) throws InterruptedException {
        verifyKey(phase, "update", service, member, writer, TENANT, "one", UPDATE, update);
        verifyKey(phase, "deletion", service, member, writer, TENANT, "two", DELETE, deletion);
        verifyKey(phase, "neighbor", service, member, writer, OTHER, "one", NEIGHBOR, neighbor);
        sample(phase + " update=" + update + " second="
                + (deletion == null ? "Missing" : deletion) + " neighbor=" + neighbor);
    }

    private static void sample(String message) {
        System.out.println("STRICT_SAMPLE invocation=" + System.getProperty("freshness.run", "local")
                + " phase=" + message);
    }

    private static void verifyKey(String phase, String label, TenantRead service, IMap<String, String> member,
                                  IMap<String, String> writer, String tenant, String id, String key, String title)
            throws InterruptedException {
        assertThat(member.get(key)).as("%s member %s", phase, label).isEqualTo(title);
        assertThat(writer.get(key)).as("%s writer %s", phase, label).isEqualTo(title);
        assertThat(service.find(tenant, id, BUDGET)).as("%s strict %s", phase, label)
                .isEqualTo(title == null ? new TenantRead.Missing() : new TenantRead.Found(title));
    }

    private static void warm(IMap<String, String> cache, String key, String title) {
        var stats = cache.getLocalMapStats().getNearCacheStats();
        assertThat(stats).isNotNull();
        assertThat(cache.get(key)).isEqualTo(title);
        long hits = stats.getHits();
        assertThat(cache.get(key)).isEqualTo(title);
        assertThat(stats.getHits()).isEqualTo(hits + 1);
    }

    private static final class Client implements AutoCloseable {
        final HazelcastInstance instance;
        final UUID id;
        final IMap<String, String> map;
        final LinkedBlockingQueue<LifecycleState> events = new LinkedBlockingQueue<>();

        Client(ClientConfig config) throws InterruptedException {
            config.addListenerConfig(new ListenerConfig((LifecycleListener) event -> {
                var state = event.getState();
                if (state == CLIENT_CONNECTED || state == CLIENT_DISCONNECTED) events.add(state);
            }));
            instance = HazelcastClient.newHazelcastClient(config);
            try {
                await(CLIENT_CONNECTED);
                id = instance.getLocalEndpoint().getUuid();
                map = instance.getMap(MAP);
            } catch (InterruptedException | RuntimeException | Error failure) {
                instance.shutdown();
                throw failure;
            }
        }

        void await(LifecycleState state) throws InterruptedException {
            assertThat(events.poll(WAIT_SECONDS, SECONDS)).as("%s lifecycle", instance.getName()).isEqualTo(state);
        }

        void requireQuiet() {
            assertThat(events.poll()).as("%s unexpected lifecycle event", instance.getName()).isNull();
        }

        void requireMember(UUID memberId) {
            assertThat(instance.getLocalEndpoint().getUuid()).isEqualTo(id);
            assertThat(instance.getCluster().getMembers()).extracting(m -> m.getUuid()).containsExactly(memberId);
        }

        @Override
        public void close() {
            instance.shutdown();
        }
    }

    private static final class Cut {
        private final Client client;
        private final LoopbackRelay relay;
        private final long opened;
        private final long rejected;

        Cut(Client client, LoopbackRelay relay) throws InterruptedException {
            this.client = client;
            this.relay = relay;
            opened = relay.openedConnections();
            rejected = relay.rejectedConnections();
            assertThat(opened).as("original client connection traversed relay").isPositive();
            relay.block();
            client.await(CLIENT_DISCONNECTED);
            assertThat(relay.awaitRejectionAfter(rejected, WAIT_SECONDS, SECONDS)).isTrue();
        }

        void requireIsolated() {
            client.requireQuiet();
            assertThat(relay.openedConnections()).isEqualTo(opened);
            sample("isolated client=" + client.instance.getName()
                    + " opened=" + opened + " rejectedDelta=" + (relay.rejectedConnections() - rejected));
        }

        void restore(UUID memberId) throws InterruptedException {
            relay.reopen();
            client.await(CLIENT_CONNECTED);
            assertThat(relay.openedConnections()).isGreaterThan(opened);
            client.requireMember(memberId);
            assertSame(client.map, client.instance.getMap(MAP));
        }
    }

    private static final class StrictDispatch {
        final AtomicInteger reads = new AtomicInteger();
        final HazelcastInstance client;

        StrictDispatch(Client strict) {
            // Observe the actual dispatch and reject any write or alternate lookup at this boundary.
            Object readOnlyMap = Proxy.newProxyInstance(IMap.class.getClassLoader(), new Class<?>[]{IMap.class},
                    (proxy, method, args) -> {
                        assertThat(method.getName()).isEqualTo("getAsync");
                        reads.incrementAndGet();
                        return strict.map.getAsync((String) args[0]);
                    });
            client = (HazelcastInstance) Proxy.newProxyInstance(HazelcastInstance.class.getClassLoader(),
                    new Class<?>[]{HazelcastInstance.class}, (proxy, method, args) -> {
                        assertThat(method.getName()).isEqualTo("getMap");
                        assertThat(args).containsExactly(MAP);
                        assertSame(strict.map, strict.instance.getMap(MAP));
                        return readOnlyMap;
                    });
        }
    }
}
