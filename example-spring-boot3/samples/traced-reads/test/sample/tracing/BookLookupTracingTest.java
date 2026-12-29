package sample.tracing;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(90)
class BookLookupTracingTest {
    private final TraceFixture f = new TraceFixture();

    @AfterEach
    void close() throws InterruptedException {
        f.close();
    }

    @Test void parentedHit() throws Exception { ThreadCases.parentedHit(f); }
    @Test void rootMiss() throws Exception { ThreadCases.rootMiss(f); }
    @Test void reusedThreads() throws Exception { ThreadCases.reusedThreads(f); }
    @Test void readFailures() throws Exception { DiagnosticCases.readFailures(f); }
    @Test void lateCompletion() throws Exception { ThreadCases.lateCompletion(f); }
    @Test void interruptedWait() throws Exception { ThreadCases.interruptedWait(f); }
    @Test void rejectedSubmission() throws Exception { ThreadCases.rejectedSubmission(f); }
    @Test void boundedDiagnostics() throws Exception { DiagnosticCases.boundedDiagnostics(f); }
    @Test void liveBookLookup() throws Exception { DiagnosticCases.liveBookLookup(f); }

    @Test
    void telemetryIsolation() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger exported = new AtomicInteger();
        SpanExporter failing = new SpanExporter() {
            public CompletableResultCode export(Collection<SpanData> spans) {
                exported.addAndGet(spans.size());
                return CompletableResultCode.ofFailure();
            }
            public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
        };
        var cause = new IllegalStateException("read failed");
        var plain = new BookLookup(f.worker, id -> {
            calls.incrementAndGet();
            return id.equals("ok") ? CompletableFuture.completedFuture("title") : CompletableFuture.failedFuture(cause);
        });
        try (var off = SdkTracerProvider.builder().setSampler(Sampler.alwaysOff()).build();
             var broken = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(failing)).build()) {
            var budget = Duration.ofSeconds(5);
            for (var lookup : List.of(plain, plain.traced(off.get("sample.tracing")),
                    plain.traced(broken.get("sample.tracing")))) {
                assertEquals(0, exported.get());
                assertEquals(Optional.of("title"), lookup.find("ok", budget));
                assertSame(cause, assertThrows(IllegalStateException.class, () -> lookup.find("error", budget)));
            }
            assertEquals(6, calls.get());
            assertEquals(2, exported.get());
            assertTrue(f.exporter.getFinishedSpanItems().isEmpty());
        }
    }
}
