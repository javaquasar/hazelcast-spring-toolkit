package sample.tracing;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.function.Function;

/** One caller-visible operation. The application owns the pool, map and tracer. */
public final class BookLookup {
    private final ThreadPoolExecutor worker;
    private final Function<String, CompletionStage<String>> read;
    private final Function<String, String> decode;
    private final Wait wait;
    private final Tracer tracer;

    public BookLookup(ThreadPoolExecutor worker, Function<String, CompletionStage<String>> read) {
        this(worker, read, Function.identity(), (result, nanos) -> result.get(nanos, TimeUnit.NANOSECONDS), null);
        if (!(worker.getRejectedExecutionHandler() instanceof ThreadPoolExecutor.AbortPolicy)
                || worker.getQueue().remainingCapacity() == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Use a bounded pool with AbortPolicy");
        }
    }

    private BookLookup(ThreadPoolExecutor worker, Function<String, CompletionStage<String>> read,
                       Function<String, String> decode, Wait wait, Tracer tracer) {
        this.worker = worker;
        this.read = Objects.requireNonNull(read);
        this.decode = decode;
        this.wait = wait;
        this.tracer = tracer;
    }

    public BookLookup traced(Tracer tracer) {
        return new BookLookup(worker, read, decode, wait, Objects.requireNonNull(tracer));
    }

    BookLookup decoding(Function<String, String> decode) {
        return new BookLookup(worker, read, decode, wait, tracer);
    }

    BookLookup waiting(Wait wait) {
        return new BookLookup(worker, read, decode, wait, tracer);
    }

    interface Wait {
        String await(CompletableFuture<String> result, long remainingNanos)
                throws InterruptedException, TimeoutException, ExecutionException;
    }

    public Optional<String> find(String id, Duration budget) throws InterruptedException, TimeoutException {
        long start = System.nanoTime();
        long nanos = budget.toNanos();
        if (nanos <= 0 || id.isBlank()) throw new IllegalArgumentException("Expected a positive budget and book ID");

        Context parent = tracer == null ? null : Context.current();
        Span span = tracer == null ? null : tracer.spanBuilder("book.lookup").setParent(parent).startSpan();
        Pending pending = new Pending(span == null ? null : parent.with(span), decode, start + nanos);
        Runnable task = () -> pending.dispatch(read, id);
        String outcome = "failed";
        try {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            try {
                worker.execute(task);
            } catch (RejectedExecutionException rejected) {
                outcome = "rejected";
                throw rejected;
            }
            long remaining = nanos - (System.nanoTime() - start);
            if (remaining <= 0) throw new TimeoutException();
            String title = wait.await(pending.result, remaining);
            if (System.nanoTime() - start >= nanos) throw new TimeoutException();
            outcome = title == null ? "missing" : "found";
            return Optional.ofNullable(title);
        } catch (TimeoutException expired) {
            outcome = "timeout";
            throw expired;
        } catch (InterruptedException interrupted) {
            outcome = "interrupted";
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new CompletionException(cause);
        } finally {
            pending.detach();
            if (!pending.result.isDone()) worker.remove(task);
            if (span != null) {
                span.setAttribute("book.lookup.outcome", outcome);
                if (!outcome.equals("found") && !outcome.equals("missing")) span.setStatus(StatusCode.ERROR);
                span.end();
            }
        }
    }

    // Admission and scope activation are atomic with withdrawal. Never hold the
    // monitor across user code or I/O: already admitted work may outlive the wait.
    private static final class Pending {
        final CompletableFuture<String> result = new CompletableFuture<>();
        private final long deadline;
        private Context context;
        private Function<String, String> decode;

        Pending(Context context, Function<String, String> decode, long deadline) {
            this.context = context;
            this.decode = decode;
            this.deadline = deadline;
        }

        synchronized void detach() {
            decode = null;
            context = null;
        }

        void dispatch(Function<String, CompletionStage<String>> read, String id) {
            Scope scope;
            synchronized (this) {
                if (decode == null || deadline - System.nanoTime() <= 0) return;
                scope = context == null ? null : context.makeCurrent();
            }
            try (scope) {
                read.apply(id).whenComplete(this::complete);
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
                if (failure instanceof Error error) throw error;
            }
        }

        private void complete(String value, Throwable failure) {
            Scope scope;
            Function<String, String> handler;
            synchronized (this) {
                if (decode == null || deadline - System.nanoTime() <= 0) return;
                handler = decode;
                scope = context == null ? null : context.makeCurrent();
            }
            try (scope) {
                if (failure != null) result.completeExceptionally(failure);
                else result.complete(value == null ? null : handler.apply(value));
            } catch (Throwable invalid) {
                result.completeExceptionally(invalid);
            }
        }
    }
}
