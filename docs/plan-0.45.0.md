# 0.45.0 plan: listener cleanup on borrowed clients

**Status: implemented locally; PR review and CI pending, not released.** Base:
[PR #49](upgrade-guide.md#ci-confirmation-for-0440), main
`dec75b6284ee40478d57f039b2762e92f786714a`.
[Roadmap](roadmap-to-1.0.md#0450--listener-cleanup-on-borrowed-clients)
| [Listener usage](../README.md#topic-listeners)
| [Compatibility matrix](compatibility-matrix.md)

## Consumer outcome

An application keeps its Hazelcast client alive while it replaces a
Spring context. A listener from the old context must not process a new
order alongside its replacement just because the first removal threw
once. The same risk exists when another bean fails late in refresh.
Closing the client or destroying its map or topic would also disconnect
healthy consumers. Repair the toolkit's own registrations instead.

Prioritize this reproducible risk of duplicate work over new annotations,
a general retry facility or wider multi-client and native support. The
existing Hazelcast remove-by-UUID operations and Spring destruction hook
are sufficient. Do not retry listener addition, publication or application
callbacks. No new public Java API, configuration keys, dependencies,
threads, metrics, endpoint fields or changes to delivery policies.

## Baseline experiment

The coordinator checked the nine local consumer runtime inventories
against their resolved JAR hashes and verified the 0.44 stage manifest
SHA-256 `255798018d8ed265c9172c15d1bab807e65f20f748d0fa59e8d21655c7b5c934`.
Java 17 JShell used those JARs, a real member and a borrowed client.
The failure was injected at the remove boundary; this was not a network
outage or evidence of its frequency. No production files were modified.

| Selected runtime classpath | Transport | Trigger |
|---|---|---|
| Boot 2.7.18 / Hazelcast 5.5.0 | IMap | Context close |
| Boot 3.5.7 / Hazelcast 5.7.0 | IMap, ordinary topic, reliable topic | Context close, separately for each transport |
| Boot 4.0.0 / Hazelcast 5.6.0 | IMap | Context close |
| Boot 3.5.7 / Hazelcast 5.7.0 | IMap | Later singleton callback throws during refresh |

These are six targeted probes, not the full matrix. They exercise the
shared registrar in a real Spring context, not starter discovery or
generated code. Reproduce in a regression test before changing production:

1. Create a unique loopback cluster, port zero, discovery off and a
   bounded client connection to its actual address. Register an independent
   control listener directly on the client. Keep client ownership in the
   fixture. Use a fresh key or message for each operation.
2. In a `GenericApplicationContext`, register an annotated listener and
   the actual [registrar](../toolkit-spring-common/src/main/java/io/github/javaquasar/hazelcast/toolkit/spring/listener/HzListenersAutoRegistrar.java).
   Delegate client and map/topic operations through test proxies. Record
   the owned UUID. Throw one `IllegalStateException` immediately before
   or after delegating its first removal. Include a no-fault control.
3. For normal close, confirm delivery to both listeners, then close once.
   For late failure, register a later `SmartInitializingSingleton` that
   observes one owned ID and throws a sentinel; verify the original
   failure and let Spring perform destruction. Do not manually clean up
   before observing the result.
4. Send a new event from the member after close or failed refresh. Wait
   up to five seconds for the control and observe the old listener for
   one second. Record attempts and counts, then call `destroy()` directly
   as a diagnostic control. Finally remove the foreign ID and shut down
   the fixture's client and member.

| First removal | Calls / retained after Spring destruction | Old listener received fresh event | Calls / retained after manual destroy |
|---|---|---|---|
| Normal | 1 / 0 | No | 1 / 0 |
| Throws before delegation | 1 / 1 | Yes | 2 / 0 |
| Throws after successful removal | 1 / 1 | No | 2 / 0 |

All six probes gave this pattern. The control received the new event
and the client remained live. Both topic probes returned `false` on
the second remove after a successful but unacknowledged first remove.
A retained ID means unresolved ownership, not proof of live delivery.
A quiet polling window alone is not proof of cleanup.

## Removal contract

Today `afterSingletonsInstantiated()` rolls back a failed add, retaining
IDs whose removal threw. Spring destruction can retry those. But a
normal close or unrelated late refresh failure often invokes `destroy()`
only once. It walks the registrations once and leaves failed IDs behind.

Limit the production change to `HzListenersAutoRegistrar` in
`toolkit-spring-common`. Track eligibility per registration, not just
a registrar-wide flag or a count by kind. Keep the existing instance,
remove function and UUID together. Do not look up a new proxy by name.

| Event | Decision |
|---|---|
| Remove returns `true` or `false` | Terminal. Forget the registration and decrement the matching count once. Never retry a normal return. |
| First destruction, first removal throws a `RuntimeException` | Keep that ID counted. Finish the first pass over all siblings, then retry only newly failed IDs once, in registration order. |
| Startup rollback removal throws | Keep the original add failure primary and the removal exception suppressed as today. Another failed initialization skips this survivor. Destruction may attempt that ID once, not twice. No third implicit attempt. |
| Retry throws again | Keep the ID and count, retain warning visibility and continue cleanup. A later explicit destroy may try each remaining ID once per call. No automatic loop. |
| Destroy requested during registration | Mark destruction pending. Give the first destruction that actually runs the retry opportunity, including for a late returned ID. Do not start the next registration. |
| Concurrent or reentrant destroy during cleanup | Do not start another pass or wait for the caller. An empty later close performs no removal. |

Keep ownership serialized through the existing lifecycle guard. Do not
hold a Java monitor across Hazelcast calls, cancellation callbacks or
logging. Do not broaden exception handling to swallow fatal errors.
Keep existing counter keys, suppression rules and diagnostic redaction;
do not add payloads, bean dumps or raw error text to new messages.

The bound is on calls, not elapsed time. With N owned IDs on entry to
the first executing destruction and F eligible failures, issue at most
N + F removes, F <= N. A provider call can block; the second pass can
delay meter disposal and the next Boot 3 binding. No sleeps, scheduled
retry, new timeouts or client shutdown. Persistent failure can leave a
listener active. Do not claim exactly-once processing, cancellation of
in-flight callbacks or recovery when add never returned an ID.

## Regression and delivery

### 1. Capture the failure and fix the shared lifecycle

Start with [TopicRegistrarTest](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/TopicRegistrarTest.java).
Use stateful test doubles for maps and both topic kinds. Reproduce
a stale owned listener after one destroy on the base, then assert recovery.
Do not simulate success with a second explicit close in the passing case.

- Verify exact call order and UUIDs with a successful sibling, two
  failures and a foreign control. Cover `true`, immediate `false`,
  throw-before then success, throw-after then `false`, and persistent
  failure. Check counts between passes and after explicit retry. Update
  the existing one-call expectation in
  `teardownContinuesAfterRemovalErrorAndOnlyRemovesOwnedIds`; retain
  its sibling and foreign-ID assertions.
- Mix a failed rollback survivor with a new registration on a later
  initialization. Check per-ID limits, exception identity and suppression,
  including the same exception object. Avoid changing alias deduplication,
  proxy identity or registration order.
- Use latches and bounded futures, not timing sleeps. Exercise close
  while add is blocked, close from a removal callback on another thread,
  reentry during the retry, repeated close and attempted reinitialization
  after destruction. Ensure no deadlock and no duplicate count changes.

### 2. Prove isolation in Spring

Use the existing starter suites rather than publish another test utility.

- Extend Boot 3's `Boot3TopicListenerIntegrationTest` with a borrowed
  client, independent subscription and replacement context. Exercise
  both ordinary and reliable topics, including a failure after successful
  removal. Preserve reliable sequence and error policies.
- In `Boot3MultiClusterValidationTest` and `Boot3MultiClusterOwnershipTest`,
  cover detach with the same destination on two clients. The other
  binding must still work. Check eventual meter cleanup, repeated close,
  and continued cleanup of the second slot after persistent failure.
  Keep [the existing scope](multi-cluster-decision.md); no rerouting.
- Extend [Boot4IndexedLifecycleTest](../toolkit-spring-boot4/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot4/Boot4IndexedLifecycleTest.java)
  for deferred destruction, partial startup and indexed cleanup. Preserve
  existing error and suppressed-exception assertions. Do not treat an
  invalid index rejected before registration as a rollback test.
- For a real partial startup, let one add return an ID before the
  second fails. Check rollback before Spring destruction, then start a
  replacement on the same client. Separately fail a later callback after
  registration succeeded. Keep a healthy context and foreign listener
  live. Neither the old nor failed context may receive fresh test events
  after successful cleanup. Record exact removals and verify fresh
  delivery to the replacement, healthy context and foreign control.

### 3. Qualify the packaged implementation

Add `ListenerCleanupCompatibilityTest` under
[staged consumer tests](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer).
Use the selected starter's real registrar on an application-owned client,
not a new registrar constructed by the test. Verify the actual registrar
and toolkit class origins. Keep fault injection test-only. Never destroy
a shared distributed object or call global shutdown. Use isolated
clusters, named events, bounded queues and unconditional fixture cleanup.

Require each of these non-parameterized cases exactly once in the XML
for each [qualifyConsumer](../gradle/consumer-compatibility.gradle) cell:

| Case | Expected observation |
|---|---|
| `mapCloseRetriesBeforeRemoval()` | First remove throws before delegation; one close clears the owned ID and leaves foreign delivery intact. |
| `topicCloseHandlesLostConfirmation()` | Delegate successful removal, then throw. Retry the identical ID and accept a normal negative result. |
| `reliableCloseRetainsForeignListener()` | Retry a failed removal without disturbing the independent subscription or replaying application messages. |
| `failedRefreshAllowsReplacement()` | Fail after the registrar initialized, observe Spring teardown and restart on the same client. Verify new event routing. |

Reject missing, renamed, duplicate, skipped, failed or stale cases.
Prove the verifier rejects one omitted case and one duplicate in local
fixtures. Preserve all 285 prior tests. With these four additions per
cell, expect 34 / 42 / 31 on Boot 2 / 3 / 4 per Hazelcast version,
321 tests in nine cells. Do not use the aggregate as a substitute for
named assertions. Keep the 5.6.0 classpath exception scoped as before.

### 4. Documentation and verification

At implementation time, set `0.45.0-SNAPSHOT` and update unreleased
notes, the matrix, the upgrade guide and the README listener section.
Include a runnable test-backed example of closing and replacing a
context while retaining the client. Document the extra provider call,
unresolved failures and the distinction between removal and a callback
already dispatched. Leave the 28 pinned example inputs unchanged.

Java 17, Docker and Bash, after the new tests exist:

```bash
set -euo pipefail
./gradlew :toolkit-spring-boot3:test --tests '*TopicRegistrarTest' --rerun
./gradlew :toolkit-spring-boot3:test --tests '*Boot3TopicListenerIntegrationTest' \
  --tests '*Boot3MultiClusterValidationTest' --tests '*Boot3MultiClusterOwnershipTest' --rerun
./gradlew :toolkit-spring-boot4:test --tests '*Boot4IndexedLifecycleTest' --rerun
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
python3 -B scripts/check_meter_tests.py
python3 -B scripts/check_http_tests.py
git diff --check
```

Archive reports before cleaning. Run the [staging and nine-cell loop](plan-0.40.0.md#4-verification-and-stop-conditions)
with `0.45.0-SNAPSHOT` and a dedicated output directory. Verify the
manifest before each cell, retain XML and runtime inventories, and
compare all ten module payloads, API and metadata with the reviewed
baseline. Require no public contract or dependency change. Keep 29
Maven variants on 5.7.0, upgrade, logging, fenced lock, Docker, HTTP,
four tracing reports, 22 JMH smoke cases, AOT and both native builds
with comparison on the same reviewed PR head. Use automatic Compatibility
and Integration Tests; no new publication workflow or manual duplicate.

Stop on any foreign removal, borrowed-client shutdown, unexpected
registration, delivery after confirmed cleanup, lost startup exception,
extra attempt, deadlock, changed public contract or missing evidence.
Report inconclusive or blocked probes separately. Do not tag or publish.

## Delegation

Planning used two read-only `gpt-6.2-sol` medium agents for registrar
analysis and independent coverage review, followed by a `gpt-6.3-astra`
high lifecycle review. The coordinator ran the live baseline probes.
Token usage is unknown. The review identified deferred destruction,
mixed rollback survivors and shutdown latency as explicit gates.

Two `gpt-6.2-sol` high workers handled the registrar and focused tests,
and the staged consumer and Boot 3 topic fixture, respectively. The
coordinator owned multi-client and indexed tests, integration fixes,
Gradle, verification and documentation. A `gpt-6.3-astra` high reviewer
found that a second failed initialization could consume another removal
attempt during rollback. The coordinator reproduced it with a failing
test and fixed it; re-review found no remaining blocker. Follow the
[multi-agent plan](multi-agent-plan.md) at PR time.

## Local implementation evidence

The original implementation failed four registrar tests and the deferred
indexed-destruction case. All four new packaged tests failed on the
0.44 stage with Boot 3 / Hazelcast 5.7.0. In particular, fresh events
reached the old map and reliable topic listeners. The ordinary topic
test instead found an unresolved ID after a lost confirmation.

The final local 0.45 stage has 350 verified files, manifest SHA-256
`66b5426de2fd61078f8c1f75570171da7bf9b9234e2e3317c209c621ee4d4681`.
All 28 frozen application inputs match their pins. Of 163 classes
in ten main JARs, only the registrar and its three nested types differ
from the 0.44 stage. The supplemental Boot 4 metadata differs only in
line endings. API and configuration metadata findings match 0.44.

- 61 focused cases passed across Spring common and Boot 2, 3 and 4.
  The partial-start test uses an independent control, a healthy context
  and a replacement on the same live client.
- All 321 staged Gradle tests passed without skips, including four named
  listener cases in each of nine cells. The tests register the packaged
  starter configuration and property binding directly so the test client
  proxy is not passed to an unrelated JCache provider. The verifier
  rejected missing, duplicate and stale XML in separate local mutations.
- The Boot 4 catalog passed 19 tests, JVM and generated JVM exchanges,
  failure controls, fallback and native input checks. These are not
  independent native executable builds.
- The final stage passed all 29 Maven variants (135 launches across
  Boot 2, 3 and 4). All three reports matched the same run and digest.
- The Java 17 Gradle build passed. Module and example XML reports
  contained 998 passing tests without skips, including 78 HTTP and ten
  tracing cases. The meter and HTTP contract checkers and the mapped
  Docker address and single-member routing check passed. The focused
  cases overlap these totals; do not add them together.

Same-head CI remains pending, including frozen upgrade rehearsals,
the fenced lock checks, the remaining tracing runs, JMH and both
independent native builds with comparison. This is not a release.
