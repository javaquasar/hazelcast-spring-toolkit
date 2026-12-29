package sample.books;

import com.hazelcast.client.HazelcastClientOfflineException;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static sample.books.BoundedBookRead.Policy.RETRY_OFFLINE_ONCE;

@Timeout(15)
class BoundedBookReadTest {
    private static final Duration BUDGET = Duration.ofMillis(100);
    private final HazelcastInstance client = mock(HazelcastInstance.class);
    @SuppressWarnings("unchecked")
    private final IMap<String, String> books = mock(IMap.class);
    private final ThreadPoolExecutor pool = BoundedBookRead.newExecutor(1, 1);
    private final Clock clock = new Clock();
    private final BoundedBookRead reader = new BoundedBookRead(client, pool, 1, clock);
    private final HazelcastClientOfflineException offline = new HazelcastClientOfflineException();

    // Real workers; only the request's time is scripted. The five-second waits are watchdogs.
    private static final class Clock implements BoundedBookRead.Timing {
        final List<Long> waits = new ArrayList<>();
        volatile long millis;
        long oversleep;
        boolean interruptPause;
        Runnable beforeWait = () -> {};

        public long now() { return MILLISECONDS.toNanos(millis); }

        public void pause(long nanos) throws InterruptedException {
            assertEquals(MILLISECONDS.toNanos(20), nanos);
            if (interruptPause) throw new InterruptedException();
            millis += 20 + oversleep;
        }

        public String await(CompletableFuture<String> reply, BoundedBookRead.Deadline deadline)
                throws ExecutionException, InterruptedException, TimeoutException {
            waits.add(deadline.remaining());
            beforeWait.run();
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            try {
                return reply.get(5, SECONDS);
            } catch (TimeoutException watchdog) {
                throw new AssertionError(watchdog);
            }
        }
    }

    @BeforeEach
    void connect() {
        when(client.<String, String>getMap(BoundedBookRead.MAP)).thenReturn(books);
    }

    @AfterEach
    void stop() throws Exception {
        pool.shutdownNow();
        assertTrue(pool.awaitTermination(5, SECONDS));
    }

    @Test
    void abandoningAReplyDoesNotUndoACommit() {
        var commits = new AtomicInteger();
        var delayed = new CompletableFuture<Integer>();
        int applied = commits.incrementAndGet();
        var view = delayed.thenApply(value -> value);
        assertThrows(TimeoutException.class, () -> view.get(0, NANOSECONDS));
        assertTrue(view.cancel(false));
        delayed.complete(applied);
        assertTrue(view.isCancelled());
        assertEquals(1, commits.get());

        // Separate negative control: a naive retry changes the counter twice.
        var naive = new AtomicInteger();
        var reply = new CompletableFuture<Integer>();
        int first = naive.incrementAndGet();
        assertThrows(TimeoutException.class, () -> reply.get(0, NANOSECONDS));
        assertEquals(2, naive.incrementAndGet());
        reply.complete(first);
        assertEquals(2, naive.get());
    }

