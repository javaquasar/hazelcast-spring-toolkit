package sample.tracing;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Function;
import java.util.function.LongSupplier;

import static io.opentelemetry.api.common.AttributeKey.stringKey;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;

final class LookupControls {
    static final String HIT = "book-hit", MISS = "book-miss", TITLE = "Benchmark book";
    static final Duration BUDGET = Duration.ofSeconds(10);
    private static final SpanContext PARENT_SPAN = SpanContext.create(
            "0123456789abcdef0123456789abcdef", "0123456789abcdef", TraceFlags.getSampled(), TraceState.getDefault());
    private static final Context PARENT = Context.root().with(Span.wrap(PARENT_SPAN));

    private LookupControls() {}

    static String key(String result) {
        return switch (result) {
            case "hit" -> HIT;
            case "miss" -> MISS;
            default -> throw new IllegalArgumentException("Unknown result: " + result);
        };
    }

    static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(BUDGET.toMillis(), MILLISECONDS);
    }

    static Optional<String> direct(Function<String, CompletionStage<String>> read, String key) throws Exception {
        return Optional.ofNullable(await(read.apply(key)));
    }

    static void result(String key, Optional<String> actual) {
        check(Optional.ofNullable(HIT.equals(key) ? TITLE : null).equals(actual), "Incorrect lookup result");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    static void verify(String mode, ThreadPoolExecutor worker, CheckedRead read,
                       ThreadPoolExecutor completer, LongSupplier memberReads) throws Exception {
        var probe = new TraceProbe();
        try (var controls = new Trial()) {
            var provider = controls.provider(mode, probe);
            for (String key : List.of(HIT, MISS)) {
                long before = memberReads == null ? 0 : memberReads.getAsLong();
                int[] reads = {0};
                var observation = new ReadObservation();
                Function<String, CompletionStage<String>> observed = id -> {
                    reads[0]++;
                    check(key.equals(id), "Unexpected read key");
                    observation.dispatchThread = Thread.currentThread();
                    observation.dispatchSpan = Span.current().getSpanContext();
                    return read.apply(id, observation);
                };

                if ("direct".equals(mode)) {
                    result(key, direct(observed, key));
                    check(observation.dispatchThread == Thread.currentThread(), "Direct read left the caller");
                } else {
                    var lookup = lookup(worker, observed, provider).decoding(value -> {
                        observation.decodeSpan = Span.current().getSpanContext();
                        return value;
                    });
                    result(key, lookup.find(key, BUDGET));
                    check(observation.dispatchThread == idle(worker), "Read bypassed the worker");
                }

                if (completer != null) {
                    Thread completionThread = idle(completer);
                    check(observation.callbackCount == 1 && observation.callbackThread == completionThread
                                    && completionThread != observation.dispatchThread,
                            "Callback did not execute once on the completer");
                }
                check(reads[0] == 1, "Expected one read without retry");
                check(memberReads == null || memberReads.getAsLong() == before + 1, "Expected one member read");
                check(Context.current() == PARENT, "Caller context was not restored");
                probe.verify(mode, key, observation);
            }
        }
    }

    static BookLookup lookup(ThreadPoolExecutor worker, Function<String, CompletionStage<String>> read,
                             SdkTracerProvider provider) {
        var lookup = new BookLookup(worker, read);
        return provider == null ? lookup : lookup.traced(provider.get("sample.tracing"));
    }

    static Thread idle(ThreadPoolExecutor pool) throws Exception {
        Thread thread = pool.submit(() -> {
            check(!Span.current().getSpanContext().isValid(), "Executor leaked trace context");
            return Thread.currentThread();
        }).get(BUDGET.toMillis(), MILLISECONDS);
        check(pool.getQueue().isEmpty(), "Executor has pending work");
        return thread;
    }

    @FunctionalInterface
    interface CheckedRead {
        CompletionStage<String> apply(String key, ReadObservation observation);
    }

    static final class ReadObservation {
        Thread dispatchThread;
        Thread callbackThread;
        int callbackCount;
        SpanContext dispatchSpan;
        SpanContext decodeSpan;
    }

    @FunctionalInterface
    interface Setup {
        void run(Trial trial) throws Exception;
    }

    static final class Trial implements AutoCloseable {
        private final Deque<AutoCloseable> resources = new ArrayDeque<>();
        private AutoCloseable restore;

        static Trial start(Setup setup) throws Exception {
            var trial = new Trial();
            Context previous = Context.current();
            var scope = PARENT.makeCurrent();
            trial.restore = () -> {
                scope.close();
                check(Context.current() == previous, "Trial scope was not restored");
            };
            try {
                setup.run(trial);
                return trial;
            } catch (Exception | Error failure) {
                try {
                    try {
                        trial.restore.close();
                    } finally {
                        trial.close();
                    }
                } catch (Exception | Error cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        void finish() throws Exception {
            try {
                restore.close();
            } finally {
                OperationCount.finish(this);
            }
        }

        void add(AutoCloseable resource) {
            resources.push(resource);
        }

        ThreadPoolExecutor worker(String name) throws Exception {
            var pool = new ThreadPoolExecutor(1, 1, 0, SECONDS, new ArrayBlockingQueue<>(1), task -> {
                var thread = new Thread(task, name);
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
            add(() -> {
                try {
                    idle(pool);
                } finally {
                    pool.shutdown();
                    try {
                        check(pool.awaitTermination(BUDGET.toMillis(), MILLISECONDS), "Executor did not stop");
                    } finally {
                        if (!pool.isTerminated()) pool.shutdownNow();
                    }
                }
            });
            check(pool.prestartCoreThread(), "Executor did not prestart");
            idle(pool);
            return pool;
        }

        SdkTracerProvider provider(String mode, TraceProbe probe) {
            if ("direct".equals(mode) || "plain".equals(mode)) return null;
            var builder = SdkTracerProvider.builder().setSampler(switch (mode) {
                case "unsampled" -> Sampler.alwaysOff();
                case "recording", "export" -> Sampler.alwaysOn();
                default -> throw new IllegalArgumentException("Unknown mode: " + mode);
            });
            if (probe != null) builder.addSpanProcessor(probe);
            if ("export".equals(mode)) {
                var exporter = probe == null ? new DiscardingExporter() : new DiscardingExporter() {
                    @Override public CompletableResultCode export(Collection<SpanData> spans) {
                        probe.exports.addAll(spans);
                        return super.export(spans);
                    }
                };
                builder.addSpanProcessor(SimpleSpanProcessor.create(exporter));
            }
            var provider = builder.build();
            add(() -> check(provider.shutdown().join(BUDGET.toMillis(), MILLISECONDS).isSuccess(),
                    "Trace provider did not stop"));
            return provider;
        }

        @Override public void close() throws Exception {
            Throwable failure = null;
            while (!resources.isEmpty()) {
                try {
                    resources.pop().close();
                } catch (Exception | Error cleanup) {
                    if (failure == null) failure = cleanup;
                    else failure.addSuppressed(cleanup);
                }
            }
            if (failure instanceof Exception exception) throw exception;
            if (failure instanceof Error error) throw error;
        }
    }

    private static final class TraceProbe implements SpanProcessor {
        private final List<SpanData> recorded = new ArrayList<>();
        private final List<SpanData> exports = new ArrayList<>();

        @Override public boolean isStartRequired() { return false; }
        @Override public void onStart(Context parent, ReadWriteSpan span) {}
        @Override public boolean isEndRequired() { return true; }
        @Override public void onEnd(ReadableSpan span) { recorded.add(span.toSpanData()); }

        void verify(String mode, String key, ReadObservation observation) {
            boolean recording = "recording".equals(mode) || "export".equals(mode);
            boolean traced = recording || "unsampled".equals(mode);
            SpanContext span = observation.dispatchSpan;
            if (traced) {
                check(span.isValid() && span.getTraceId().equals(PARENT_SPAN.getTraceId())
                        && !span.getSpanId().equals(PARENT_SPAN.getSpanId()) && span.isSampled() == recording,
                        "Unexpected lookup span or sampling decision");
            } else {
                check(span.equals("direct".equals(mode) ? PARENT_SPAN : SpanContext.getInvalid()),
                        "Unexpected untraced read context");
            }
            if (HIT.equals(key) && !"direct".equals(mode)) {
                check(span.equals(observation.decodeSpan), "Lookup context did not reach decoding");
            } else {
                check(observation.decodeSpan == null, "Unexpected decoding");
            }
            check(recorded.size() == (recording ? 1 : 0), "Unexpected recorded span count");
            check(exports.size() == ("export".equals(mode) ? 1 : 0), "Unexpected export count");
            for (SpanData ended : recorded) verifySpan(ended, span, key);
            for (SpanData ended : exports) verifySpan(ended, span, key);
            recorded.clear();
            exports.clear();
        }

        private static void verifySpan(SpanData ended, SpanContext span, String key) {
            check(ended.hasEnded() && "book.lookup".equals(ended.getName()), "Expected a finished lookup span");
            check(span.equals(ended.getSpanContext()) && PARENT_SPAN.equals(ended.getParentSpanContext()),
                    "Unexpected lookup span or parent");
            var attributes = Attributes.of(stringKey("book.lookup.outcome"), HIT.equals(key) ? "found" : "missing");
            check(ended.getTotalAttributeCount() == 1 && attributes.asMap().equals(ended.getAttributes().asMap()),
                    "Unexpected lookup outcome or attributes");
            check(ended.getStatus().getStatusCode() == StatusCode.UNSET && ended.getEvents().isEmpty()
                    && ended.getLinks().isEmpty(), "Unexpected lookup status, events or links");
        }
    }

    private static class DiscardingExporter implements SpanExporter {
        @Override public CompletableResultCode export(Collection<SpanData> spans) {
            return CompletableResultCode.ofSuccess();
        }

        @Override public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
        @Override public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
    }
}
