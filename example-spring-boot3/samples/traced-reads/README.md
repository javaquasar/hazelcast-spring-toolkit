# Trace one asynchronous book lookup

A request calls [BookLookup](java/sample/tracing/BookLookup.java) and
waits for one title. The read runs through a bounded executor. A single
`book.lookup` span measures the caller's wait, including queueing, even
when a different thread delivers the result. The application owns the
map, executor and tracer. There is no starter flag to enable.

## Run the example

From the repository root with Java 17:

```bash
./gradlew :toolkit-spring-boot3:tracingTest
```

This runs [ten cases](test/sample/tracing/BookLookupTracingTest.java)
with the Boot 3.5.7 platform, Hazelcast 5.7.0 and OpenTelemetry 1.49.0.
Append `-PhazelcastVersion=5.5.0` or `-PhazelcastVersion=5.6.0` to
exercise the other two lines. Gradle checks the resolved JAR and
the live test verifies its origin. Preserve each version's reports
before the next run; see the [matrix commands](../../../docs/plan-0.42.0.md#1-extend-the-tracing-matrix).
The [live case](test/sample/tracing/DiagnosticCases.java) starts one
loopback member and a separate client. Span export stays in memory.
No collector, agent, Spring server, external cluster or Docker is needed.
The independent Gradle source set includes the example and its tests,
not the starter's production or ordinary test classpath.

## Application wiring

Use the OpenTelemetry API on the application's compile classpath,
aligned with its existing platform. Supply the application's own tracer
provider. The SDK testing artifact and in-memory exporter are test
fixtures only. The sample class references the API even when using the
plain path; applications that need no tracing dependencies should keep
their existing code and omit this entire example.

```java
// client, openTelemetry and the feature choice belong to the application.
IMap<String, String> titles = client.getMap("book-titles");
var pool = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.AbortPolicy());
var plain = new BookLookup(pool, titles::getAsync);
var lookup = tracingEnabled
        ? plain.traced(openTelemetry.getTracer("sample.tracing"))
        : plain;

// Invoke on the request thread under its existing context.
Optional<String> title = lookup.find(bookId, Duration.ofMillis(250));
```

Create the pool once. Shut it down on application stop, after callers
have finished. Do not call `find` from its own bounded pool or block a
Hazelcast callback. Keep the read a plain lookup without a loader or
side effects. Handle interruption and timeout separately from absence.
Do not retry implicitly or close the client to stop a single wait.

## Read the trace

The caller creates one internal span under its current parent or as a
root. Plain submission to a reused thread does not transfer context.
The [thread controls](test/sample/tracing/ThreadCases.java) demonstrate
that failure and exercise scope restoration on reused workers and
completion threads. Each scope opens and closes on the same thread.
No context is sent to the member by this example.

| `book.lookup.outcome` | Status | Meaning |
|---|---|---|
| `found`, `missing` | UNSET | The caller received a title or a normal empty result. |
| `rejected` | ERROR | The executor refused admission. No read was submitted to Hazelcast. |
| `timeout`, `interrupted` | ERROR | The caller stopped waiting. Already admitted work may still run. |
| `failed` | ERROR | The read failed. Inspect the application error through its normal channel. |

Only the caller ends the span. Withdrawal prevents new scope admission
and drops the pending callback's references to the request context and
decoder. It does not interrupt an already admitted worker or callback.
The budget is a caller wait limit, not a hard bound on thread scheduling,
SDK processing or remote work. Use a nonblocking production processor;
a synchronous exporter can delay the caller after the wait.

The sample adds no exception events, descriptions or variable labels.
Do not append map names, book IDs, values, tenant data or baggage.
Application resources, other instrumentation and exporters need their
own review. This example does not deduplicate automatically created
spans. See the [observability guide](../../../docs/observability.md#optional-application-tracing)
for the difference between spans, meters and HTTP diagnostics.

## Local cost check

For forked timing, normalized allocation and an independent loopback
comparison, use the [JMH project](../../../experiments/lookup-jmh/README.md).
The following counter is only a sanity check.

Use the [standalone counter](test/sample/tracing/LookupCost.java) with
a completed future and one worker. Run from the repository root in Bash:

```bash
set -euo pipefail
modes=(plain disabled unsampled recording)
for round in 1 2 3; do
  for mode in "${modes[@]}"; do
    ./gradlew :toolkit-spring-boot3:tracingCost "-PtracingMode=$mode"
  done
  modes=("${modes[@]:1}" "${modes[0]}")
done
```

Each invocation starts a new Java 17 process with a 128 MiB heap,
5,000 warmup reads and 20,000 timed reads. Counters include warmup.
Plain and disabled intentionally use identical wiring. Unsampled uses
a tracer but records no spans. Recording counts SDK starts and ends
and uses a synchronous counting exporter without storing spans. Check
the range across processes, not the fastest run. This measures a local
handoff and a fake result, not a Hazelcast round trip or exporter I/O.

Local 0.41.0 diagnostic on Windows, Intel family 6 model 189, JDK
17.0.12, `-Xms128m -Xmx128m`. Three fresh JVMs per mode, rotating
the first mode. Values are the median and range of the three per-run
means, in nanoseconds per lookup:

| Mode | Median | Range | Builders | Recording starts / ends / exports |
|---|---:|---:|---:|---:|
| Plain | 24,688 | 24,048 to 27,351 | 0 | 0 / 0 / 0 |
| Disabled | 24,337 | 22,032 to 24,816 | 0 | 0 / 0 / 0 |
| Unsampled | 25,956 | 23,313 to 26,046 | 25,000 | 0 / 0 / 0 |
| Recording | 32,107 | 28,125 to 32,285 | 25,000 | 25,000 / 25,000 / 25,000 |

Each process made 25,000 reads and drained its worker before checking
the queue. The two identical controls illustrate run-to-run variation.
These numbers are not a latency guarantee or an allocation measurement.
Repeat with the application's executor, sampling policy and exporter
before drawing production conclusions.
