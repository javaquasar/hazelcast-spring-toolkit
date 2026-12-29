package sample.books;

import com.hazelcast.client.HazelcastClientOfflineException;
import com.hazelcast.core.HazelcastInstance;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;

/** Application example for a plain, replay-safe map without a loader or access-based expiry. */
public final class BoundedBookRead {
    public static final String MAP = "book-titles";
    public enum Policy { ONCE, RETRY_OFFLINE_ONCE }

    private static final long BACKOFF = TimeUnit.MILLISECONDS.toNanos(20);
    private final HazelcastInstance client;
    private final ThreadPoolExecutor executor;
    private final Semaphore slots;
    private final Timing timing;

    public static ThreadPoolExecutor newExecutor(int threads, int queueSize) {
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueSize), new ThreadPoolExecutor.AbortPolicy());
    }

    public BoundedBookRead(HazelcastInstance client, ThreadPoolExecutor executor, int maxInFlight) {
        this(client, executor, maxInFlight, new Timing() {});
    }

    BoundedBookRead(HazelcastInstance client, ThreadPoolExecutor executor, int maxInFlight, Timing timing) {
        this.client = Objects.requireNonNull(client);
        this.executor = Objects.requireNonNull(executor);
        if (!(executor.getRejectedExecutionHandler() instanceof ThreadPoolExecutor.AbortPolicy)
                || executor.getQueue().remainingCapacity() == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Use a bounded pool with AbortPolicy");
        }
        if (maxInFlight < 1) throw new IllegalArgumentException("maxInFlight must be positive");
        slots = new Semaphore(maxInFlight);
        this.timing = Objects.requireNonNull(timing);
    }

    public Optional<String> find(String id, Duration budget) throws InterruptedException, TimeoutException {
        return find(id, budget, Policy.ONCE);
    }

    public Optional<String> find(String id, Duration budget, Policy policy)
            throws InterruptedException, TimeoutException {
        long start = timing.now();
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Missing book ID");
        Objects.requireNonNull(policy);
        if (budget.isNegative() || budget.isZero()) throw new IllegalArgumentException("Nonpositive budget");
        Deadline deadline = new Deadline(start, budget.toNanos());
        try {
            try {
                return read(id, deadline);
            } catch (HazelcastClientOfflineException offline) {
                if (policy == Policy.ONCE || deadline.remaining() <= BACKOFF) throw offline;
                timing.pause(BACKOFF);
                return read(id, deadline);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        }
    }

    private Optional<String> read(String id, Deadline deadline) throws InterruptedException, TimeoutException {
        deadline.remaining();
        if (!slots.tryAcquire()) throw new RejectedExecutionException("Book reads at capacity");
        Attempt attempt = new Attempt(id, deadline);
        try {
            executor.execute(attempt);
            String title = timing.await(attempt.reply, deadline);
            deadline.remaining();
            return Optional.ofNullable(title);
        } catch (CancellationException cancelled) {
            deadline.remaining();
            throw cancelled;
        } catch (ExecutionException failed) {
            deadline.remaining();
            Throwable cause = failed;
            while ((cause instanceof ExecutionException || cause instanceof CompletionException)
                    && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            if (cause instanceof TimeoutException timeout) throw timeout;
            throw new CompletionException(cause);
        } finally {
            attempt.withdraw();
        }
    }

    final class Deadline {
        private final long start;
        private final long budget;

        Deadline(long start, long budget) {
            this.start = start;
            this.budget = budget;
        }

        long remaining() throws TimeoutException, InterruptedException {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            long left = budget - (timing.now() - start);
            if (left <= 0) throw new TimeoutException("Book lookup expired");
            return left;
        }
    }

    private final class Attempt implements Runnable {
        private final String id;
        private final Deadline deadline;
        private final CompletableFuture<String> reply = new CompletableFuture<>();
        private Thread caller = Thread.currentThread();
        private boolean started;
        private boolean withdrawn;

        Attempt(String id, Deadline deadline) {
            this.id = id;
            this.deadline = deadline;
        }

        synchronized void withdraw() {
            withdrawn = true;
            caller = null;
            if (!started) {
                executor.remove(this);
                slots.release();
            }
        }

        // Claims and withdrawal are serialized; never hold this lock across Hazelcast calls.
        private synchronized boolean claimDispatch() throws InterruptedException, TimeoutException {
            if (withdrawn) return false;
            deadline.remaining();
            if (caller.isInterrupted()) throw new InterruptedException();
            return true;
        }

        @Override
        public void run() {
            synchronized (this) {
                if (withdrawn) return;
                started = true;
            }
            try {
                if (!claimDispatch()) {
                    slots.release();
                    return;
                }
                var map = client.<String, Object>getMap(MAP);
                if (!claimDispatch()) {
                    slots.release();
                    return;
                }
                map.getAsync(id).whenComplete(this::finish);
            } catch (Throwable failure) {
                finish(null, failure);
                if (failure instanceof Error error) throw error;
            }
        }

        // Validate at the Object boundary: a generated String cast could fail
        // before this callback gets a chance to release its permit.
        private void finish(Object value, Throwable failure) {
            slots.release();
            if (failure != null) reply.completeExceptionally(failure);
            else if (value == null || value instanceof String) reply.complete((String) value);
            else reply.completeExceptionally(new ClassCastException("Expected a String book title"));
            synchronized (this) {
                if (!withdrawn) LockSupport.unpark(caller);
            }
        }
    }

    interface Timing {
        default long now() { return System.nanoTime(); }

        default void pause(long nanos) throws InterruptedException {
            TimeUnit.NANOSECONDS.sleep(nanos);
        }

        default String await(CompletableFuture<String> reply, Deadline deadline)
                throws InterruptedException, ExecutionException, TimeoutException {
            // A timed Future.get clears the interrupt before withdrawal. Park
            // instead so a worker can observe it until the caller withdraws.
            while (!reply.isDone()) {
                LockSupport.parkNanos(reply, deadline.remaining());
            }
            deadline.remaining();
            return reply.get();
        }
    }
}
