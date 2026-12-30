package sample.books;

import com.hazelcast.client.HazelcastClientOfflineException;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TenantReadTest {
    @Test
    @SuppressWarnings("unchecked")
    void expiryWithdrawsQueuedWorkButHoldsAllLivePermitsUntilCompletion() throws Exception {
        var client = mock(HazelcastInstance.class);
        IMap<String, Object> map = mock(IMap.class);
        when(client.<String, Object>getMap(BoundedBookRead.MAP)).thenReturn(map);
        var pool = BoundedBookRead.newExecutor(1, 2);
        var dispatched = new AtomicInteger();
        var budget = Duration.ofSeconds(5);
        var occupied = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            var held = pool.submit(() -> {
                occupied.countDown();
                return release.await(10, SECONDS);
            });
            assertTrue(occupied.await(5, SECONDS));
            var timing = new BoundedBookRead.Timing() {
                @Override
                public String await(CompletableFuture<String> reply, BoundedBookRead.Deadline deadline)
                        throws InterruptedException, TimeoutException, java.util.concurrent.ExecutionException {
                    // A FIFO marker proves the worker attached the callback before expiry.
                    if (release.getCount() == 0) pool.submit(() -> {}).get(5, SECONDS);
                    throw new TimeoutException();
                }
            };
            var service = new TenantRead(new BoundedBookRead(client, pool, 2, timing));
            assertInstanceOf(TenantRead.Expired.class, service.find("A", "queued", budget));
            assertTrue(pool.getQueue().isEmpty());
            release.countDown();
            assertTrue(held.get(5, SECONDS));
            verifyNoInteractions(map);
            for (int batch = 1; batch <= 2; batch++) {
                var stage = new CompletableFuture<Object>();
                doAnswer(call -> {
                    dispatched.incrementAndGet();
                    return stage;
                }).when(map).getAsync(anyString());
                for (String id : new String[]{"one", "two"}) {
                    assertInstanceOf(TenantRead.Expired.class, service.find("A", id, budget));
                }
                assertInstanceOf(TenantRead.Busy.class, service.find("A", "three", budget));
                assertEquals(2 * batch, dispatched.get());
                assertTrue(stage.complete("late"));
            }
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, SECONDS));
        }
    }

    @Test
    void offlineIsNotAMiss() {
        var offline = new HazelcastClientOfflineException();
        var calls = new AtomicInteger();
        var service = new TenantRead((key, budget) -> {
            calls.incrementAndGet();
            throw offline;
        });
        var result = assertInstanceOf(TenantRead.Offline.class,
                assertDoesNotThrow(() -> service.find("a", "1", Duration.ofSeconds(1))));
        assertSame(offline, result.cause());
        assertEquals(1, calls.get());
    }

    @Test
    void forwardsKeyAndRemainingBudgetOnce() throws Exception {
        var remaining = Duration.ofMillis(70);
        var calls = new AtomicInteger();
        var service = new TenantRead((key, budget) -> {
            calls.incrementAndGet();
            assertEquals("v2:1:a:1:1", key);
            assertEquals(remaining, budget);
            return Optional.empty();
        });
        assertInstanceOf(TenantRead.Missing.class, service.find("a", "1", remaining));
        assertEquals(1, calls.get());
        var error = new IllegalStateException("wrong payload");
        var broken = new TenantRead((key, budget) -> { throw error; });
        assertSame(error, assertThrows(IllegalStateException.class, () -> broken.find("a", "1", remaining)));
        var expired = new TenantRead((key, budget) -> { throw new TimeoutException(); });
        assertInstanceOf(TenantRead.Expired.class, expired.find("a", "1", remaining));
    }
}
