package sample.tracing;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.map.IMap;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.trace.data.SpanData;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static io.opentelemetry.api.common.AttributeKey.stringKey;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DiagnosticCases {
    private static final Duration BUDGET = Duration.ofSeconds(10);
    private static final String MARKER_PREFIX = "synthetic-tracing-";

    private DiagnosticCases() {
    }

    static void readFailures(TraceFixture f) {
        int count = 0;
        for (boolean async : new boolean[]{false, true}) {
            var input = new Markers(async ? "completion" : "throw");
            var failure = input.failure();
            var reads = new AtomicInteger();
            var plain = new BookLookup(f.worker, id -> {
                reads.incrementAndGet();
                if (async) {
                    return CompletableFuture.failedFuture(failure);
                }
                throw failure;
            });
            try (var ignored = input.context()) {
                assertSame(failure, assertThrows(IllegalStateException.class, () -> plain.find(input.id(), BUDGET)));
                assertEquals(1, reads.get());
                assertEquals(count, f.exporter.getFinishedSpanItems().size());

                var traced = plain.traced(f.tracer);
                assertSame(failure, assertThrows(IllegalStateException.class, () -> traced.find(input.id(), BUDGET)));
                assertEquals(2, reads.get());
                assertDiagnosticSpan(f, ++count, "failed");
            }
        }
    }

    static void boundedDiagnostics(TraceFixture f) throws Exception {
        var closed = new ThreadPoolExecutor(1, 1, 0, SECONDS, new ArrayBlockingQueue<>(1),
                new ThreadPoolExecutor.AbortPolicy());
        closed.shutdown();
        int count = 0;
        for (String outcome : List.of("found", "missing", "timeout", "interrupted", "rejected", "failed")) {
            var input = new Markers(outcome);
            var reads = new AtomicInteger();
            var started = new CountDownLatch(1);
            var pending = new CompletableFuture<String>();
            var failure = input.failure();
            var lookup = new BookLookup(outcome.equals("rejected") ? closed : f.worker, id -> {
                reads.incrementAndGet();
                started.countDown();
                return switch (outcome) {
                    case "missing" -> CompletableFuture.completedFuture(null);
                    case "failed" -> CompletableFuture.failedFuture(failure);
                    case "timeout", "interrupted" -> pending;
                    default -> CompletableFuture.completedFuture(input.title());
                };
            }).traced(f.tracer);
            try (var ignored = input.context()) {
                switch (outcome) {
                    case "found" -> assertTrue(Optional.of(input.title()).equals(lookup.find(input.id(), BUDGET)));
                    case "missing" -> assertEquals(Optional.empty(), lookup.find(input.id(), BUDGET));
                    case "failed" -> assertSame(failure,
                            assertThrows(IllegalStateException.class, () -> lookup.find(input.id(), BUDGET)));
                    case "rejected" -> assertThrows(RejectedExecutionException.class,
                            () -> lookup.find(input.id(), BUDGET));
                    case "timeout", "interrupted" -> assertWaitOutcome(outcome, input, lookup, started, pending);
                    default -> throw new AssertionError(outcome);
                }
                assertEquals(outcome.equals("rejected") ? 0 : 1, reads.get(), outcome);
                assertDiagnosticSpan(f, ++count, outcome);
            }
        }
    }

    private static void assertWaitOutcome(String outcome, Markers input, BookLookup lookup,
            CountDownLatch started, CompletableFuture<String> pending) {
        boolean interrupt = outcome.equals("interrupted");
        var waiting = lookup.waiting((result, remainingNanos) -> {
            assertTrue(started.await(BUDGET.toMillis(), MILLISECONDS), "Read did not start");
            if (interrupt) {
                throw new InterruptedException();
            }
            throw new TimeoutException();
        });
        try {
            Class<? extends Exception> expected = interrupt ? InterruptedException.class : TimeoutException.class;
            assertThrows(expected, () -> waiting.find(input.id(), BUDGET));
            assertEquals(interrupt, Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
            pending.complete(input.title());
        }
    }

    static void liveBookLookup(TraceFixture f) {
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            var expected = Path.of(System.getProperty("tracing.hazelcast.jar")).toRealPath();
            for (var type : List.of(Hazelcast.class, HazelcastClient.class, IMap.class)) {
                var location = type.getProtectionDomain().getCodeSource().getLocation();
                assertTrue(expected.equals(Path.of(location.toURI()).toRealPath()), "Unexpected Hazelcast origin");
            }
            var input = new Markers("live");
            String cluster = "traced-reads-" + UUID.randomUUID();
            String mapName = input.prefix() + "map-" + UUID.randomUUID();
            var config = new Config().setClusterName(cluster);
            config.setProperty("hazelcast.phone.home.enabled", "false");
            config.setProperty("hazelcast.socket.server.bind.any", "false");
            config.setProperty("hazelcast.shutdownhook.enabled", "false");
            var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
            network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
            var join = network.getJoin();
            join.getAutoDetectionConfig().setEnabled(false);
            join.getMulticastConfig().setEnabled(false);
            join.getTcpIpConfig().setEnabled(false);

            var member = Hazelcast.newHazelcastInstance(config);
            try {
                assertEquals("false", member.getConfig().getProperty("hazelcast.phone.home.enabled"));
                member.<String, String>getMap(mapName).setAsync(input.id(), input.title())
                        .toCompletableFuture().get(BUDGET.toMillis(), MILLISECONDS);
                int port = member.getCluster().getLocalMember().getAddress().getPort();
                var clientConfig = new ClientConfig().setClusterName(cluster);
                var clientNetwork = clientConfig.getNetworkConfig().setConnectionTimeout(1_000)
                        .addAddress("127.0.0.1:" + port);
                clientNetwork.getAutoDetectionConfig().setEnabled(false);
                clientConfig.getConnectionStrategyConfig().getConnectionRetryConfig()
                        .setClusterConnectTimeoutMillis(BUDGET.toMillis());
                clientConfig.setProperty("hazelcast.client.invocation.timeout.seconds", "10");

                var client = HazelcastClient.newHazelcastClient(clientConfig);
                try {
                    IMap<String, String> map = client.getMap(mapName);
                    var reads = new AtomicInteger();
                    var lookup = new BookLookup(f.worker, id -> {
                        reads.incrementAndGet();
                        return map.getAsync(id);
                    }).traced(f.tracer);
                    var request = f.tracer.spanBuilder("request").startSpan();
                    try (var parent = request.makeCurrent(); var baggage = input.context()) {
                        assertTrue(Optional.of(input.title()).equals(lookup.find(input.id(), BUDGET)));
                        var hit = assertDiagnosticSpan(f, 1, "found");
                        assertEquals(Optional.empty(), lookup.find(input.id() + "-missing", BUDGET));
                        var miss = assertDiagnosticSpan(f, 2, "missing");
                        for (var span : List.of(hit, miss)) {
                            assertEquals(request.getSpanContext(), span.getParentSpanContext());
                            assertEquals(request.getSpanContext().getTraceId(), span.getTraceId());
                        }
                        assertEquals(2, reads.get());
                    } finally {
                        request.end();
                    }
                    assertTrue(input.title().equals(map.getAsync(input.id()).toCompletableFuture()
                            .get(BUDGET.toMillis(), MILLISECONDS)));
                } finally {
                    client.shutdown();
                }
            } finally {
                member.shutdown();
            }
        });
    }

    private static SpanData assertDiagnosticSpan(TraceFixture f, int count, String outcome) {
        assertEquals(count, f.exporter.getFinishedSpanItems().size(), "Unexpected exported span count");
        var spans = f.spans();
        assertEquals(count, spans.size(), "Unexpected book.lookup span count");
        var span = spans.get(count - 1);
        var scope = span.getInstrumentationScopeInfo();
        var resource = span.getResource();
        var context = span.getSpanContext();
        var parent = span.getParentSpanContext();
        String exported = Arrays.deepToString(new Object[]{span.getName(), span.getKind(), span.getAttributes().asMap(),
                span.getStatus().getStatusCode(), span.getStatus().getDescription(),
                context.getTraceId(), context.getSpanId(), context.getTraceState().asMap(),
                parent.getTraceId(), parent.getSpanId(), parent.getTraceState().asMap(),
                scope.getName(), scope.getVersion(), scope.getSchemaUrl(), scope.getAttributes().asMap(),
                resource.getSchemaUrl(), resource.getAttributes().asMap()});
        assertFalse(exported.contains(MARKER_PREFIX), "Synthetic input leaked into span data");
        assertTrue(span.getEvents().isEmpty(), "Unexpected span events");
        assertTrue(span.getLinks().isEmpty(), "Unexpected span links");
        assertEquals(0, span.getTotalRecordedEvents());
        assertEquals(0, span.getTotalRecordedLinks());
        assertTrue(span.hasEnded());
        assertEquals(SpanKind.INTERNAL, span.getKind());
        assertEquals("sample.tracing", scope.getName());
        assertEquals(1, span.getTotalAttributeCount());
        assertTrue(Attributes.of(stringKey("book.lookup.outcome"), outcome).asMap().equals(span.getAttributes().asMap()),
                "Unexpected lookup attribute schema or outcome: " + outcome);
        assertEquals(outcome.equals("found") || outcome.equals("missing") ? StatusCode.UNSET : StatusCode.ERROR,
                span.getStatus().getStatusCode());
        assertTrue(span.getStatus().getDescription().isEmpty(), "Unexpected status description");
        return span;
    }

    private record Markers(String variant) {
        String prefix() {
            return MARKER_PREFIX + variant + "-";
        }

        String id() {
            return prefix() + "id";
        }

        String title() {
            return prefix() + "title";
        }

        IllegalStateException failure() {
            return new IllegalStateException(prefix() + "error", new IllegalArgumentException(prefix() + "cause"));
        }

        Scope context() {
            return Baggage.builder().put("tenant", prefix() + "tenant").put("request", prefix() + "baggage")
                    .build().makeCurrent();
        }
    }
}
