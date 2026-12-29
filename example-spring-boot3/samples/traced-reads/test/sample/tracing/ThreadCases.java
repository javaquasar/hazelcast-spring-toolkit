package sample.tracing;

import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

final class ThreadCases {
    private static final Duration BUDGET = Duration.ofSeconds(30);
    private static final long WAIT_SECONDS = 5;
    private static final Context CALLBACK_CONTEXT =
            Context.root().with(ContextKey.named("callback.previous"), "previous");

    private ThreadCases() {
    }

    static void parentedHit(TraceFixture f) throws Exception {
        Span parent = f.tracer.spanBuilder("request").setNoParent().startSpan();
        Context caller = Context.root().with(parent);
        AtomicInteger reads = new AtomicInteger();
        AtomicReference<SpanContext> worker = new AtomicReference<>();
        BookLookup plain = new BookLookup(f.worker, id -> {
            worker.set(Span.current().getSpanContext());
            reads.incrementAndGet();
            return CompletableFuture.completedFuture("title");
        });
        try (Scope ignored = caller.makeCurrent()) {
            assertEquals(Optional.of("title"), plain.find("id", BUDGET));
            assertEquals(SpanContext.getInvalid(), worker.get());
            assertEquals(1, reads.get());
            assertTrue(f.spans().isEmpty());
            assertSame(caller, Context.current());
            assertWorkerRestored(f);

            assertEquals(Optional.of("title"), plain.traced(f.tracer).find("id", BUDGET));
            assertEquals(2, reads.get());
            assertSame(caller, Context.current());
            SpanData span = onlySpan(f, caller, "found", StatusCode.UNSET);
            assertEquals(span.getSpanContext(), worker.get());
            assertWorkerRestored(f);
        } finally {
            parent.end();
        }
    }

    static void rootMiss(TraceFixture f) throws Exception {
        Context root = Context.root();
        CompletableFuture<String> completed = CompletableFuture.completedFuture(null);
        AtomicReference<SpanContext> worker = new AtomicReference<>();
        BookLookup lookup = new BookLookup(f.worker, id -> {
            worker.set(Span.current().getSpanContext());
            return completed;
        }).traced(f.tracer);
        try (Scope ignored = root.makeCurrent()) {
            assertEquals(Optional.empty(), lookup.find("id", BUDGET));
            assertSame(root, Context.current());
            SpanData span = onlySpan(f, root, "missing", StatusCode.UNSET);
            assertEquals(span.getSpanContext(), worker.get());
            assertWorkerRestored(f);
        }
    }

    static void reusedThreads(TraceFixture f) throws Exception {
        ExecutorService callback = Executors.newSingleThreadExecutor();
        try {
            for (int i = 0; i < 3; i++) {
                Span parent = i == 2 ? Span.getInvalid()
                        : f.tracer.spanBuilder("request-" + i).setNoParent().startSpan();
                Context caller = i == 2 ? Context.root() : Context.root().with(parent);
                try {
                    reusedLookup(f, callback, caller, i);
                } finally {
                    parent.end();
                }
            }
        } finally {
            stop(callback);
        }
    }

