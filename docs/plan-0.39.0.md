# 0.39.0 plan: bounded reads and safe retries

**Status: [implemented as a test-only sample](upgrade-guide.md#bounded-book-reads-in-0390), not released.** Base:
[PR #43](upgrade-guide.md#ci-confirmation-for-0380), main
`b5cd032774512b1650a1fb774fcf5774b33df7c7`.
[Roadmap](roadmap-to-1.0.md#0390--bounded-reads-and-safe-retries)
| [Connection settings](../README.md#client-connection-resilience)

## Consumer decision

A request handler needs a book title. When the only member disappears,
the application wants to return an unavailable response within its own
budget, without reconfiguring or shutting down a client shared with
other handlers. A missing book is a normal result. An unavailable
cluster is not a missing book.

The existing [book projection service](../example-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/example/boot3/service/ExampleBookProjectionService.java)
reads synchronously and updates two maps in separate calls. Restarting
the whole service method after a timeout could repeat a completed step.
Do not wrap that service. Demonstrate a separate, application-owned
lookup over a plain map of book IDs to titles. Use an opt-in sample,
not a new toolkit retry API. The tests must show **why waiting less is
different from making an operation stop**.

The deliverable is a runnable Java 17 recipe, regression tests and an
upgrade note. No new starter bean, annotation, property, aspect, published
module or dependency. Do not change cache defaults, invocation settings,
routing, listener recovery, paired-client lifecycle or frozen examples.
Reconsider a shared API only if a second concrete application needs the
same semantics and the sample cannot meet that need.

## Evidence at the base

- [ClientRetryConfigurer](../toolkit-runtime/src/main/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/internal/ClientRetryConfigurer.java)
  configures the connection strategy. [HazelcastClientFactory](../toolkit-runtime/src/main/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/HazelcastClientFactory.java)
  applies it before user customizers. A fresh connection budget per cycle
  cannot enforce one deadline for a request spanning multiple attempts.
- [Boot 3 resilience tests](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/Boot3ClientResilienceIntegrationTest.java)
  already exercise reconnect, exhaustion and shutdown. Their five-second
  invocation setting is a test control, not a toolkit default. Keep
  Hazelcast in charge of connection recovery and internal invocation
  retries. Count application calls, not packets or server executions.
- Gradle resolved `hazelcast` and `hazelcast-spring` 5.7.0 in Boot 3
  `testRuntimeClasspath`, with no `spring-retry` dependency. An application
  can already supply a Spring-managed executor and a qualified client.
  A timeout on a returned stage alone misses time spent acquiring the
  proxy or submitting work. A generic retry interceptor would also need
  to distinguish operations and preserve a budget across invocations.
  Compare against the plain JDK timed-wait control before adding machinery.

### Planning experiments

Temporary probes compiled once against 5.7.0 and ran separately with
each listed JAR on Java 17. Each used a fresh cluster name, one loopback
member on an ephemeral port and a client in the same JVM. These are
observations, not CI results or a timing guarantee.

| Hazelcast | ON at the 250 ms observation | ASYNC after disconnect | Counter after timeout / cancelled view / deliberate replay |
|---|---|---|---|
| 5.5.0 | Both reads pending | Both reads failed offline | 1 / 1 / 2 |
| 5.6.0 | Both reads pending | Both reads failed offline | 1 / 1 / 2 |
| 5.7.0 | Both reads pending | Both reads failed offline | 1 / 1 / 2 |

1. Warm a map proxy, stop the sole member and wait for
   `CLIENT_DISCONNECTED`. With a 45 s connect budget and a 5 s invocation
   setting, start `get` and `getAsync` on different uncached keys. Under
   `ON`, the synchronous call and the returned stage were still pending
   at observation; the client was running. Under `ASYNC`, the synchronous
   call threw and the returned stage failed with
   `com.hazelcast.client.HazelcastClientOfflineException`. No near cache
   or loader was installed. Do not infer a maximum submission latency.
2. On separate keys initially zero, hold a finite member-side key lock
   and submit a client `IMap.submitToKey` increment. A 100 ms timed wait
   on a dependent future expired with the original pending and the value
   still zero. Release the lock in `finally`. The original returned one
   even when the dependent view had been cancelled. Only a deliberately
   separate second submission after observing the first produced two.
   This proves neither provider cancellation behavior nor exactly-once
   delivery under failure. It is not a recipe for retrying writes.

Recreate both controls in tracked tests. Do not depend on temporary
files, fixed ports, cached reports or exact wall-clock timings.

## Proposed lookup contract

Expose just a sample-local lookup by nonblank book ID with a positive
`Duration` and a named choice of **once** (default) or **retry offline
once**. Use a preselected client and a fixed, plain map. Do not accept
an arbitrary operation, a write callback or a caller-supplied exception
predicate. Keep the synchronous facade on an application request thread,
never a Hazelcast event thread or the submission pool itself.

| Event | Observable outcome and next step |
|---|---|
| Invalid key, null policy, nonpositive or unrepresentable budget | Reject before dispatch. No implicit unlimited or zero-delay mode. |
| Value or null before expiry | Return the value or documented absence. Neither triggers another lookup. |
| Completed offline failure | Default: propagate. Opt-in: one delayed second attempt if time remains. Propagate a second failure without another delay. |
| Other failure or saturated executor | Preserve the cause. No fallback client, resubmission or caller-runs execution. |
| Budget exhausted | A distinct timeout, not absence. No new dispatch or acceptance of a late result. |
| Caller cancellation by interruption | Stop waiting or backing off, restore the interrupt flag and surface interruption. Never initiate another attempt. |
| Write with unknown outcome | Outside the lookup. Reconcile against application state or a durable operation ID; never infer rejection or replay automatically. |

### One budget and a bounded amount of work

- Start the monotonic clock once on entry. Measure elapsed time by
  subtraction, not wall time or unchecked deadline addition. Validate
  conversion to nanoseconds. Charge queueing, proxy acquisition, submission,
  waiting and backoff to that original budget. At elapsed time equal to
  the budget, timeout wins. Never truncate a positive remainder to an
  unlimited wait. The sample bounds how long the caller chooses to wait;
  scheduling pauses can still delay return.
- Use an application-owned bounded executor for the potentially blocking
  lookup and submission. A test seam may supply a clock, wait strategy
  and controlled stages. Do not start a timer thread per request, block
  the common pool or use an unbounded queue. Isolate caller completion
  from provider completion. Account for outstanding stages until they
  finish, including after a caller leaves; use a fixed in-flight limit
  and fail fast at saturation. Release capacity exactly once on completion,
  synchronous failure, rejection or withdrawal before submission.
- Check time and cancellation before admission, again on the worker
  before dispatch and after waiting. Define the race explicitly: once
  the worker claims dispatch, treat the operation as in flight. If
  cancellation or expiry wins first, queued work must not touch the map.
  If dispatch wins, abandon the caller's wait, not the underlying
  client. Drain late callbacks without modifying an already returned
  result. Test interruption before entry, while queued, during submission,
  during a pending read and in backoff. Do not promise remote cancellation.
- Only a *completed* offline failure, synchronous or delivered through
  the stage, qualifies. Unwrap only known completion/execution wrappers.
  Never retry timeouts, still-pending or cancelled attempts, shutdown,
  serialization or permission errors, or arbitrary runtime failures.
  Permit one positive, fixed sample backoff; if it would consume the
  remainder, skip the retry and return the original offline failure.
  Recheck on wake-up. Never race overlapping requests. The second read
  may see a newer value. Do not generalize to loaders with side effects,
  access-sensitive expiration, multi-step projections, topics, locks,
  entry processors, transactions or cache mutations.
- No second reconnect loop. Keep the same supplied instance and route.
  Do not close a borrowed client, destroy shared objects, alter interceptors
  or change the client's async-start setting. Close only owned executors
  and fixtures. Retain the [topic no-replay rule](plan-0.38.0.md#application-contract).

## Implementation sequence

### 1. Capture the regression first

At implementation time, verify the base, set `0.39.0-SNAPSHOT` and update
[unreleased notes](unreleased.md). First use a scripted increment that
commits once but withholds the reply. Show that a naive retry on timeout
commits twice. Keep that deliberate failure mode in an isolated control,
not a retry option. Require a single submission, an unknown result at
timeout and no second mutation when the reply arrives. Separately show
that a synchronous uncached read can outlive the caller's budget during
the confirmed `ON` outage. Record the observed failure before the fix.

### 2. Build the sample and deterministic tests

Place Java sources and a launcher test under
`example-spring-boot3/samples/bounded-reads/{java,test}`, outside application
scanning and frozen inputs. Follow the [topic example](../example-spring-boot3/samples/topic-events/README.md)
test-source pattern in [Boot 3](../toolkit-spring-boot3/build.gradle).
Include a runnable Spring wiring example with qualified dependencies,
executor shutdown and example outcomes. Compile the same Java sources
in staged consumers, never a copy or a published JAR.

Use a fake monotonic clock, manually released workers and stages,
and separate admission, dispatch and completion counters. No sleeps
or assertions about millisecond precision. Cover every row of the contract,
including these controls:

| Script | Required evidence |
|---|---|
| 100 units total, first offline at 30, backoff 20 | Second attempt receives at most 50, never 100. A result at 99 succeeds, at 100 times out. |
| First failure at 80, delay 20; separate oversleep past 100 | No second dispatch. Insufficient time preserves offline failure; actual expiry signals timeout. |
| Saturate admission with late operations | Next request fails fast. Late success and late failure each release one slot; a subsequent request succeeds. |
| Cancel before and after the dispatch claim | Zero or one call respectively. Drain pending work; no replay, lost interrupt or double release. |
| First call throws offline vs a failed stage | Same classification. One call by default, two at most with opt-in. Non-offline causes retain identity. |
| Real fixture closed during reconnect | No new client, cluster switch or leaked executor. Closing the sample alone leaves a borrowed client usable. |

### 3. Prove the boundary with real clients

Add a Boot 3 outage test alongside the existing resilience suite.
Reuse the lifecycle barrier, finite retry settings and isolated loopback
fixture. Test both reconnect modes. Keep the member unavailable until
the bounded caller returns, then restore it. Assert recovery with a
fresh sentinel on the same client. Do not require a retry to coincide
with a real reconnect. Prove the successful retry with deterministic
stages. Repeat the outage and cleanup cases three times on fresh fixtures.

Add `OperationBudgetCompatibilityTest` under the existing
[consumer suite](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/HazelcastCompatibilityTest.java).
Use real client/member pairs and the same compiled sample. Require
each case exactly once per cell in [qualifyConsumer](../gradle/consumer-compatibility.gradle):

| Proposed XML case | Pass condition |
|---|---|
| `boundedBookLookup()` | A real title and an absent key are distinguishable. Use a controlled admission barrier to expire a queued call; releasing it causes no late dispatch. A fresh lookup still works. |
| `lateIncrementIsNotReplayed()` | Hold the key as in the planning probe. Confirm pending state before unlock, abandon the dependent view and observe precisely one increment after unlock. Use a separate key for the explicit two-call control. |

Use unique cluster names, dynamic ports, finite leases, cleanup in
`finally` and an independent suite watchdog. Check fixture readiness
and counters, not a lucky race. A missing, duplicate or skipped XML
case must fail qualification; demonstrate this on copied reports.
Retain existing map, topic, origin and logging gates. Two new cases
in each of nine cells yield **228** mandatory results, **23 / 31 / 22**
per Hazelcast line on Boot 2 / 3 / 4. Do not count local sample tests
toward that total.

### 4. Verify and document

Proposed focused commands after implementation, with Java 17:

```bash
./gradlew :toolkit-spring-boot3:test --tests '*BoundedBookReadTest' --tests '*OperationBudgetIntegrationTest' --tests '*Boot3ClientResilienceIntegrationTest' --rerun-tasks --no-build-cache
./gradlew :toolkit-runtime:test --tests '*ClientRetryConfigurationTest' --rerun-tasks
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
./gradlew clean stageCompatibility -PreleaseVersion=0.39.0-SNAPSHOT --no-build-cache
```

Use the [staging and matrix procedure](plan-0.38.0.md#verification-and-stop-conditions)
with **0.39.0-SNAPSHOT**, a new empty stage and separate report paths
per cell. Check the manifest before each consumer, matching candidate
SHA, resolved versions and absence of sample classes in the ten main
JARs. Preserve reports before cleaning. Compare API and metadata findings
to the reviewed base, not just the number of findings. Check unchanged
frozen inputs, [PR #43 controls](upgrade-guide.md#ci-confirmation-for-0380)
and all existing 210 staged cases. No timing threshold from the probes
becomes a support guarantee.

Document configuration vs caller deadlines beside the README connection
settings. Explain cancellation, limited concurrency, late outcomes and
why an optional second read may be stale or newer. Include a decision
table for a normal miss, offline read, timeout and unknown write outcome.
Add an upgrade note: no migration required, no automatic retry layer.
Review the combined diff and run `git diff --check`.

Stop on replay, wrong route, false absence, leaked capacity, changed
defaults, skipped mandatory cases, stale reports or a changed frozen
inventory. If the bounded-executor example cannot enforce its limits,
publish only verified observations in the development notes and reopen
the decision; do not silently weaken the contract. Before any merge
require [Compatibility](../.github/workflows/hazelcast-compatibility.yml)
and [Integration Tests / all-tests](../.github/workflows/integration-tests.yml)
on the same reviewed revision. No release, tag or Central upload.

## Delegation

Planning used two read-only reviews of the same base: `gpt-6.3-astra`
high for the application boundary and `gpt-6.2-sol` medium for regression
design. The coordinator checked resolved dependencies and ran the two
loopback experiments. Token usage is unknown. The scripted commit before
timeout and the real change after timeout cover different failure orders;
retain both. Keep scripted tests beside the sample rather than introducing
a runtime test dependency on example code.

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator owns
the sample, time and cancellation contract, shared Gradle files, docs,
all Gradle runs and final verification. Once the contract is fixed, use
up to two `gpt-6.2-sol` medium workers where available: one for Boot 3
outage and lifecycle test sources, the other for staged consumer tests.
No overlapping writers. Request an independent `gpt-6.3-astra` high review
of dispatch races, exception classification, capacity accounting and
ownership. Record actual assignments. On a later PR use a single
read-only `gpt-6.2-sol` low monitor pinned to the head SHA.

Implementation used two `gpt-6.2-sol` high developers for the outage
and staged tests. The coordinator owned the sample and verification.
Independent `gpt-6.3-astra` high review identified an interrupt race,
an unexpected payload leaking capacity, cancellation at the deadline
and missing exact-capacity checks. The final review accepted the
interrupt fix after a barrier test exercised the real waiting loop.
