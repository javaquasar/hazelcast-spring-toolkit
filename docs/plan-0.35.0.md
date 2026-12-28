# 0.35.0 plan: two explicitly bound Hazelcast clients

**Status: [merged in PR #40](upgrade-guide.md#ci-confirmation-for-0350), not released.** Base:
[PR #39](upgrade-guide.md#ci-confirmation-for-0340),
`45a1dae5b61ae35693c80c217ccf7286bed4a68e` on main. The candidate is
`0.35.0-SNAPSHOT`. This is a
[development milestone](roadmap-to-1.0.md#0350--two-application-owned-clients),
not a release request. The [single-instance support matrix](compatibility-matrix.md)
remains in force until the decision below.

## Decision and user outcome

An application already owns an orders client and a catalog client.
Both clusters use the same map, cache, topic and key names. A write,
listener or metric meant for orders must never silently use catalog,
including while orders is offline. The application must be able to
detach one binding without closing either borrowed client.

Reopen [C2](multi-cluster-decision.md#conditions-to-reopen) for **one
Boot 3.5.7 JVM context, Java 17, Hazelcast and Hazelcast Spring 5.7.0,
exactly two application-owned clients and one shared registry**. Start
with explicit programmatic bindings. Reuse the public client factory
if desired; do not make a second connection from starter defaults.
This tests actual integration, not two copies of a Spring application.

The [0.34 reproduction](multi-cluster-decision.md#0340-baseline) confirms
two independent risks. A normal context fails or chooses one client by
injection name or primary status. Separately, two unqualified binders
on one registry publish eight IDs instead of sixteen. A successful
startup alone proves neither routing nor metric independence.

## Binding contract

See the [example and ownership rules](multi-cluster-decision.md#0350-experiment).
The implementation borrows both clients and all configured managers.
There is no toolkit-owned manager in this mode.
Keep the opt-in Boot 3 only. Do not silently interpret these settings
as supported on Boot 2 or 4.

| Input | Example | Rule |
|---|---|---|
| Explicit switch | `hazelcast.toolkit.multi-client.enabled=true` | Select the new path before any single-instance collaborator is created. Absent or false preserves existing behavior. |
| One application binding definition | `orders -> ordersHz`, `catalog -> catalogHz` | Map stable logical IDs to explicit Spring singleton bean references. No lookup by type alone. |
| Default ID | `orders` | Exactly one existing ID; default for unqualified toolkit listeners only. Never infer a default from availability. |
| Per-ID attachments | Named listener beans and optionally a matching JCache manager | Bind each listener once. Never infer a persistence unit, manager or Spring caching default from the first client. |
| Metric identity | `client=orders`, `client=catalog` | Use the validated ID, not another independently configured name. |

Review the minimal binding definition and switch in the first change.
Prefer a Boot 3-specific immutable definition with names resolved by
the container. Avoid optional JCache/Micrometer types in its core
signature. No new module or mandatory dependency. Validate exactly
two distinct IDs matching `[a-z][a-z0-9-]{0,31}`, without trimming,
case folding or aliases derived from endpoints. Reject duplicates
before conversion to a map. Reject missing or duplicate definitions,
bindings without opt-in, unbound/extra instances, aliasing one object
twice, members, missing default, non-singletons and duplicate listener
ownership. Detect conflicting single-instance configuration and
unsupported features with an actionable error, never a fallback.

Validate the static plan before acquiring toolkit resources. Resolve
and check live client and manager identities before attaching listeners
or meters. The toolkit cannot prevent the application from starting its
own clients first. Use distinct test cluster names and member UUIDs for
proof, not as permanent identifiers: UUIDs change after restart.
Do not leak addresses, credentials or instance names in errors or tags.

## A. Selection and scoped Spring wiring

1. Turn the six [baseline cases](multi-cluster-decision.md#0340-baseline)
   into repeatable consumer regressions. Keep the legacy characterization
   with opt-in off. Show the missing second binding on 0.34 before
   implementing the positive cases. Never fix ambiguity by introducing
   a global `@Primary` or renaming a parameter.
2. Audit all [Boot 3 imports](../toolkit-spring-boot3/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports).
   Explicitly gate both core paths, including the no-JCache companion,
   JCache and native managers, L2 companions, health, diagnostics, the
   Actuator endpoint and both metric binders. Ensure Boot's own Hazelcast
   and cache auto-configurations do not create a third instance or
   implicit manager. No consumer-side exclusion of the toolkit starter
   in the positive path. Do not short-circuit existing exclusion guards.
3. Use a single validated binding registry for all new collaborators.
   Look up clients by ID or explicit Spring qualifier. Never expose an
   unqualified toolkit instance. Exercise both registration orders and
   both defaults, a misleading `hazelcastInstance` bean name and a primary
   on the non-default client. Verify actual object identities, not bean
   counts alone. Test omitted/false opt-in with zero and one supplied
   instance, application overrides, member mode and both exclusion forms.
4. Scope each registrar to its assigned beans including JDK proxy paths.
   Verify unqualified listeners attach only to the declared default.
   Reuse the selection idea in [MultiClusterFixture](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/MultiClusterFixture.java),
   not a copy of the test container or an unrestricted global scan.
   Scope diagnostics and provider counts the same way. Read-only
   per-ID status must not create maps, caches or connections. For this
   experiment both clients are required for aggregate readiness; a peer
   outage alone must not change liveness. No new public HTTP schema.

**Exit:** normal Boot discovery works without exclusions, routing is
independent of naming, and all invalid bindings fail before any partial
registration survives. Explicitly document any incompatible property
combination. A disabled path must preserve 0.34 metadata and behavior.

## B. Two clusters, one registry

Build on [NearCacheMeters](../toolkit-metrics-spring/src/main/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/NearCacheMeters.java)
and both public binders. Prefer additive overloads accepting a trailing
logical ID after the filters. Preserve all old descriptors, original
two-tag inventory and the [0.34 IMap-only path](micrometer-compatibility.md#imap-without-jcache).
No extra tag on ordinary single-client meters. Bind the opt-in pair
only when Micrometer core is present and metrics are explicitly enabled.

- Add only `client` to the existing `cache` and `kind` tags. Reject
  duplicate IDs before discovery, even for empty clients. Reserve per
  registry and release on rollback and detach. Do not introduce global
  strong references to application registries. A filter stripping the
  tag or merging IDs must not silently reuse the peer's instrument.
  Fail without removing incumbent or application-owned meters. Keep
  legacy and tagged schemas out of the same registry for this feature.
- Preserve the untagged eight-ID negative control. For one included
  `shared-map` on each client require **16 exact IDs**, eight per ID,
  in both bind orders. Verify type, tags and instrument identity.
  Warm both clients, then issue unequal batches of value-checked reads
  to one side at a time. Compare raw before/after hits to each client's
  local stats and require zero peer delta. Repeat after each restart;
  compare fresh deltas rather than assuming counters never reset.
- Cover include/exclude precedence, excluded-name churn, late discovery,
  destroy/recreate and same-name IMap/JCache separation. Test a conflict
  in one registry, retry, delayed callbacks and independent detach.
  After one detach expect eight peer IDs, then zero owned IDs after
  final close. Preserve unrelated meters and replacements. Scraping
  must not enumerate distributed objects.

**Exit:** neither an alias collision nor a second binder can report
the first client's data. If a distinct schema cannot be preserved,
block promotion rather than changing the single-client contract.

## C. Data, recovery and ownership

- **Core path:** no JCache API, L2 off, no Spring Cache manager requested.
  Write different sentinels through both clients to the same map/key;
  read on both members. Update and evict one side while asserting the
  peer is unchanged. For maps and ordinary topics include one proxied
  listener and one default listener. Require exactly one matching token
  per route, independent positive delivery, then a bounded quiet window.
- **JCache path:** explicitly bind one manager per client. Verify
  `HazelcastCacheManager.getHazelcastInstance()` and reject cross-wiring.
  With the Spring adapter present, exercise two named wrappers, an
  application-selected `CachingConfigurer` default and an explicit
  `@Cacheable(cacheManager=...)` route. Without it retain the raw managers
  only. No implicit native fallback. Keep the existing single-unit
  Hibernate experiment as a control, not a feature. Reject toolkit L2
  opt-in and native Spring Cache in the new mode until designed separately.
- **Outage:** stop the orders member, not the client; repeat for catalog.
  Require affected status DOWN, peer UP and fresh successful peer I/O
  and events. A bounded failed offline write must not appear on the peer.
  Restart on the same address with a new UUID and distinct data. Require
  the original client, correct first warmed-proxy read, listeners once,
  readiness recovery and the same 16 meter IDs after each cycle.
  Start with 10 s connect, 5 s invocation, 20 s observation and 10 s
  teardown bounds and a 120 s outer bound. No fixed sleeps as proof.
- **Teardown:** inject failure during the second binding and after
  registration. Stop admission, remove listeners and monitors, release
  meters and close only owned managers in reverse acquisition order.
  Verify cleanup during registration and retry, double close, late
  completions and real I/O on borrowed clients and managers afterward.
  A detached binding must not reattach on reconnect. Keep test clients
  and members under caller cleanup in `finally`; never use `shutdownAll()`.

## D. Staged evidence and decision

Use one clean manifest. Add a dedicated staged Boot 3 consumer in
[the Maven harness](../experiments/maven-consumer/verify.py), not a
test-fixture dependency. Reuse the core-present graphs with and
without the API. Add a separate Boot-aligned adapter-present graph
for the Spring Cache pair; check the actual compile and runtime JARs.
Keep the original 25 builds and 121 outcomes as independent controls.
Boot 3 adds six legacy controls, two invalid-binding controls and three
paired outcomes, including one new adapter build. The resulting total
is 26 builds and 132 JVM outcomes across all profiles.
Use normal discovery, fresh JVMs, isolated loopback ports and cluster
names, matching starter/binder origins and one shared registry.
Test positive and invalid routes. Persist SHA, manifest digest, run
nonce, graph, per-ID events, raw hits, outage and teardown results.
Reject missing, stale, swapped, skipped or duplicate evidence. Do not
count the nine single-client Gradle combinations as multi-client tests.

Use Java 17, Maven 3.9.11, Python 3.11+ and Docker. From the repository
root, after implementing the new scenarios:

```bash
set -euo pipefail
./gradlew :toolkit-metrics-spring:test :toolkit-spring-common:test
./gradlew :toolkit-spring-boot3:test --tests '*Boot3MultiCluster*' --rerun
python -B -m unittest discover -s experiments/maven-consumer -p 'test_*.py'
./gradlew clean stageCompatibility --no-build-cache
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
python -B experiments/maven-consumer/verify.py \
  --repo "$PWD/build/development-repo" --manifest "$PWD/build/consumer-manifest.json" \
  --digest "$digest" --version 0.35.0-SNAPSHOT --revision "$(git rev-parse HEAD)"
git diff --check
```

Run the new focused outage and ownership tests three times. Retain the
[0.34 verification gates](plan-0.34.0.md#delivery-and-verification)
including a clean metadata comparison, an explicit API review against
0.34 callers, Docker, HTTP, frozen upgrades, logging and Boot 4 AOT.
Keep performance tests isolated. Require both CI runs on the reviewed
head and inspect their container proofs before merge.

**Go** only for the exact configurations proven by staged consumers
and repeated isolation tests. Record results by capability in the
[decision note](multi-cluster-decision.md), including failures and
skips, migration instructions and a minimal example before changing the
support matrix. Any cross-write, ambiguous attachment, lost series,
leak or missing proof is a **no-go** for public support. Keep the
reproducer; do not ship a partially working opt-in. Do not infer Boot 2,
Boot 4, Hazelcast 5.5/5.6, native image, dual-L2, automatic failover,
replication, dynamic tenant discovery or arbitrary cluster counts.

## Delivery and delegation

Planning used a `gpt-6.3-astra` high reviewer for Spring selection and
ownership and a `gpt-6.2-sol` medium tester for meter isolation. The
coordinator reran the C2 suites and six consumer JVMs. Token usage unknown.

Implementation used workers with inherited settings for tagged binders,
live integration tests, staged Java consumers and cleanup regressions,
at most two at a time. The coordinator owned the Spring contract and
wiring, selection controls, Gradle runs, Maven verifier, integration
and [evidence](multi-cluster-decision.md#local-evidence-for-0350).
Independent `gpt-6.3-astra` high review led to additional checks for
proxied duplicate endpoints, implicit Spring Cache defaults, registration
errors and meter replacement. See the [unreleased notes](unreleased.md).
Token usage is unknown. Use one read-only `gpt-6.2-sol` low GitHub
monitor for a later PR. Follow the [delegation rules](multi-agent-plan.md).
No release refs, signing, registry edits or publication.