    private static void reusedLookup(TraceFixture f, ExecutorService callback, Context caller, int index)
            throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CompletableFuture<String> pending = new CompletableFuture<>();
        AtomicReference<SpanContext> worker = new AtomicReference<>();
        AtomicReference<SpanContext> decoder = new AtomicReference<>();
        AtomicReference<Thread> decoderThread = new AtomicReference<>();
        AtomicInteger reads = new AtomicInteger();
        BookLookup lookup = new BookLookup(f.worker, id -> {
            reads.incrementAndGet();
            worker.set(Span.current().getSpanContext());
            started.countDown();
            return pending;
        }).traced(f.tracer).decoding(title -> {
            decoderThread.set(Thread.currentThread());
            decoder.set(Span.current().getSpanContext());
            return title;
        }).waiting((result, remaining) -> {
            assertSame(caller, Context.current());
            awaitPending(f, started, result);
            assertEquals(index, f.spans().size(), "pending lookup must not be exported");
            get(callback.submit(() -> {
                assertSame(Context.root(), Context.current());
                try (Scope ignored = CALLBACK_CONTEXT.makeCurrent()) {
                    assertTrue(pending.complete("title"));
                    assertSame(Thread.currentThread(), decoderThread.get());
                    assertSame(CALLBACK_CONTEXT, Context.current());
                }
                assertSame(Context.root(), Context.current());
            }));
            return result.get(Math.min(remaining, SECONDS.toNanos(WAIT_SECONDS)), NANOSECONDS);
        });
        try (Scope ignored = caller.makeCurrent()) {
            assertEquals(Optional.of("title"), lookup.find("id", BUDGET));
            assertSame(caller, Context.current());
            assertEquals(1, reads.get());
            List<SpanData> spans = f.spans();
            assertEquals(index + 1, spans.size());
            SpanData span = spans.get(index);
            checkSpan(span, caller, "found", StatusCode.UNSET);
            assertEquals(span.getSpanContext(), worker.get());
            assertEquals(span.getSpanContext(), decoder.get());
            assertWorkerRestored(f);
        }
    }

    static void lateCompletion(TraceFixture f) throws Exception {
        ExecutorService callback = Executors.newSingleThreadExecutor();
        try {
            CountDownLatch started = new CountDownLatch(1);
            CompletableFuture<String> pending = new CompletableFuture<>();
            AtomicInteger reads = new AtomicInteger();
            AtomicInteger decodes = new AtomicInteger();
            Context caller = Context.current();
            BookLookup lookup = new BookLookup(f.worker, id -> {
                reads.incrementAndGet();
                started.countDown();
                return pending;
            }).traced(f.tracer).decoding(title -> {
                decodes.incrementAndGet();
                return title;
            }).waiting((result, remaining) -> {
                awaitPending(f, started, result);
                assertTrue(f.spans().isEmpty());
                throw new TimeoutException();
            });

            assertThrows(TimeoutException.class, () -> lookup.find("id", BUDGET));
            assertSame(caller, Context.current());
            SpanData timedOut = onlySpan(f, caller, "timeout", StatusCode.ERROR);
            get(callback.submit(() -> {
                try (Scope ignored = CALLBACK_CONTEXT.makeCurrent()) {
                    assertTrue(pending.complete("too late"));
                    assertSame(CALLBACK_CONTEXT, Context.current());
                }
                assertSame(Context.root(), Context.current());
            }));
            assertWorkerRestored(f);
            assertEquals(0, decodes.get());
            assertEquals(1, reads.get());
            assertEquals(timedOut, onlySpan(f, caller, "timeout", StatusCode.ERROR));
            // Hold the submitted task outside the queue, as if a worker just took it.
            CountDownLatch blocked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<?> busy = f.worker.submit(() -> {
                blocked.countDown();
                await(release);
                return null;
            });
            try {
                await(blocked);
                AtomicReference<Runnable> claimed = new AtomicReference<>();
                BookLookup queued = lookup.waiting((result, remaining) -> {
                    claimed.set(f.worker.getQueue().remove());
                    throw new TimeoutException();
                });
                assertThrows(TimeoutException.class, () -> queued.find("queued", BUDGET));
                claimed.get().run();
                assertEquals(1, reads.get(), "No dispatch after withdrawal");
                assertSame(caller, Context.current());
                assertEquals(2, f.spans().size());
                checkSpan(f.spans().get(1), caller, "timeout", StatusCode.ERROR);
            } finally {
                release.countDown();
            }
            get(busy);
        } finally {
            stop(callback);
        }
    }

    static void interruptedWait(TraceFixture f) throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CompletableFuture<String> pending = new CompletableFuture<>();
        AtomicInteger reads = new AtomicInteger();
        Function<String, CompletionStage<String>> borrowedRead = id -> {
            if (reads.incrementAndGet() == 1) {
                started.countDown();
                return pending;
            }
            return CompletableFuture.completedFuture("still usable");
        };
        BookLookup plain = new BookLookup(f.worker, borrowedRead);
        BookLookup lookup = plain.traced(f.tracer).waiting((result, remaining) -> {
            awaitPending(f, started, result);
            Thread.currentThread().interrupt();
            return result.get(remaining, NANOSECONDS);
        });
        Context caller = Context.current();
        try {
            assertThrows(InterruptedException.class, () -> lookup.find("id", BUDGET));
            assertTrue(Thread.currentThread().isInterrupted());
            assertSame(caller, Context.current());
        } finally {
            Thread.interrupted();
        }
        onlySpan(f, caller, "interrupted", StatusCode.ERROR);
        assertEquals(1, reads.get());
        pending.complete("too late");
        assertEquals(Optional.of("still usable"), plain.find("id", BUDGET));
        assertSame(caller, Context.current());
        assertWorkerRestored(f);
        assertEquals(2, reads.get());
        onlySpan(f, caller, "interrupted", StatusCode.ERROR);
    }

    static void rejectedSubmission(TraceFixture f) throws Exception {
        CountDownLatch occupied = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger rejections = new AtomicInteger();
        RejectedExecutionHandler handler = f.worker.getRejectedExecutionHandler();
        Context caller = Context.current();
        BookLookup lookup = new BookLookup(f.worker, id -> {
            reads.incrementAndGet();
            return CompletableFuture.completedFuture("unexpected");
        }).traced(f.tracer);
        Future<?> running = f.worker.submit(() -> {
            occupied.countDown();
            await(release);
            return null;
        });
        Future<?> queued;
        try {
            await(occupied);
            queued = f.worker.submit(() -> assertSame(Context.root(), Context.current()));
            f.worker.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy() {
                @Override
                public void rejectedExecution(Runnable task, ThreadPoolExecutor pool) {
                    rejections.incrementAndGet();
                    handler.rejectedExecution(task, pool);
                }
            });
            assertThrows(RejectedExecutionException.class, () -> lookup.find("id", BUDGET));
            assertSame(caller, Context.current());
        } finally {
            f.worker.setRejectedExecutionHandler(handler);
            release.countDown();
        }
        get(running);
        get(queued);
        assertEquals(0, reads.get());
        assertEquals(1, rejections.get());
        onlySpan(f, caller, "rejected", StatusCode.ERROR);
    }

    private static void awaitPending(TraceFixture f, CountDownLatch started, CompletableFuture<?> result)
            throws InterruptedException, ExecutionException, TimeoutException {
        await(started);
        // The probe runs after the single worker has registered the completion handler.
        assertWorkerRestored(f);
        assertFalse(result.isDone());
    }

    private static void assertWorkerRestored(TraceFixture f)
            throws InterruptedException, ExecutionException, TimeoutException {
        assertSame(Context.root(), get(f.worker.submit(Context::current)));
    }

    private static SpanData onlySpan(TraceFixture f, Context caller, String outcome, StatusCode status) {
        List<SpanData> spans = f.spans();
        assertEquals(1, spans.size());
        SpanData span = spans.get(0);
        checkSpan(span, caller, outcome, status);
        return span;
    }

    private static void checkSpan(SpanData span, Context caller, String outcome, StatusCode status) {
        SpanContext parent = Span.fromContext(caller).getSpanContext();
        assertEquals(parent, span.getParentSpanContext());
        if (parent.isValid()) {
            assertEquals(parent.getTraceId(), span.getTraceId());
        }
        assertTrue(span.getSpanContext().isValid());
        assertEquals("book.lookup", span.getName());
        assertEquals("sample.tracing", span.getInstrumentationScopeInfo().getName());
        assertEquals(SpanKind.INTERNAL, span.getKind());
        assertEquals(Attributes.of(AttributeKey.stringKey("book.lookup.outcome"), outcome).asMap(),
                span.getAttributes().asMap());
        assertEquals(status, span.getStatus().getStatusCode());
        assertEquals("", span.getStatus().getDescription());
        assertTrue(span.getEvents().isEmpty());
        assertTrue(span.getLinks().isEmpty());
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(WAIT_SECONDS, SECONDS), "latch did not open");
    }

    private static <T> T get(Future<T> future) throws InterruptedException, ExecutionException, TimeoutException {
        return future.get(WAIT_SECONDS, SECONDS);
    }

    private static void stop(ExecutorService executor) throws InterruptedException {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(WAIT_SECONDS, SECONDS), "callback executor did not stop");
    }
}
