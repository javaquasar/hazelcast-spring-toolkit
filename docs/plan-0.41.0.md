# 0.41.0 plan: optional OpenTelemetry tracing for a map lookup

**Status: [implemented as a test-only sample](upgrade-guide.md#optional-lookup-tracing-in-0410), not released.** Base:
[PR #45](upgrade-guide.md#ci-confirmation-for-0400), main
`8ba34068471956155c4265de19a9cc3f97b9c626`.
[Roadmap](roadmap-to-1.0.md#0410--optional-opentelemetry-tracing)
| [Observability](observability.md)
| [Caller budgets](plan-0.39.0.md)

## Consumer decision

A request handler submits a book lookup to a worker. A missing title,
an unavailable client and an expired wait require different responses.
A dashboard can show aggregate cache activity, but it does not explain
which outcome belonged to this request. A trace should answer that
question even if the worker has handled other requests and Hazelcast
completes the read on a different thread.

**Deliver an opt-in Java 17 application example, not a tracing starter.**
Trace one logical read of a plain `IMap<String, String>` on Boot 3. Show
how to pass a caller's context explicitly and interpret the outcome.
Use an application-supplied OpenTelemetry tracer. Do not instrument
every map, install a Java agent, configure an exporter in the starter,
register a global SDK or add properties, annotations or public APIs.

## Evidence and alternatives

- The [Boot 3 example](../example-spring-boot3/build.gradle) runtime
  resolved Boot 3.5.7, Hazelcast 5.7.0 and Micrometer Core and Observation
  1.15.5. The Gradle runtime report contained neither OpenTelemetry nor
  Micrometer Tracing. Existing meters, health and diagnostic responses
  must work without either. Observation on the classpath does not prove
  that an application exports spans.
- A temporary Java 17 project resolved the Boot 3.5.7 platform with
  `opentelemetry-api`, `opentelemetry-context`, `opentelemetry-sdk-trace`
  and `opentelemetry-sdk-testing` at 1.49.0. In two consecutive calls
  on a prestarted single worker, plain executor submission lost the
  current span ID. Wrapping the task with the captured context restored
  it. Explicitly opening and closing a scope in a `CompletableFuture`
  callback left the caller and worker clean. The in-memory exporter
  saw two ended spans. This was a local mechanism check, **not** a
  Hazelcast, Boot auto-configuration or performance result.
- The [bounded read](../example-spring-boot3/samples/bounded-reads/java/sample/books/BoundedBookRead.java)
  dispatches on a pool, uses `getAsync` and can stop waiting before
  completion. Its admission, interruption and retry behavior already
  has [staged coverage](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/OperationBudgetCompatibilityTest.java).
  Leave those sources independent of tracing. Use a smaller single-
  attempt lookup with the same distinction between waiting and completion.
- A second consumer need is distinguishing the phases of
  [NearCacheProbe](../toolkit-spring-common/src/main/java/io/github/javaquasar/hazelcast/toolkit/spring/actuator/NearCacheProbe.java).
  It can return an error map rather than throw, and uses a 5 ms heuristic
  when statistics are off. Instrumenting its shared code would affect
  three adapters and could perturb the measurement. Defer that work
  until a separate reproducer justifies it. Never copy a probe response
  into telemetry or infer individual hits from global counters.

Prefer direct API calls for this small example over a second observation
bridge or automatic interception. Users who already trace this logical
operation should keep one owner. Do not promise deduplication with an
agent, propagation to cluster members, W3C header handling, listener
tracing, JCache coverage or native image support. Reconsider a shared
integration only after a second concrete use case exposes a gap.

## Implementation sequence

### 1. Reproduce context loss and isolate dependencies

At implementation time check the base, set `0.41.0-SNAPSHOT` and update
[unreleased notes](unreleased.md). Start with a failing assertion: a
worker started before parent A must see the lookup span, but plain
submission sees no such span. Keep that plain submission as a negative
control after the fix. Never depend on thread creation inheriting state.

Add `example-spring-boot3/samples/traced-reads/{java,test,README.md}`
with package `sample.tracing`. In the [Boot 3 build](../toolkit-spring-boot3/build.gradle)
create a separate `tracingTest` source set and JUnit Platform task.
Run it as a dependency of the module's `test` task so both existing CI
suites execute it. Use its own XML directory, fail on missing or skipped
cases and avoid including its outputs in the ordinary test classpath.
Do not depend on running the ordinary test task to compile this suite.

Use the Boot 3 platform, the application-facing API and a test-only SDK
with an in-memory exporter. Verify actual resolved versions on the new
classpath. No collector, outbound transport, service discovery or global
state. Use fresh providers per test; close only resources the fixture owns.
Keep the sample out of production, ordinary tests, staged consumers,
POMs, module metadata and JARs. Do not edit frozen example inputs.

### 2. Define what the span measures

Expose a synchronous application lookup returning an optional title over
one asynchronous read. Use a bounded executor, a finite caller wait
including queue time and no retry. Share the plain read path between
the untraced control and the traced example. Select the plain path at
wiring time when tracing is off. No context capture, callback wrapping
for tracing, tracer access or span creation on that path.

1. Capture the caller context at entry. Start one `INTERNAL` span named
   `book.lookup` under that parent, or a root when none exists. Use a
   fixed instrumentation scope. Do not record child attempt spans.
2. Pass the derived context to the worker and completion handler. Open
   a separate scope on each executing thread and restore the prior
   context in `finally` or try-with-resources, including inline completion.
   Never hand a live scope to another thread. Never block a Hazelcast
   callback on export or on another Hazelcast operation.
3. The caller alone classifies and ends the span in a terminal path.
   Keep the original duration budget, interruption flag and exception
   semantics. The callback completes a result, not a second span. Late
   completion must not rewrite a timeout, resume a finished request on
   the worker or trigger another call. Detach request context on timeout
   rather than retaining it indefinitely in an outstanding callback.
   Caller timeout says nothing about remote cancellation.

| Caller sees | Only custom attribute: `book.lookup.outcome` | Status |
|---|---|---|
| Present title / absent title | `found` / `missing` | UNSET |
| Expired wait / interrupted wait | `timeout` / `interrupted` | ERROR |
| Admission refused / read failed | `rejected` / `failed` | ERROR |

Use an empty status description and no exception events, links, span
name suffixes or additional labels. Never call `recordException` with
application data. Assert the exact attribute set, not just absence of one
secret. Inject distinct synthetic markers for book ID, title, dynamic
map name, tenant, baggage and nested exception text. Inspect all exported
span fields, including events, links and resource values under the test
provider. Do not log markers or use trace IDs as meter tags. Document
that application-configured resource attributes, processors and external
instrumentation are outside this example's control.

### 3. Prove behavior

Use barriers, bounded waits and a controlled clock or wait strategy for
race tests. No sleep-based ordering. Inspect ended span data as well as
parent IDs and current contexts inside the worker and callback. Compare
business results, original causes and operation counts against the plain
path. Use these ten named cases in `BookLookupTracingTest`:

| Case | Required evidence |
|---|---|
| `parentedHit` | Plain submission loses context; traced submission inherits the correct trace and immediate parent. One title, one read and one ended lookup span. |
| `rootMiss` | No parent, absent title, no error. Include completion before callback registration. |
| `reusedThreads` | Distinct parents A and B, then no parent. Hold a pending read, complete on another thread, check previous contexts on all threads and no premature export. |
| `readFailures` | Cover a synchronous throw and exceptional completion, including nested messages. Preserve causes without recording them. |
| `lateCompletion` | Force caller timeout before completion; release the result afterward. One timeout span, no second end, callback context restored. |
| `interruptedWait` | Preserve interruption and do not close a borrowed client. |
| `rejectedSubmission` | Saturate the executor deterministically. Zero map calls, one rejection, no retry. |
| `telemetryIsolation` | Disabled, non-recording and failing-exporter controls. No extra reads, result changes or exception masking. Disabled uses no tracing collaborators. |
| `boundedDiagnostics` | Vary synthetic inputs across all six outcomes. Assert the fixed schema and absence of marker values, including failure paths. |
| `liveBookLookup` | Real separate loopback member and client, a member-seeded hit and a miss through the client. Correlate both spans with the request and verify continued usability of the borrowed client. |

For the live test use Hazelcast 5.7.0, an isolated cluster name, OS-assigned
ports, explicit time bounds, no Near Cache, loader or TTL, and deterministic
cleanup of owned threads, provider, client and member. Do not infer the
callback thread identity from a live run. Keep the controlled thread test.
Count each named case exactly once in fresh XML; iterate variants inside
the case. Reject missing, duplicate, skipped, errored or failed reports.
Test that rejection with a copied report outside the real result directory.

### 4. Check optionality and cost

Extend [verifyConsumerClasspath](../gradle/consumer-compatibility.gradle)
to reject unexpected OpenTelemetry API, context, SDK or exporter artifacts
on ordinary staged classpaths. Inspect resolved artifacts, not BOM constraints.
Exercise rejection with an isolated contaminated fixture. Do not impose
a ban on applications choosing their own telemetry dependencies. Keep
the existing real map reads as the absence control: **264** tests over
Boot 2/3/4 and Hazelcast 5.5.0/5.6.0/5.7.0, **27/35/26** per Hazelcast
version, plus existing origin and logging checks. The ten new Boot 3
cases are separate; do not claim enabled tracing on all nine cells.

Compare unwrapped, disabled, enabled but not sampled, and recording
paths with the same completed fake read, executor and inputs. Count map
calls, spans started/ended, exports and residual work. Use a counting
exporter that does not retain spans for the measurement. Run at least
three fresh Java 17 processes per mode, warm up first, rotate order,
and report iterations, JVM flags, machine, medians and ranges for elapsed
time per lookup. Report allocations only if measured. Keep live cluster
timing separate. No wall-clock threshold in JUnit, zero-overhead claim
or benchmark claim. Investigate extra disabled work or repeatable
regressions before acceptance. Leave JMH baselines to 0.42.0.

## Verification and delivery

Proposed commands after implementation, from a clean checkout with
Java 17, Docker and Bash:

```bash
set -euo pipefail
./gradlew :toolkit-spring-boot3:tracingTest --tests 'sample.tracing.BookLookupTracingTest' --rerun
./gradlew :toolkit-spring-boot3:dependencies --configuration tracingTestRuntimeClasspath
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
python3 -B scripts/check_meter_tests.py
./gradlew clean stageCompatibility -PreleaseVersion=0.41.0-SNAPSHOT --no-build-cache
```

Preserve XML and timing results before cleaning. Run the [staged matrix
procedure](plan-0.40.0.md#4-verification-and-stop-conditions) with
`0.41.0-SNAPSHOT`, separate report directories and one new verified
manifest. Compare all ten main JARs, Java API and Spring metadata findings
against [0.40 CI](upgrade-guide.md#ci-confirmation-for-0400). Preserve
all 28 frozen inputs. Require unchanged meter names, tags and lifecycle,
78 passive HTTP cases and no new endpoint fields, logging providers or
starter defaults. Retain the Maven, upgrade, Docker, lock and AOT checks.

Document the opt-in recipe, safe fields, sample trace interpretation,
limitations and observed cost in the sample README, [observability
guide](observability.md) and [upgrade guide](upgrade-guide.md). Update
the root README, compatibility matrix and roadmap with verified scope.
An uninstrumented application should need no migration.

Stop on context leakage, sensitive data, a duplicate span, changed read
semantics, a dependency leak, missing evidence or a changed HTTP or
meter contract. Require Compatibility and separate Integration Tests
`all-tests` on the same reviewed head before merge. No tag or publication.

## Delegation

Planning used two read-only agents: `gpt-6.3-astra` high reviewed API and
diagnostic boundaries; `gpt-6.2-sol` medium designed the test matrix.
The coordinator selected the lookup, resolved dependencies and ran the
context probe. Token usage is unknown.

Implementation followed the [multi-agent plan](multi-agent-plan.md).
Two `gpt-6.2-sol` high developers owned the
[thread controls](../example-spring-boot3/samples/traced-reads/test/sample/tracing/ThreadCases.java)
and [diagnostic and client checks](../example-spring-boot3/samples/traced-reads/test/sample/tracing/DiagnosticCases.java).
The coordinator owned the lookup, fixture, Gradle, cost probe,
documentation and test runs. A `gpt-6.3-astra` high reviewer identified
a race between scope activation and withdrawal, a missing-source
verification gap, Hazelcast phone-home and incomplete cost counters.
Scope admission now shares the withdrawal monitor. Previously admitted
work may finish after timeout; a dequeued task first run after timeout
does not start a read. The live test explicitly disables phone-home.
At PR time use one read-only monitor pinned to the head.
