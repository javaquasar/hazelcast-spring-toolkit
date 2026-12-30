package sample.outage;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent.LifecycleState;
import sample.books.BoundedBookRead;
import sample.books.TenantRead;
import sample.catalog.TenantKey;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the uncached route independently of local hit behavior. */
public final class BoundedTenantScenario {
    private static final Duration NORMAL = Duration.ofSeconds(5);

    private BoundedTenantScenario() {}

    public static void run() throws Exception {
        String cluster = "bounded-" + UUID.randomUUID();
        var member = Hazelcast.newHazelcastInstance(NearCacheScenario.memberConfig(cluster));
        try (var relay = new LoopbackRelay(member.getCluster().getLocalMember().getAddress().getPort())) {
            for (var mode : new ReconnectMode[]{ReconnectMode.ASYNC, ReconnectMode.ON}) {
                var config = NearCacheScenario.clientConfig(cluster, mode.name());
                relay.route(config);
                config.getConnectionStrategyConfig().setReconnectMode(mode);
                config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
                var client = HazelcastClient.newHazelcastClient(config);
                try {
                    exercise(member, client, relay, mode);
                } finally {
                    client.shutdown();
                }
            }
        } finally {
            member.shutdown();
        }
    }

    private static void exercise(HazelcastInstance member, HazelcastInstance client,
                                 LoopbackRelay relay, ReconnectMode mode) throws Exception {
        var store = member.<String, String>getMap(BoundedBookRead.MAP);
        var proxy = client.<String, String>getMap(BoundedBookRead.MAP);
        assertNull(proxy.getLocalMapStats().getNearCacheStats());
        String key = TenantKey.of("A", "1");
        store.set(key, "First");
        var events = new LinkedBlockingQueue<LifecycleState>();
        var registration = client.getLifecycleService().addLifecycleListener(event -> events.add(event.getState()));
        var pool = BoundedBookRead.newExecutor(1, 1);
        try {
            // Reserve room for a new request even if the timed-out call is still live.
            var service = new TenantRead(new BoundedBookRead(client, pool, 2));
            assertEquals(new TenantRead.Found("First"), service.find("A", "1", NORMAL));
            assertInstanceOf(TenantRead.Missing.class, service.find("B", "1", NORMAL));
            verifyBusy(service, pool);
            var rejected = relay.rejectedConnections();
            var opened = relay.openedConnections();
            relay.block();
            assertEquals(LifecycleState.CLIENT_DISCONNECTED, events.poll(10, SECONDS));
            assertTrue(relay.awaitRejectionAfter(rejected, 10, SECONDS));
            var result = service.find("A", "1", Duration.ofSeconds(1));
            if (mode == ReconnectMode.ASYNC) {
                assertInstanceOf(TenantRead.Offline.class, result);
            } else {
                assertInstanceOf(TenantRead.Expired.class, result);
            }
            assertTrue(events.isEmpty(), "reader bypassed the closed relay");
            store.set(key, "Recovered");
            relay.reopen();
            assertEquals(LifecycleState.CLIENT_CONNECTED, events.poll(10, SECONDS));
            assertTrue(relay.openedConnections() > opened);
            assertEquals(new TenantRead.Found("Recovered"), service.find("A", "1", NORMAL));
            System.out.printf("uncached %s: A/1=First B/1=Missing full=Busy disconnected=%s A/1=Recovered%n",
                    mode, result.getClass().getSimpleName());
        } finally {
            client.getLifecycleService().removeLifecycleListener(registration);
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, SECONDS));
        }
        assertEquals("Recovered", proxy.getAsync(key).toCompletableFuture().get(5, SECONDS));
    }

    private static void verifyBusy(TenantRead service, ThreadPoolExecutor pool) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blocker = pool.submit(() -> {
            entered.countDown();
            return release.await(10, SECONDS);
        });
        try {
            assertTrue(entered.await(5, SECONDS));
            var queued = pool.submit(() -> {});
            try {
                assertInstanceOf(TenantRead.Busy.class, service.find("A", "1", NORMAL));
                assertFalse(queued.isDone());
            } finally {
                release.countDown();
            }
            queued.get(5, SECONDS);
            assertTrue(blocker.get(5, SECONDS));
        } finally {
            release.countDown();
        }
    }
}
