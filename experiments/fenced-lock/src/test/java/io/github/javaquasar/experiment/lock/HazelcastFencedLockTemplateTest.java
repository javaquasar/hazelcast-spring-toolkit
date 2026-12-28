package io.github.javaquasar.experiment.lock;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.IndeterminateOperationStateException;
import com.hazelcast.cp.CPSubsystem;
import com.hazelcast.cp.lock.FencedLock;
import com.hazelcast.cp.lock.exception.LockOwnershipLostException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.LongFunction;

import static java.time.Duration.ZERO;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class HazelcastFencedLockTemplateTest {
    private static final String JOB = "job";
    private static final String OTHER_JOB = "other-job";
    private static final long FENCE = 41L;
    private static final LongFunction<Object> UNEXPECTED_ACTION = fence -> fail("Unexpected callback: " + fence);

    private final HazelcastInstance instance = mock(HazelcastInstance.class);
    private final CPSubsystem cp = mock(CPSubsystem.class);
    private final FencedLock lock = mock(FencedLock.class);
    private HazelcastFencedLockTemplate template;

    @BeforeEach
    void setUp() {
        when(instance.getCPSubsystem()).thenReturn(cp);
        when(cp.getLock(JOB)).thenReturn(lock);
        template = new HazelcastFencedLockTemplate(instance, Set.of(JOB, OTHER_JOB));
    }

    @Test
    void rejectsInvalidAllowlistConfigurationWithoutContactingHazelcast() {
        assertThrows(NullPointerException.class, () -> new HazelcastFencedLockTemplate(null, Set.of(JOB)));
        assertThrows(NullPointerException.class, () -> new HazelcastFencedLockTemplate(instance, null));
        assertThrows(NullPointerException.class,
                () -> new HazelcastFencedLockTemplate(instance, Collections.singleton(null)));
        assertThrows(IllegalArgumentException.class,
                () -> new HazelcastFencedLockTemplate(instance, Set.of(" \t")));
        assertThrows(IllegalArgumentException.class,
                () -> new HazelcastFencedLockTemplate(instance, Set.of(JOB + "@default")));
        verifyNoInteractions(instance, cp, lock);
    }

    @Test
    void rejectsInvalidCallsWithoutContactingHazelcast() {
        assertThrows(NullPointerException.class, () -> template.execute(null, ZERO, UNEXPECTED_ACTION));
        assertThrows(NullPointerException.class, () -> template.execute(JOB, null, UNEXPECTED_ACTION));
        assertThrows(NullPointerException.class, () -> template.execute(JOB, ZERO, null));

        for (String name : new String[]{"", " \t", "unknown", JOB + "@default"}) {
            assertThrows(IllegalArgumentException.class, () -> template.execute(name, ZERO, UNEXPECTED_ACTION));
        }
        for (Duration timeout : new Duration[]{Duration.ofMillis(-1), Duration.ofNanos(-1), Duration.ofNanos(1),
                Duration.ofMillis(1).plusNanos(1), Duration.ofMillis(Long.MAX_VALUE).plusMillis(1)}) {
            assertThrows(IllegalArgumentException.class, () -> template.execute(JOB, timeout, UNEXPECTED_ACTION),
                    timeout.toString());
        }
        verifyNoInteractions(instance, cp, lock);
        assertReusable();
    }

    @Test
    void snapshotsTheAllowlist() {
        Set<String> names = new HashSet<>(Set.of(JOB));
        template = new HazelcastFencedLockTemplate(instance, names);
        names.remove(JOB);
        names.add(OTHER_JOB);

        assertThrows(IllegalArgumentException.class, () -> template.execute(OTHER_JOB, ZERO, UNEXPECTED_ACTION));
        verifyNoInteractions(instance, cp, lock);
        when(lock.tryLockAndGetFence()).thenReturn(FENCE);
        assertEquals(FENCE, template.execute(JOB, ZERO, Long::valueOf).longValue());
        verifyImmediateAttempt(true);
    }

    @Test
    void runsTheImmediateActionOnceBetweenAcquisitionAndReleaseOnTheCallingThread() {
        Thread caller = Thread.currentThread();
        Object result = new Object();
        LongFunction<Object> action = mock();
        when(lock.tryLockAndGetFence()).thenAnswer(call -> {
            assertSame(caller, Thread.currentThread());
            return FENCE;
        });
        when(action.apply(FENCE)).thenAnswer(call -> {
            assertSame(caller, Thread.currentThread());
            return result;
        });
        doAnswer(call -> {
            assertSame(caller, Thread.currentThread());
            return null;
        }).when(lock).unlock();

        assertSame(result, template.execute(JOB, ZERO, action));

        InOrder order = inOrder(instance, cp, lock, action);
        verifyLookup(order);
        order.verify(lock).tryLockAndGetFence();
        order.verify(action).apply(FENCE);
        order.verify(lock).unlock();
        verifyNoMoreInteractions(instance, cp, lock, action);
    }

    @Test
    void forwardsTheLargestWholeMillisecondTimeoutAndReturnsNull() {
        LongFunction<Object> action = mock();
        when(lock.tryLockAndGetFence(Long.MAX_VALUE, MILLISECONDS)).thenReturn(FENCE);

        assertNull(template.execute(JOB, Duration.ofMillis(Long.MAX_VALUE), action));

        InOrder order = inOrder(instance, cp, lock, action);
        verifyLookup(order);
        order.verify(lock).tryLockAndGetFence(Long.MAX_VALUE, MILLISECONDS);
        order.verify(action).apply(FENCE);
        order.verify(lock).unlock();
        verifyNoMoreInteractions(instance, cp, lock, action);
    }

    @Test
    void propagatesCommunityLookupRefusalWithoutFallback() {
        UnsupportedOperationException refusal = new UnsupportedOperationException("CP lock unavailable");
        when(cp.getLock(JOB)).thenThrow(refusal);

        assertSame(refusal, assertThrows(UnsupportedOperationException.class,
                () -> template.execute(JOB, ZERO, UNEXPECTED_ACTION)));

        lookupOrder();
        verifyNoMoreInteractions(instance, cp, lock);
        doReturn(lock).when(cp).getLock(JOB);
        assertReusable();
    }

    @Test
    void mapsContentionWithoutRunningTheActionOrUnlocking() {
        when(lock.tryLockAndGetFence()).thenReturn(FencedLock.INVALID_FENCE);
        assertThrows(LockNotAcquiredException.class, () -> template.execute(JOB, ZERO, UNEXPECTED_ACTION));
        verifyImmediateAttempt(false);

        clearInvocations(instance, cp, lock);
        when(lock.tryLockAndGetFence(37L, MILLISECONDS)).thenReturn(FencedLock.INVALID_FENCE);
        assertThrows(LockNotAcquiredException.class,
                () -> template.execute(JOB, Duration.ofMillis(37), UNEXPECTED_ACTION));
        lookupOrder().verify(lock).tryLockAndGetFence(37L, MILLISECONDS);
        verifyNoMoreInteractions(instance, cp, lock);
        assertReusable();
    }

    @Test
    void propagatesIndeterminateAcquisitionWithoutRetryingOrUnlocking() {
        IndeterminateOperationStateException failure = new IndeterminateOperationStateException("Acquisition unknown");
        when(lock.tryLockAndGetFence()).thenThrow(failure);

        assertSame(failure, assertThrows(IndeterminateOperationStateException.class,
                () -> template.execute(JOB, ZERO, UNEXPECTED_ACTION)));

        verifyImmediateAttempt(false);
        assertReusable();
    }

    @Test
    void rejectsANegativeTokenWithoutRunningTheActionOrUnlocking() {
        when(lock.tryLockAndGetFence()).thenReturn(-1L);

        assertThrows(IllegalStateException.class, () -> template.execute(JOB, ZERO, UNEXPECTED_ACTION));

        verifyImmediateAttempt(false);
        assertReusable();
    }

    @Test
    void rejectsAnInterruptedCallerBeforeLookupAndPreservesTheFlag() {
        Thread.currentThread().interrupt();
        try {
            assertThrows(CancellationException.class, () -> template.execute(JOB, ZERO, UNEXPECTED_ACTION));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verifyNoInteractions(instance, cp, lock);
        assertReusable();
    }

    @Test
    void releasesAGrantWhenInterruptedBeforeTheActionAndPreservesTheFlag() {
        when(lock.tryLockAndGetFence(37L, MILLISECONDS)).thenAnswer(call -> {
            Thread.currentThread().interrupt();
            return FENCE;
        });
        doAnswer(call -> {
            assertTrue(Thread.interrupted());
            return null;
        }).when(lock).unlock();
        try {
            assertThrows(CancellationException.class,
                    () -> template.execute(JOB, Duration.ofMillis(37), UNEXPECTED_ACTION));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }

        InOrder order = lookupOrder();
        order.verify(lock).tryLockAndGetFence(37L, MILLISECONDS);
        order.verify(lock).unlock();
        verifyNoMoreInteractions(instance, cp, lock);
        assertReusable();
    }

    @Test
    void rejectsNestedCallsWithoutClearingTheOuterGuard() {
        when(lock.tryLockAndGetFence()).thenReturn(FENCE);
        HazelcastFencedLockTemplate second = new HazelcastFencedLockTemplate(instance, Set.of(JOB));

        assertEquals(FENCE, template.execute(JOB, ZERO, fence -> {
            assertThrows(IllegalStateException.class, () -> template.execute(JOB, ZERO, UNEXPECTED_ACTION));
            assertThrows(IllegalStateException.class, () -> template.execute(OTHER_JOB, ZERO, UNEXPECTED_ACTION));
            assertThrows(IllegalStateException.class, () -> second.execute(JOB, ZERO, UNEXPECTED_ACTION));
            return fence;
        }).longValue());

        verifyImmediateAttempt(true);
        assertReusable();
    }

    @Test
    void releasesAfterAnActionFailureAndPropagatesTheSameFailure() {
        RuntimeException failure = new RuntimeException("Action failed");
        when(lock.tryLockAndGetFence()).thenReturn(FENCE);

        assertSame(failure, assertThrows(RuntimeException.class, () -> template.execute(JOB, ZERO, fence -> {
            throw failure;
        })));
        assertEquals(0, failure.getSuppressed().length);

        verifyImmediateAttempt(true);
        assertReusable();
    }

    @Test
    void propagatesOwnershipLossAfterASuccessfulActionWithoutRetryingRelease() {
        LockOwnershipLostException failure = new LockOwnershipLostException("Ownership lost");
        when(lock.tryLockAndGetFence()).thenReturn(FENCE);
        doThrow(failure).when(lock).unlock();
        LongFunction<Object> action = mock();

        assertSame(failure, assertThrows(LockOwnershipLostException.class, () -> template.execute(JOB, ZERO, action)));

        InOrder order = inOrder(instance, cp, lock, action);
        verifyLookup(order);
        order.verify(lock).tryLockAndGetFence();
        order.verify(action).apply(FENCE);
        order.verify(lock).unlock();
        verifyNoMoreInteractions(instance, cp, lock, action);
        assertReusable();
    }

    @Test
    void preservesAnActionErrorAndSuppressesTheDistinctReleaseFailure() {
        AssertionError actionFailure = new AssertionError("Action failed");
        LockOwnershipLostException releaseFailure = new LockOwnershipLostException("Ownership lost");
        when(lock.tryLockAndGetFence()).thenReturn(FENCE);
        doThrow(releaseFailure).when(lock).unlock();

        assertSame(actionFailure, assertThrows(AssertionError.class, () -> template.execute(JOB, ZERO, fence -> {
            throw actionFailure;
        })));
        assertArrayEquals(new Throwable[]{releaseFailure}, actionFailure.getSuppressed());

        verifyImmediateAttempt(true);
        assertReusable();
    }

    @Test
    void preservesCheckedFailuresFromOtherJvmLanguages() {
        var failure = new java.io.IOException("write failed");
        var lost = new LockOwnershipLostException("ownership lost");
        when(lock.tryLockAndGetFence()).thenReturn(FENCE);
        doThrow(lost).when(lock).unlock();
        LongFunction<Object> action = mock();
        when(action.apply(FENCE)).thenAnswer(invocation -> { throw failure; });

        assertSame(failure, assertThrows(java.io.IOException.class, () -> template.execute(JOB, ZERO, action)));
        assertArrayEquals(new Throwable[]{lost}, failure.getSuppressed());
        verifyImmediateAttempt(true);
        assertReusable();
    }

    @Test
    void doesNotSuppressAFailureOntoItself() {
        RuntimeException sharedFailure = new RuntimeException("Action and release failed");
        when(lock.tryLockAndGetFence()).thenReturn(FENCE);
        doThrow(sharedFailure).when(lock).unlock();

        assertSame(sharedFailure, assertThrows(RuntimeException.class, () -> template.execute(JOB, ZERO, fence -> {
            throw sharedFailure;
        })));
        assertEquals(0, sharedFailure.getSuppressed().length);

        verifyImmediateAttempt(true);
        assertReusable();
    }

    private InOrder lookupOrder() {
        InOrder order = inOrder(instance, cp, lock);
        verifyLookup(order);
        return order;
    }

    private void verifyLookup(InOrder order) {
        order.verify(instance).getCPSubsystem();
        order.verify(cp).getLock(JOB);
    }

    private void verifyImmediateAttempt(boolean released) {
        InOrder order = lookupOrder();
        order.verify(lock).tryLockAndGetFence();
        if (released) {
            order.verify(lock).unlock();
        }
        verifyNoMoreInteractions(instance, cp, lock);
    }

    private void assertReusable() {
        // The previous attempt has already been verified; reuse the template on this thread.
        clearInvocations(lock);
        doReturn(FENCE).when(lock).tryLockAndGetFence();
        doNothing().when(lock).unlock();
        LongFunction<Object> action = mock();
        Object result = new Object();
        when(action.apply(FENCE)).thenReturn(result);

        assertSame(result, template.execute(JOB, ZERO, action));

        InOrder order = inOrder(lock, action);
        order.verify(lock).tryLockAndGetFence();
        order.verify(action).apply(FENCE);
        order.verify(lock).unlock();
        verifyNoMoreInteractions(lock, action);
    }
}
