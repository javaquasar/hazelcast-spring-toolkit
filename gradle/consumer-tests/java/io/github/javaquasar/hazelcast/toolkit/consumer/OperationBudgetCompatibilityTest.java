package io.github.javaquasar.hazelcast.toolkit.consumer;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.EntryProcessor;
import com.hazelcast.map.IMap;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import sample.books.BoundedBookRead;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OperationBudgetCompatibilityTest {
    private static final Duration READ_BUDGET = Duration.ofSeconds(5);

    @Test
    void boundedBookLookup() {
        withCluster((member, client) -> {
            var books = member.<String, String>getMap(BoundedBookRead.MAP);
            books.set("present", "Dune");
            books.set("expires-in-queue", "Must not be read");
            var acquisitions = new AtomicInteger();
            var dispatches = new AtomicInteger();
            var observedClient = observe(HazelcastInstance.class, client, call -> {
                if (!call.getMethod().getName().equals("getMap")) {
                    return call.proceed();
                }
                acquisitions.incrementAndGet();
                return observe(IMap.class, call.proceed(), mapCall -> {
                    if (mapCall.getMethod().getName().equals("getAsync")) {
                        dispatches.incrementAndGet();
                    }
                    return mapCall.proceed();
                });
            });

            var queued = new AtomicInteger();
            var queue = new ArrayBlockingQueue<Runnable>(2) {
                @Override
                public boolean offer(Runnable task) {
                    boolean accepted = super.offer(task);
                    if (accepted) {
                        queued.incrementAndGet();
                    }
                    return accepted;
                }
            };
            var executor = new ThreadPoolExecutor(1, 1, 0, SECONDS, queue, new ThreadPoolExecutor.AbortPolicy());
            try {
                var reader = new BoundedBookRead(observedClient, executor, 2);
                assertEquals(Optional.of("Dune"), reader.find("present", READ_BUDGET));
                assertEquals(Optional.empty(), reader.find("absent", READ_BUDGET));
                assertEquals(2, dispatches.get(), "title and miss must use real getAsync calls");

                var workerHeld = new CountDownLatch(1);
                var releaseWorker = new CountDownLatch(1);
                var barrier = executor.submit(() -> {
                    workerHeld.countDown();
                    assertTrue(releaseWorker.await(10, SECONDS), "worker barrier was not released");
                    return null;
                });
                int before = acquisitions.get();
                try {
                    assertTrue(workerHeld.await(5, SECONDS), "worker did not reach the barrier");
                    int beforeQueueing = queued.get();
                    assertThrows(TimeoutException.class, () -> reader.find("expires-in-queue", Duration.ofSeconds(1)));
                    assertEquals(beforeQueueing + 1, queued.get(), "lookup must have entered the queue");
                    assertFalse(barrier.isDone(), "caller must time out while the worker is still held");
                } finally {
                    releaseWorker.countDown();
                }
                barrier.get(5, SECONDS);
                // FIFO marker completes after the expired task has been removed or given a chance to run.
                executor.submit(() -> {}).get(5, SECONDS);
                assertEquals(before, acquisitions.get(), "expired task touched the map");
                assertEquals(2, dispatches.get(), "expired task dispatched a late read");

                books.set("fresh", "Kindred");
                assertEquals(Optional.of("Kindred"), reader.find("fresh", READ_BUDGET));
                assertEquals(3, dispatches.get());
            } finally {
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(5, SECONDS), "read executor did not terminate");
            }
            assertEquals("Dune", client.<String, String>getMap(BoundedBookRead.MAP).get("present"));
        });
    }

    @Test
    void lateIncrementIsNotReplayed() {
        withCluster((member, client) -> {
            var store = member.<String, Integer>getMap("operation-counts");
            var remote = client.<String, Integer>getMap("operation-counts");
            incrementAfterAbandoningView(store, remote, "no-replay");

            String replay = "explicit-replay";
            incrementAfterAbandoningView(store, remote, replay);
            // Deliberate second application call, only after observing the first result on this key.
            assertEquals(2, remote.submitToKey(replay, new Increment()).toCompletableFuture().get(5, SECONDS));
            assertEquals(2, store.get(replay));
            assertEquals(1, store.get("no-replay"));
        });
    }

    private static void incrementAfterAbandoningView(IMap<String, Integer> store, IMap<String, Integer> remote,
                                                     String key) throws Exception {
        store.set(key, 0);
        assertEquals(0, remote.get(key), "client must see the initial value");
        assertTrue(store.tryLock(key, 2, SECONDS, 30, SECONDS), "could not hold the key");
        CompletableFuture<Integer> source;
        CompletableFuture<Integer> view;
        try {
            source = remote.submitToKey(key, new Increment()).toCompletableFuture();
            view = source.thenApply(value -> value);
            assertThrows(TimeoutException.class, () -> view.get(100, MILLISECONDS));
            assertTrue(view.cancel(false), "cancel only the caller's dependent view");
            assertFalse(source.isDone(), "original invocation must still be pending before unlock");
            assertEquals(0, store.get(key));
        } finally {
            store.unlock(key);
        }
        assertEquals(1, source.get(5, SECONDS));
        assertTrue(view.isCancelled());
        assertEquals(1, store.get(key));
    }

    private static final class Increment implements EntryProcessor<String, Integer, Integer> {
        @Override
        public Integer process(Map.Entry<String, Integer> entry) {
            int next = entry.getValue() + 1;
            entry.setValue(next);
            return next;
        }
    }

    private static <T> T observe(Class<T> type, Object target, MethodInterceptor observer) {
        var proxy = new ProxyFactory();
        proxy.setInterfaces(type);
        proxy.setTarget(target);
        proxy.addAdvice(observer);
        return type.cast(proxy.getProxy());
    }

    private static void withCluster(Scenario scenario) {
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            String cluster = "consumer-budget-" + UUID.randomUUID();
            var config = new Config().setClusterName(cluster).setInstanceName(cluster + "-member");
            config.setProperty("hazelcast.socket.server.bind.any", "false");
            var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
            network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
            var join = network.getJoin();
            join.getAutoDetectionConfig().setEnabled(false);
            join.getMulticastConfig().setEnabled(false);
            join.getTcpIpConfig().setEnabled(false);
            var member = Hazelcast.newHazelcastInstance(config);
            try {
                var clientConfig = new ClientConfig().setClusterName(cluster).setInstanceName(cluster + "-client");
                int port = member.getCluster().getLocalMember().getAddress().getPort();
                clientConfig.getNetworkConfig().addAddress("127.0.0.1:" + port);
                clientConfig.getNetworkConfig().getAutoDetectionConfig().setEnabled(false);
                clientConfig.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
                clientConfig.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
                var client = HazelcastClient.newHazelcastClient(clientConfig);
                try {
                    scenario.run(member, client);
                } finally {
                    client.shutdown();
                }
            } finally {
                member.shutdown();
            }
        });
    }

    @FunctionalInterface
    private interface Scenario {
        void run(HazelcastInstance member, HazelcastInstance client) throws Exception;
    }
}
