# 0.38.0 plan: typed topic events for Spring applications

**Status: [implemented as a test-only sample](upgrade-guide.md#typed-topic-events-in-0380), not released.** Base:
[PR #42](upgrade-guide.md#ci-confirmation-for-0370), main
`818edfb17056590cb64c7a1797087f81f38a3e86`.
[Roadmap](roadmap-to-1.0.md#0380--typed-topic-events)
| [Existing topic contract](../README.md#topic-listeners)

## Consumer outcome

An order service injects a typed publisher, not a Hazelcast client.
The deployment chooses one transport explicitly. Another application
receives an `OrderPlaced` value through an annotated Spring bean. The
example must demonstrate what happens when the two applications disagree
on serialization, when the client reconnects and when the context closes.

The missing piece is a tested producer-to-consumer recipe. The current
README begins at the listener; existing live topic tests send strings
directly. A successful call to `publish` does not establish which Java
type was decoded or whether the projection committed.

**Decision: use an application-owned Spring declaration first.** Deliver
a runnable example and reusable verification, not a new toolkit annotation.
Keep the ten published modules, dependencies, configuration metadata,
starter defaults and public API unchanged. Reopen the API decision only
with a failing consumer case that cannot be addressed by a typed bean
and existing listener annotations. A method interceptor, automatic Spring
event forwarding and implicit transaction hooks would introduce additional
proxy, ordering and feedback-loop behavior without solving codec mismatch.

## Evidence at the base

- The shared module resolved Spring Context 5.3.34, Boot 2.7.18 and
  Hazelcast 5.7.0. Keep Java 17 and the existing JVM compatibility matrix.
- [HzListenersAutoRegistrar](../toolkit-spring-common/src/main/java/io/github/javaquasar/hazelcast/toolkit/spring/listener/HzListenersAutoRegistrar.java)
  discovers annotated targets, passes actual beans to Hazelcast, validates
  names and interfaces, deduplicates registrations and owns their UUIDs.
  Reuse it. Do not add a second scan or a reconnect registration loop.
- [Boot 3 topic integration](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/Boot3TopicListenerIntegrationTest.java)
  already covers context replacement, migration to a surviving member,
  ringbuffer eviction and callback policies. The [staged smoke](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/HazelcastCompatibilityTest.java)
  checks ordinary topic cleanup and Compact map data separately.
- A temporary Java 17 probe compiled once against 5.7.0 and ran against
  each matching Community member/client pair. It used the current
  registrar, Spring publisher beans backed by member topic method
  references, a client with annotated listeners accepting `Object`, and
  one loopback member per JVM. Both topic kinds used the literal `orders`
  with distinct payload IDs. An explicit writer used type `sample.order.v1`
  and field `wireId`, not the record component name `id`.

| Hazelcast | Receiver with codec, ordinary / reliable | Receiver without codec, ordinary / reliable |
|---|---|---|
| 5.5.0 | Order / Order | GenericRecord / GenericRecord |
| 5.6.0 | Order / Order | GenericRecord / GenericRecord |
| 5.7.0 | Order / Order | GenericRecord / GenericRecord |

All twelve payloads carried the expected ID. The missing-reader case
was **not** a publishing error. This was an in-process observation with
separate serialization services, not evidence for every schema, separate
JVMs, client-originated sends or crash recovery. Recreate these controls
in tracked tests; do not depend on the temporary probe.

## Application contract

The [sample](../example-spring-boot3/samples/topic-events/README.md)
lives outside the frozen application sources. Compile the exact sample
sources as test-only inputs, not copied snippets. Provide a Java 17
command, expected events and cleanup instructions. Never require a new
published module, Docker image or port reservation to run the example.

```java
@Bean
OrderEventPublisher orderPublisher(@Qualifier("ordersClient") HazelcastInstance client) {
    return OrderEventPublisher.ordinary(() -> client);
}
```

- Define the named instance explicitly in the sample. Keep the topic
  constant a trimmed, nonblank literal. Use an ordinary
  `@HzTopicListener(topic = OrderEventPublisher.TOPIC)` implementing `MessageListener<OrderPlaced>`.
  Provide a separate reliable binding using `getReliableTopic` and
  `@HzReliableTopicListener` with `ReliableMessageListener<OrderPlaced>`.
  Demonstrate the two paths independently, never broadcast one command
  to both by default. Use qualifiers if both publishers exist.
- One named instance and one topic kind per publisher. No connection
  attempt on bean construction, no silent fallback to the primary bean.
  Resolve the proxy at send time. Reject null events. Call `publish`
  once, propagate failures and make no toolkit retries. Never destroy
  a topic, close a borrowed client or remove foreign registrations.
- The example owns a versioned Compact serializer for an immutable event
  with a stable event ID, order ID, ordinal and nullable field. Configure
  both application endpoints. Assert actual field names, values, type name
  and null handling; a Java equality check alone can mask fallback.
  Reject unexpected representations at the application boundary before
  mutating state. Do not convert arbitrary `GenericRecord` values silently.
- Keep the order projection idempotent by event ID. Show a deliberate
  duplicate: two observed deliveries, one projection change. A local
  test ledger is not durable deduplication. Explain a transactional unique
  ID and projection update for persistent storage. Do not imply atomic
  database write plus publish; use an application outbox if required.
- The optional Boot 3 paired-client sample must resolve
  [registry.client(id)](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/multiclient/HazelcastClientRegistry.java)
  on every send, not cache a topic or client. A call beginning after
  detach fails before lookup. Detach cannot recall an in-flight call.
  Do not extend paired-client support to other starters.

## Delivery boundaries

Use the [ITopic contract](https://docs.hazelcast.org/docs/5.5.0/javadoc/com/hazelcast/topic/ITopic.html),
[ordinary topic documentation](https://docs.hazelcast.com/hazelcast/5.7/data-structures/topic)
and [reliable topic documentation](https://docs.hazelcast.com/hazelcast/5.7/data-structures/reliable-topic)
as the ceiling for claims.

| Situation | Required behavior and limits |
|---|---|
| Sequential sends | Check per-listener order for one healthy publishing member. Do not promise total order across publishers, clients, members or listener beans. |
| Ordinary topic | No replay for missed messages. A later sentinel proves a live path, not gap recovery. |
| Reliable topic | Ringbuffer sequence and retention govern delivery. Test strict cancellation and tolerant continuation after overwrite. Sequence notification is not a processing commit. Explain the chosen start position and terminal callback policy. |
| Rejection or ambiguous failure | Surface the observed error. No automatic replay, topic switch, or assumption that an uncertain send was never delivered. A normal return is not a subscriber acknowledgement. |
| Unsupported scope | No exactly-once claim, event sourcing, durable checkpoint service, timeout policy, schema registry, reactive bridge or native topic support. Keep the existing Boot 4 indexed topic exclusion. |

## Implementation sequence

### 1. Capture the failure before adding the sample

Start implementation from current `main` with `0.38.0-SNAPSHOT` and
English [unreleased notes](unreleased.md). First write a failing
receiver-side type assertion for a publisher with a registered Compact
codec and an unconfigured receiver. Inspect the wire object through a
diagnostic interceptor on the actual listener. Do not expect raw Java generic
parameters to validate payloads. Register the matching reader and require
a typed delivery. Keep the original setup as a permanent negative control.
Treat a missing writer separately: automatic serialization may succeed.
Use a deliberately throwing serializer for a deterministic write failure.

### 2. Add the executable producer and consumer

Use Spring 5-compatible declarations, a qualified instance, explicit
serializer configuration and the existing registrar. Keep the sample
package outside application component scans. Compile it in a test-only
source directory shared by the staged consumers. Provide a focused
sample test or launcher that runs without the rest of the matrix. Show
how to start the receiver before sending and close it afterwards.
A service method, not the test harness, must invoke the injected
publisher. Only setup, independent probes and negative controls may
use direct Hazelcast calls.

### 3. Cover the lifecycle on Boot 3

Extend the existing Boot 3 suites, preserving their current controls:

1. **Isolation and ordering.** Use two unique clients and one isolated
   member. Use the same literal on both transports with different IDs.
   Prove the two streams do not cross. Send an ordinary pre-registration
   event, then a post-registration sentinel. Record every callback
   before deduplication. Use a single publishing member for the ordering
   assertion and separately demonstrate a client-originated send.
2. **Registration and close.** Reuse [TopicRegistrarTest](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/TopicRegistrarTest.java)
   for invalid declarations, proxy discovery, aliases, rollback and
   cancellation. Verify a foreign subscription still receives a fresh
   sentinel after context close, no new callback reaches a retired bean,
   and replacement creates one registration per kind. Do not count
   in-flight callbacks as fresh sends.
3. **Reconnect.** Reuse the two-member fixture and its pinned routing.
   Wait for partition safety, observe disconnect and connection to the
   survivor on the original instance. Use separate readiness probes
   with unique IDs, not blind delays. Publish fresh application events
   through the same beans after recovery. Assert one delivery per ID
   in the healthy window, no duplicate registrations, and no application
   retries. Preserve the existing reliable gap and callback-error cases.
4. **Failure.** Inject a writer failure before transport. Assert failure
   at the caller, no projection change, no retry and a later valid
   sentinel through the same route. Use an independent scripted failure
   after invocation to model ambiguity; assert one invocation only.
   Do not rely on filling an unbounded queue or a wall-clock timeout.
5. **Paired bindings.** Use `Boot3PairedTopicTest` with the existing
   `Boot3MultiClusterBindingsSupport` fixture and
   the same topic name on independent clusters. Prove isolation before
   detach, rejection by the existing publisher after detach, continued
   peer delivery and survival of both borrowed clients after close.

Use bounded polling, unique cluster and instance names, loopback-only
interfaces, ephemeral ports and discovery disabled. Capture asynchronous
failures for the test thread. Use a positive sentinel and bounded quiet
window for negative assertions. Close contexts, then fixture-owned
clients and members in finally blocks. No global shutdown or sleeps.

### 4. Require the staged matrix

Add `TopicEventCompatibilityTest` under `gradle/consumer-tests/java`
beside `HazelcastCompatibilityTest`. Use distinct named tests, not one
parameterized result whose name varies across JUnit versions:

| Mandatory case | Assertion |
|---|---|
| `ordinaryCompactEvent()` | The injected publisher reaches the annotated listener, the nullable payload round-trips and duplicate IDs change the projection once. |
| `reliableCompactEvent()` | The reliable binding delivers typed numbered payloads in sequence, without leaking to the ordinary listener. |
| `missingReaderCodec()` | An interceptor observes the GenericRecord on both kinds and checks rejection by the real callback; neither projection changes. |
| `failedWriterDoesNotRetry()` | A broken serializer cannot silently fall back. The caller observes failure and a subsequent valid event succeeds. |

Update [qualifyConsumer](../gradle/consumer-compatibility.gradle) to
require the exact four XML method names in their class, once each.
Keep the existing origin, logging and map checks intact. Exercise a
missing or duplicate case as a negative control. Use the actual sample
classes in these tests. Do not add a separately counted sample test to
the matrix. With 36 additional cases, the target is **210** mandatory
Gradle results across nine cells: **21 / 29 / 20** on Boot 2 / 3 / 4
for each Hazelcast line. Preserve all 174 prior cases.

### 5. Document and decide

Update the README producer and listener example, sample instructions,
upgrade guide and roadmap with verified outcomes. Document serialization
on both endpoints, idempotency, ownership, subscription readiness,
reconnect gaps and failed-send ambiguity. Keep the upgrade note explicit:
existing applications require no configuration change. No new public
types, metadata, runtime dependencies or published artifacts by default.
If a reproducible toolkit defect is found, isolate it with a failing
test and review the smallest fix separately before broadening scope.

## Verification and stop conditions

Use Java 17, Bash, Docker and an isolated checkout with an empty stage:

```bash
set -euo pipefail
./gradlew :toolkit-spring-boot3:test --tests '*Topic*Test' --tests '*MultiClusterBindingsTest' --rerun-tasks
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
./gradlew clean stageCompatibility -PreleaseVersion=0.38.0-SNAPSHOT --no-build-cache
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew metadataFixtures metadataReport apiCompatibilityReport \
  "-PexpectedManifestDigest=$digest" -PapiPython=python3
for boot in 2 3 4; do
  for hz in 5.7.0 5.6.0 5.5.0; do
    echo "$digest  build/consumer-manifest.json" | sha256sum --check
    args=()
    if [[ "$hz" != 5.7.0 ]]; then args+=("-PconsumerHazelcastVersion=$hz"); fi
    ./gradlew ":example-spring-boot$boot:qualifyConsumer" -PreleaseVersion=0.38.0-SNAPSHOT \
      -PusePublishedToolkit=true -PtoolkitStagingRepo=build/development-repo \
      -PverifyConsumer=true -PapiPython=python3 "${args[@]}" --rerun-tasks
    mkdir -p "build/topic-results/$boot/$hz"
    cp -R "example-spring-boot$boot/build/test-results" "build/topic-results/$boot/$hz/"
  done
done
git diff --check
```

- Repeat the focused reconnect and close scenarios three times on fresh
  fixtures. Preserve XML per attempt. Reject wrong routes or payloads,
  duplicate callbacks in the controlled window, missing sentinels,
  ownership violations, hidden serialization errors or leaked resources.
- Inspect fresh reports, selected dependencies and artifact origins.
  Keep [PR #42 controls](upgrade-guide.md#ci-confirmation-for-0370):
  27 fenced-lock cases, 78 HTTP cases, 26 Maven builds with 132 expected
  outcomes, three frozen upgrades, logging, API, metadata, mapped-port
  Docker proofs, Boot 4 AOT and Linux native checks. Do not treat those
  controls as evidence of topic support outside the JVM matrix.
- Stop on missing, stale, skipped or failed mandatory checks or a
  changed frozen example inventory. Report blocked checks separately.
  Require [Compatibility](../.github/workflows/hazelcast-compatibility.yml)
  and [Integration Tests / all-tests](../.github/workflows/integration-tests.yml)
  on the same reviewed head before merge. No tag, release or upload.

## Delegation

Planning used two read-only reviews of the same revision:
`gpt-6.3-astra` high for API and lifecycle boundaries, and
`gpt-6.2-sol` medium for test design. The coordinator checked resolved
dependencies and ran the three-version probe. The missing-reader result
is why the plan separates representation mismatch from writer failure.
Token usage is unknown.

Follow the [multi-agent plan](multi-agent-plan.md) during implementation.
The coordinator owns event shape, sample, shared Gradle wiring, docs,
all Gradle runs and final verification. After freezing the sample
contract, use at most two write-enabled workers: one for Boot 3 topic
and paired-client test sources, one for staged consumer test sources.
Prefer `gpt-6.2-sol` medium where writable, otherwise use the available
developer role and record actual effort. Return file paths, failing
cases, proof and remaining risks, not logs. Then request a separate
`gpt-6.3-astra` high review of callback ordering, loss, detach and
serialization. On a later PR use one read-only `gpt-6.2-sol` low GitHub
monitor pinned to the head SHA.

Implementation used two write-enabled `gpt-6.2-sol` high developers
for the staged suite and Boot 3 lifecycle tests respectively. The
coordinator implemented the sample, qualification checks and verification.
Independent `gpt-6.3-astra` high review led to typed listener interfaces,
assertions on actual callback rejection and ambiguous-failure controls
for both transports. No published API change was needed.
