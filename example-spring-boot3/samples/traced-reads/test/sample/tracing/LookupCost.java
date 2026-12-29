package sample.tracing;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;

import java.time.Duration;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Local diagnostic only. No cluster, retained spans or timing assertions. */
public final class LookupCost {
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        int warmup = 5_000;
        int iterations = 20_000;
        var budget = Duration.ofSeconds(5);
        var calls = new AtomicInteger();
        var exports = new AtomicInteger();
        var builders = new AtomicInteger();
        var starts = new AtomicInteger();
        var ends = new AtomicInteger();
        var counter = new SpanProcessor() {
            public boolean isStartRequired() { return true; }
            public boolean isEndRequired() { return true; }
            public void onStart(Context parent, ReadWriteSpan span) { starts.incrementAndGet(); }
            public void onEnd(ReadableSpan span) { ends.incrementAndGet(); }
        };
        var exporter = new SpanExporter() {
            public CompletableResultCode export(Collection<SpanData> spans) {
                exports.addAndGet(spans.size());
                return CompletableResultCode.ofSuccess();
            }
            public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
        };
        try (var f = new TraceFixture();
             var provider = SdkTracerProvider.builder()
                     .setSampler(mode.equals("unsampled") ? Sampler.alwaysOff() : Sampler.alwaysOn())
                     .addSpanProcessor(counter).addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()) {
            var tracer = provider.get("sample.tracing");
            var value = CompletableFuture.completedFuture("title");
            var plain = new BookLookup(f.worker, id -> {
                calls.incrementAndGet();
                return value;
            });
            // Count tracing entry independently from sampled span exports.
            var lookup = switch (mode) {
                case "plain", "disabled" -> plain;
                case "unsampled", "recording" -> plain.traced(name -> {
                    builders.incrementAndGet();
                    return tracer.spanBuilder(name);
                });
                default -> throw new IllegalArgumentException(mode);
            };
            long start = 0;
            for (int i = -warmup; i < iterations; i++) {
                if (i == 0) start = System.nanoTime();
                if (!lookup.find("id", budget).orElseThrow().equals("title")) throw new AssertionError();
            }
            long elapsed = System.nanoTime() - start;
            f.worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            int total = iterations + warmup;
            if (calls.get() != total || !f.worker.getQueue().isEmpty()
                    || builders.get() != (lookup == plain ? 0 : total)
                    || starts.get() != ends.get() || ends.get() != exports.get()
                    || exports.get() != (mode.equals("recording") ? total : 0)) throw new AssertionError();
            System.out.printf("%s %d ns/read calls=%d builders=%d starts=%d ends=%d exports=%d%n",
                    mode, elapsed / iterations, calls.get(), builders.get(), starts.get(), ends.get(), exports.get());
        }
    }
}
