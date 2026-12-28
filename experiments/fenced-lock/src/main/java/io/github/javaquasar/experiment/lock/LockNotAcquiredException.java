package io.github.javaquasar.experiment.lock;

/** The lock returned INVALID_FENCE. This does not imply the wait interval elapsed. */
public final class LockNotAcquiredException extends RuntimeException {
    LockNotAcquiredException(String name) {
        super("No fence granted for " + name);
    }
}
