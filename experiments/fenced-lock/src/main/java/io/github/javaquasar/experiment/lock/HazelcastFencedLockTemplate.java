package io.github.javaquasar.experiment.lock;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.cp.lock.FencedLock;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;

/**
 * Unpublished experiment for one synchronous write per grant.
 * The caller must establish CP eligibility and enforce the fence at the store.
 */
public final class HazelcastFencedLockTemplate {
    // Reentrant acquisition can reuse a token, including through a second template.
    private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();

    private final HazelcastInstance instance;
    private final Set<String> names;

    public HazelcastFencedLockTemplate(HazelcastInstance instance, Set<String> names) {
        this.instance = Objects.requireNonNull(instance, "instance");
        this.names = Set.copyOf(names);
        if (this.names.isEmpty() || this.names.stream().anyMatch(n -> n.isBlank() || n.contains("@"))) {
            throw new IllegalArgumentException("Expected a non-empty set of default-group lock names");
        }
    }

    public <T> T execute(String name, Duration acquireTimeout, LongFunction<T> action) {
        Objects.requireNonNull(action, "action");
        if (!names.contains(Objects.requireNonNull(name, "name"))) {
            throw new IllegalArgumentException("Lock not in the allowlist");
        }
        long millis = timeoutMillis(acquireTimeout);
        checkInterrupted();
        if (ACTIVE.get() != null) {
            throw new IllegalStateException("Nested lock execution is not supported");
        }
        ACTIVE.set(true);
        try {
            FencedLock lock = instance.getCPSubsystem().getLock(name);
            long fence = millis == 0 ? lock.tryLockAndGetFence()
                    : lock.tryLockAndGetFence(millis, TimeUnit.MILLISECONDS);
            if (fence == FencedLock.INVALID_FENCE) {
                throw new LockNotAcquiredException(name);
            }
            if (fence < 0) {
                throw new IllegalStateException("Unexpected negative fence");
            }
            return underLock(lock, fence, action);
        } finally {
            ACTIVE.remove();
        }
    }

    private static <T> T underLock(FencedLock lock, long fence, LongFunction<T> action) {
        Throwable primary = null;
        try {
            checkInterrupted();
            return action.apply(fence);
        } catch (Throwable failure) {
            // JVM callbacks need not honor Java's checked-exception declarations.
            primary = failure;
            throw failure;
        } finally {
            boolean interrupted = Thread.currentThread().isInterrupted();
            try {
                lock.unlock();
            } catch (Throwable release) {
                if (primary == null) {
                    throw release;
                }
                if (primary != release) {
                    primary.addSuppressed(release);
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Interrupted before executing fenced work");
        }
    }

    private static long timeoutMillis(Duration timeout) {
        if (timeout.isNegative() || timeout.getNano() % 1_000_000 != 0) {
            throw new IllegalArgumentException("Expected a non-negative whole number of milliseconds");
        }
        try {
            return timeout.toMillis();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Acquisition timeout exceeds the millisecond range", overflow);
        }
    }
}