    @Test
    void invalidInputNeverAcquiresAMap() {
        assertThrows(IllegalArgumentException.class, () -> reader.find(" ", BUDGET));
        assertThrows(IllegalArgumentException.class, () -> reader.find("a", Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> reader.find("a", Duration.ofNanos(-1)));
        assertThrows(ArithmeticException.class, () -> reader.find("a", Duration.ofSeconds(Long.MAX_VALUE)));
        assertThrows(NullPointerException.class, () -> reader.find("a", BUDGET, null));
        verifyNoInteractions(client);
    }

    @Test
    void defaultOnceAndMissDoNotRetry() throws Exception {
        when(books.getAsync("a")).thenThrow(offline);
        when(books.getAsync("b")).thenReturn(CompletableFuture.completedFuture(null));
        assertSame(offline, assertThrows(HazelcastClientOfflineException.class, () -> reader.find("a", BUDGET)));
        assertEquals(Optional.empty(), reader.find("b", BUDGET, RETRY_OFFLINE_ONCE));
        verify(books).getAsync("a");
        verify(books).getAsync("b");
    }

    @Test
    void onlyOneExtraAttemptForEitherKindOfOfflineFailure() {
        var second = new HazelcastClientOfflineException();
        when(books.getAsync("a")).thenThrow(offline)
                .thenReturn(CompletableFuture.failedFuture(new CompletionException(second)));
        assertSame(second, assertThrows(HazelcastClientOfflineException.class,
                () -> reader.find("a", BUDGET, RETRY_OFFLINE_ONCE)));
        verify(books, times(2)).getAsync("a");
    }

    @Test
    void unrelatedFailureWithOfflineCauseIsNotRetryable() {
        var failure = new IllegalStateException("not an offline result", offline);
        when(books.getAsync("a")).thenReturn(CompletableFuture.failedFuture(failure));
        assertSame(failure, assertThrows(IllegalStateException.class, () -> reader.find("a", BUDGET, RETRY_OFFLINE_ONCE)));
        verify(books).getAsync("a");
    }

    private void offlineThenSuccess(long failAt, long succeedAt) {
        when(books.getAsync("a")).thenAnswer(call -> {
            clock.millis = failAt;
            return CompletableFuture.failedFuture(offline);
        }).thenAnswer(call -> {
            clock.millis = succeedAt;
            return CompletableFuture.completedFuture("title");
        });
    }

    @Test
    void sharesOneDeadlineAcrossAttempts() throws Exception {
        offlineThenSuccess(30, 99);
        assertEquals(Optional.of("title"), reader.find("a", BUDGET, RETRY_OFFLINE_ONCE));
        assertEquals(2, clock.waits.size());
        assertTrue(clock.waits.get(1) <= MILLISECONDS.toNanos(50));
        verify(books, times(2)).getAsync("a");
    }

    @Test
    void equalityAtDeadlineIsTooLate() {
        offlineThenSuccess(30, 100);
        assertThrows(TimeoutException.class, () -> reader.find("a", BUDGET, RETRY_OFFLINE_ONCE));
        verify(books, times(2)).getAsync("a");
    }

    @Test
    void insufficientTimeForBackoffPreservesCause() {
        offlineThenSuccess(80, 99);
        assertSame(offline, assertThrows(HazelcastClientOfflineException.class,
                () -> reader.find("a", BUDGET, RETRY_OFFLINE_ONCE)));
        verify(books).getAsync("a");
    }

    @Test
    void oversleepPreventsRetry() {
        offlineThenSuccess(30, 99);
        clock.oversleep = 51;
        assertThrows(TimeoutException.class, () -> reader.find("a", BUDGET, RETRY_OFFLINE_ONCE));
        verify(books).getAsync("a");
    }

    private void interruptedRead() {
        try {
            assertThrows(InterruptedException.class, () -> reader.find("a", BUDGET, RETRY_OFFLINE_ONCE));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptedBeforeAdmission() {
        Thread.currentThread().interrupt();
        interruptedRead();
        verifyNoInteractions(client);
    }

    @Test
    void interruptedDuringBackoff() {
        clock.interruptPause = true;
        when(books.getAsync("a")).thenThrow(offline);
        interruptedRead();
        verify(books).getAsync("a");
    }

    @Test
    void interruptedWhileQueuedAndRejectedSubmissionsReturnTheirSlot() throws Exception {
        var release = new CountDownLatch(1);
        var held = pool.submit(() -> release.await(5, SECONDS));
        Future<?> queued;
        try {
            clock.beforeWait = () -> Thread.currentThread().interrupt();
            interruptedRead();
            assertTrue(pool.getQueue().isEmpty());
            queued = pool.submit(() -> {});
            assertThrows(RejectedExecutionException.class, () -> reader.find("a", BUDGET));
        } finally {
            release.countDown();
        }
        assertTrue(held.get(5, SECONDS));
        queued.get(5, SECONDS);
        clock.beforeWait = () -> {};
        when(books.getAsync("b")).thenReturn(CompletableFuture.completedFuture("ok"));
        assertEquals(Optional.of("ok"), reader.find("b", BUDGET));
        verify(books, never()).getAsync("a");
    }

    @Test
    void interruptedDuringProxyAcquisitionSkipsDispatch() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(client.<String, String>getMap(BoundedBookRead.MAP)).thenAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(5, SECONDS));
            return books;
        });
        clock.beforeWait = () -> {
            await(entered);
            Thread.currentThread().interrupt();
        };
        try {
            interruptedRead();
            assertThrows(RejectedExecutionException.class, () -> reader.find("other", BUDGET));
        } finally {
            release.countDown();
        }
        pool.submit(() -> {}).get(5, SECONDS);
        verifyNoInteractions(books);
    }

    @Test
    void inFlightInterruptionAndLateFailureDoNotStartAnotherAttempt() throws Exception {
        var pending = new CompletableFuture<String>();
        var called = new CountDownLatch(1);
        when(books.getAsync("a")).thenAnswer(call -> {
            called.countDown();
            return pending;
        });
        clock.beforeWait = () -> {
            await(called);
            Thread.currentThread().interrupt();
        };
        interruptedRead();
        pool.submit(() -> {}).get(5, SECONDS);
        assertFalse(pending.isDone());
        assertThrows(RejectedExecutionException.class, () -> reader.find("b", BUDGET));
        pending.completeExceptionally(offline);
        assertExactlyOneSlot(reader);
        clock.beforeWait = () -> {};
        when(books.getAsync("b")).thenReturn(CompletableFuture.completedFuture("next"));
        assertEquals(Optional.of("next"), reader.find("b", BUDGET));
        verify(books).getAsync("a");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void lateSuccessRetainsOneSlotUntilProviderCompletes() throws Exception {
        var pending = new CompletableFuture<String>();
        var called = new CountDownLatch(1);
        when(books.getAsync("a")).thenAnswer(call -> {
            called.countDown();
            return pending;
        });
        var timeout = new BoundedBookRead.Timing() {
            boolean first = true;

            @Override
            public String await(CompletableFuture<String> reply, BoundedBookRead.Deadline deadline)
                    throws TimeoutException, InterruptedException, ExecutionException {
                if (!first) return reply.get(5, SECONDS);
                first = false;
                BoundedBookReadTest.await(called);
                throw new TimeoutException();
            }
        };
        var bounded = new BoundedBookRead(client, pool, 1, timeout);
        assertThrows(TimeoutException.class, () -> bounded.find("a", Duration.ofSeconds(5), RETRY_OFFLINE_ONCE));
        pool.submit(() -> {}).get(5, SECONDS);
        assertThrows(RejectedExecutionException.class, () -> bounded.find("b", BUDGET));
        assertTrue(pending.complete("late"));
        assertExactlyOneSlot(bounded);
        when(books.getAsync("b")).thenReturn(CompletableFuture.completedFuture("fresh"));
        assertEquals(Optional.of("fresh"), bounded.find("b", Duration.ofSeconds(5)));
        verify(books).getAsync("a");
    }

    @Test
    void unexpectedPayloadFailsWithoutLosingCapacity() throws Exception {
        doReturn(CompletableFuture.completedFuture(42)).when(books).getAsync("wrong");
        when(books.getAsync("ok")).thenReturn(CompletableFuture.completedFuture("right"));
        assertThrows(ClassCastException.class, () -> reader.find("wrong", BUDGET, RETRY_OFFLINE_ONCE));
        assertEquals(Optional.of("right"), reader.find("ok", BUDGET));
    }

    @Test
    void providerCancellationAtDeadlineIsTimeout() {
        when(books.getAsync("a")).thenAnswer(call -> {
            clock.millis += 50;
            var cancelled = new CompletableFuture<String>();
            cancelled.cancel(false);
            return cancelled;
        });
        assertThrows(CancellationException.class, () -> reader.find("a", BUDGET, RETRY_OFFLINE_ONCE));
        assertThrows(TimeoutException.class, () -> reader.find("a", Duration.ofMillis(50), RETRY_OFFLINE_ONCE));
        verify(books, times(2)).getAsync("a");
    }

    @Test
    void expiryDuringMapAcquisitionPreventsDispatch() {
        when(client.<String, String>getMap(BoundedBookRead.MAP)).thenAnswer(call -> {
            clock.millis = 100;
            return books;
        });
        assertThrows(TimeoutException.class, () -> reader.find("a", BUDGET));
        verifyNoInteractions(books);
    }

    @Test
    void queuedWorkerObservesInterruptBeforeCallerUnwinds() throws Exception {
        var release = new CountDownLatch(1);
        var waiting = new CountDownLatch(1);
        pool.execute(() -> BoundedBookReadTest.await(release));
        var timing = new BoundedBookRead.Timing() {
            public String await(CompletableFuture<String> reply, BoundedBookRead.Deadline deadline)
                    throws ExecutionException, InterruptedException, TimeoutException {
                waiting.countDown();
                try {
                    return BoundedBookRead.Timing.super.await(reply, deadline);
                } catch (InterruptedException interrupted) {
                    // Let the worker run before withdrawal. Blocking waits could clear the flag.
                    release.countDown();
                    long start = System.nanoTime();
                    while (pool.getCompletedTaskCount() < 2 && System.nanoTime() - start < SECONDS.toNanos(5)) {
                        Thread.onSpinWait();
                    }
                    assertEquals(2, pool.getCompletedTaskCount());
                    assertTrue(Thread.currentThread().isInterrupted());
                    throw interrupted;
                }
            }
        };
        var bounded = new BoundedBookRead(client, pool, 1, timing);
        var task = new FutureTask<>(() -> {
            assertThrows(InterruptedException.class, () -> bounded.find("a", Duration.ofSeconds(10)));
            return Thread.currentThread().isInterrupted();
        });
        var request = new Thread(task);
        request.start();
        try {
            await(waiting);
            request.interrupt();
            assertTrue(task.get(7, SECONDS));
        } finally {
            release.countDown();
            request.interrupt();
            request.join(1000);
        }
        verifyNoInteractions(client);
    }

    @Test
    void interruptedInSubmissionKeepsPermitUntilLateCompletion() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var stage = new CompletableFuture<String>();
        when(books.getAsync("a")).thenAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(5, SECONDS));
            return stage;
        });
        clock.beforeWait = () -> {
            await(entered);
            Thread.currentThread().interrupt();
        };
        try {
            interruptedRead();
            assertThrows(RejectedExecutionException.class, () -> reader.find("b", BUDGET));
        } finally {
            release.countDown();
        }
        pool.submit(() -> {}).get(5, SECONDS);
        assertThrows(RejectedExecutionException.class, () -> reader.find("b", BUDGET));
        stage.complete("late");
        assertExactlyOneSlot(reader);
    }

    private void assertExactlyOneSlot(BoundedBookRead bounded) throws Exception {
        var next = new CompletableFuture<String>();
        var executor = Executors.newSingleThreadExecutor();
        try {
            var entered = new CountDownLatch(1);
            when(books.getAsync("held")).thenAnswer(call -> {
                entered.countDown();
                return next;
            });
            clock.beforeWait = () -> {};
            var active = executor.submit(() -> bounded.find("held", Duration.ofSeconds(10)));
            await(entered);
            assertThrows(RejectedExecutionException.class, () -> bounded.find("overflow", BUDGET));
            next.complete("fresh");
            assertEquals(Optional.of("fresh"), active.get(5, SECONDS));
        } finally {
            next.complete("cleanup");
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, SECONDS));
        }
    }

    @Test
    void qualifiedSpringLookupLeavesBorrowedClientOpen() throws Exception {
        when(books.getAsync("book")).thenReturn(CompletableFuture.completedFuture("Dune"));
        ThreadPoolExecutor owned;
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().registerSingleton("booksClient", client);
            context.getBeanFactory().registerSingleton("otherClient", mock(HazelcastInstance.class));
            context.register(BookLookupConfiguration.class);
            context.refresh();
            owned = context.getBean("bookSubmissions", ThreadPoolExecutor.class);
            assertEquals(Optional.of("Dune"), context.getBean(BoundedBookRead.class)
                    .find("book", Duration.ofSeconds(5)));
        }
        assertTrue(owned.awaitTermination(5, SECONDS));
        verify(client, never()).shutdown();
    }
}
