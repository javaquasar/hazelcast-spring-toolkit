# 0.20.0 plan: two Hazelcast clients in one Spring context

**Status:** test-only investigation on main baseline `dea38e9`
(`0.19.0-SNAPSHOT`). See the [C2 decision](multi-cluster-decision.md)
for the results and limitations. No multi-cluster support announcement.

## Decision to make

Can one service keep orders and catalog data on independent clusters
without routing a write, event or cache lookup to the wrong one? Prove it
with two live clients, one Boot 3.5.7 application context and one meter
registry on Java 17 and Hazelcast 5.7.0. Use the same map, cache, topic and
key names on both sides, with different values. Separate contexts or
different object names are not evidence of isolation.

Deliver test-only code in `toolkit-spring-boot3/src/test`, executable
regressions and a written decision on a later public feature. Use existing
factories and binders, not copies of their implementations. Test adapters
may select or scope inputs; record every divergence from ordinary starter
wiring. If a capability needs production changes, document the blocker
rather than changing public behavior to make the experiment pass.

No published module, new configuration key, annotation attribute, global
`@Primary`, endpoint or metric change. No dynamic tenant discovery,
automatic failover between clusters, data replication, multiple members
per cluster, AOT or native images. Keep the existing single-instance
`client`, `member` and `none` modes and the [0.19.0 runtime matrix](compatibility-matrix.md#hazelcast-version-policy)
unchanged. That matrix does not qualify the prototype on other runtimes.

## Contracts to test

| Concern | Current behavior and risk | Prototype rule |
|---|---|---|
| Selection | The three `HazelcastToolkitAutoConfiguration` classes back off on any instance; downstream beans inject one instance by type. | Use fixed logical IDs `orders` and `catalog`, explicitly select one toolkit default and qualify user injection. Never choose by bean order, parameter name or availability. |
| Configuration | Shared seeds and cluster name take precedence in `HazelcastConnectionSettingsResolver`. `HazelcastClientFactory` runs customizers before assigning the instance name. | Build independent settings per ID. Apply local retry and Near Cache settings, then explicitly shared and ID-specific customizers in deterministic order. Select by ID before client creation. |
| Caching | `HazelcastJCacheManagerFactory` binds a live instance, but Spring's manager conditions are type-wide. | One JCache manager and Spring JCache wrapper per ID. Use an explicit Spring caching default and named selection. Preserve caller ownership independently for instances and managers. |
| Listeners | `HzListenersAutoRegistrar` discovers annotated beans and inspects singletons for proxies. | Give each registrar only its selected beans, including the proxy path. Unqualified toolkit listeners go to the explicit default once. No broadcast. |
| Operations | `HazelcastToolkitDiagnostics.read()` scans context-wide singletons; Near Cache meter IDs contain only `cache` and `kind` tags in addition to the name. | Scope diagnostics to the selected client. In the experiment only, distinguish meters by a bounded logical alias. Never expose seeds, credentials, raw cluster names or generated client names. |

## Work in reviewable commits

### P1. Characterize the ambiguity

**Coordinator, first.** Add `Boot3MultiClusterSelectionTest` using
`ApplicationContextRunner`. Exercise actual starter conditions with zero,
one and two application-supplied instances. Capture which factories back
off and where an unqualified dependency fails or selects a bean by name.
Repeat in reversed registration order and with one bean named
`hazelcastInstance`. A Spring startup error alone is not proof of correct
selection. Keep a passing characterization of the observed baseline.

**Exit:** reproduce a concrete ambiguity or accidental selection before
introducing the test adapter. Record the responsible bean and exception
or selected identity. Revert the fixture if it bypasses starter conditions.

### P2. Build the two-client fixture

**Fixture owner, after P1.** Start two independent single-member clusters
on ephemeral loopback ports. Adapt the setup in
`Boot3ClientResilienceIntegrationTest`. `ExampleTestClusterTest` exercises
two contexts; it does not cover this scenario. Use a single bean factory
with named clients and a test-only selector. Include one full Boot startup
with normal auto-configuration discovery to expose Boot's own cache and
Hazelcast conditions. List any exclusions or replacements explicitly.

- Keep P1 unmodified as a control. The stock `hzListenersAutoRegistrar`
  has no missing-bean guard. In the adapted full Boot test, exclude
  `HazelcastToolkitAutoConfiguration` by class and explicitly wire its
  required collaborators in test configuration. Assert exactly two scoped
  registrars, no stock registrar and no duplicate registrations. Record
  the need for a production backoff condition as a design gap.
- Reject blank, duplicate and unknown IDs, missing or conflicting defaults,
  colliding effective names after `HazelcastClientNameBuilder` normalization,
  and missing target bindings before opening owned connections. Never log
  sentinel secrets on failure. Keep the application name identical.
- Test both choices of default. Check distinct effective seed addresses,
  cluster identities, retry settings and Near Cache filters. Use recording
  customizers to assert order and that only the intended client changes.
- Exercise two owned clients, then one owned and one borrowed. Disable
  inferred Spring destruction of borrowed beans. Reuse an existing manager
  only when its live instance matches. Track ownership at acquisition,
  including resources created before context refresh completes.

**Exit:** verify actual member-side client identities and qualified injection.
No unintended third client or member. Roll back the fixture as one unit if
identity or ownership cannot be established.

### P3. Prove data and event isolation

**Integration owner, after P2; independent of P4.** In
`Boot3MultiClusterIsolationTest`, write distinct sentinels through both
qualified clients to `shared-map` and through both manager pairs to
`shared-cache`. Verify values on the corresponding members, not just
through the writing proxy. Update and evict one side; the peer must
retain its value. Assert manager unwrap identity. Run a proxied Spring
cache method with default and explicit manager selection.

Test one unqualified listener and one qualified to the other client for
both map and ordinary topic events. Include a proxied bean. Record ID,
key or event token and payload per listener. Require positive delivery
on both sides, then a bounded quiet interval with no duplicates or
cross-delivery. Repeat after reconnect. Remove registrations on a live
borrowed client; publish again and require an independent control listener
to receive the event while the removed listener stays silent.

**Hibernate decision:** evaluate one explicitly selected persistence unit
using extended JCache, a fresh session and a positive L2 hit delta. Verify
`hibernate.javax.cache.cache_manager` identity and no peer region activity.
Reuse the assertions from `Boot3JpaL2CacheIntegrationTest`, but start
PostgreSQL alone. Do not inherit `TestcontainersEnvironment`: it also
starts a 5.5.0 Hazelcast member and supplies a different client address.
Run this case with Docker; keep the other isolation probes independent.
The current extended path uses `getIfAvailable()`; minimal JCache does not
choose a manager. Reject ambiguous or conflicting binding. Keep a second
cluster-backed persistence unit and native region factories out of scope.
Require separate explicit units for any future dual-L2 design; do not
infer Hibernate support from a Spring Cache pass.

**Exit:** preserve the first failing assertion per capability. A collision
blocks that capability; remove its experimental wiring independently.

### P4. Prove failure isolation and cleanup

**Resilience owner, after P2.** In `Boot3MultiClusterResilienceTest`,
stop the orders **member**, not its client. Repeat with the roles reversed.
Use the same address for restart. Bound connect, invocation, observation
and teardown independently (start with 10 s, 5 s, 20 s and 10 s) and an
outer 120 s test timeout. Allow retries long enough for recovery. Use
lifecycle signals and bounded polling, not fixed sleeps.

1. Observe the disconnected client still running and its health DOWN.
   Require peer health UP, a fresh uncached write/read and an event while
   the outage is active. With asynchronous reconnect, attempt a bounded
   write of a unique marker through the disconnected route. Require an
   offline failure, not a harness timeout. Read directly from the healthy
   member before and after recovery: the marker must never appear there.
   For this experiment both clients are required: overall readiness is DOWN
   until both recover.
   Give one side an extra listener and vary the visible cache providers in
   a dedicated probe. Reverse registration order. Each diagnostic summary
   must show only its own counts and providers, not the last registrar or
   their union. Reads must not create objects or perform cache I/O.
2. Restart only the lost member. Require the original client to reconnect,
   readiness to recover and one delivery per new token. Assert no stale
   Near Cache hit using a new value; do not assume in-memory data survived.
   Separately close the context during retry and verify no later reconnect.
3. Bind both clients to one `SimpleMeterRegistry`. First demonstrate the
   collision with identical cache names. Require independent hit deltas
   after asymmetric traffic, not just two visible series. With one allowed
   IMap and eight existing Near Cache meters per client, expect 16 series
   for that map. Churn excluded names and reconnect twice without growth.
   Separate registries or synthetic counters cannot qualify this check.
   If the current binder cannot distinguish aliases without production
   changes, record a metrics blocker rather than rewriting the binder in tests.
4. Force failure after the first client starts and again after registrations.
   Unwind in reverse dependency order: listeners, monitors and meters,
   owned managers, then owned clients. Close twice. Compare live client
   and meter inventories with the initial baseline, prove unrelated meters
   survive, and perform real I/O on the borrowed client and manager after
   teardown. Clean up caller-owned fixtures in `finally`; never use
   `shutdownAll()` as proof of ownership.

**Exit:** repeat the outage and cleanup cases three times. Any cross-write,
leak, unbounded wait or recovery by replacement blocks promotion. Keep
the reproducer and revert the failing experimental adapter.

### P5. Decide whether to proceed

**Coordinator and independent reviewer, after P3 and P4.** Record revision,
resolved versions, commands, enabled integrations, first failure and
pass/fail/skip/blocked counts in a C2 decision note linked from the roadmap.
Separate unchanged starter behavior, prototype-only results and required
production changes. Report each capability individually.

- **Go to design** only if all required isolation and lifecycle checks pass
  repeatedly, starter interactions are understood and no baseline regresses.
  Propose a separate minor milestone for API review, migration, configuration
  metadata and staged multi-client tests across supported combinations.
- **No-go** for unsafe behavior or fragile workarounds. Keep single-instance
  support and document the limitation. A missing dependency, skipped case
  or unavailable runner leaves the relevant decision open. A documented
  negative result is a valid investigation outcome, not a feature release.

## Verification and release boundary

Use the [multi-agent plan](multi-agent-plan.md). The coordinator owns
shared fixtures, build changes and Gradle. After P2, at most two workers
own disjoint P3 and P4 tests. Review selection, rollback and concurrency
independently. Use a single read-only monitor for subsequent PR checks.

Run the first command after each slice and repeat with `--rerun-tasks`
for fresh results:

```bash
./gradlew :toolkit-spring-boot3:test --tests '*Boot3MultiCluster*' --rerun-tasks
./gradlew :toolkit-runtime:test :toolkit-spring-common:test :toolkit-metrics-spring:test :toolkit-test:test
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
git diff --check
```

Check JUnit reports for the named cases and require all three Boot starter
suites. Repeat the [nine staged controls](plan-0.19.0.md#execution-and-release-boundary)
on one clean snapshot. Keep the 5.6.0 Spring exclusion scoped to that
matrix. Require compatibility CI and manual integration `all-tests` on
the reviewed PR head. Do not count those controls as multi-client coverage.

Only during implementation start a branch from current main, set
`0.20.0-SNAPSHOT` and append to [unreleased notes](unreleased.md).
Preserve 0.18.0 and 0.19.0 for a combined release unless a standalone
version is explicitly requested; then review its source merge and notes
under the [historical procedure](release-publishing.md#historical-releases).
No signing, release refs, GitHub Release or Central upload in this plan.
