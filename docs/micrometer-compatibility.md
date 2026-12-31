# Micrometer compatibility

The [reviewed inventory](plan-0.25.0.md#reviewed-meter-inventory)
covers 15 raw meter names. An IMap and a JCache target contribute eight
IDs each, and a single Hibernate factory contributes seven. The tests
use separate isolated registries for the two families. Do not expect
23 IDs in a real application with arbitrary regions or other binders.

## Using binders without a starter

When depending directly on `io.github.javaquasar:hazelcast-toolkit-metrics-spring`,
check the application's classpath. In the local 0.54.0-SNAPSHOT POM
and Gradle module metadata, the only direct dependencies are
`hazelcast-toolkit-core` and runtime `slf4j-api`. The
[module build](../toolkit-metrics-spring/build.gradle) uses `compileOnly`
for optional integrations. Provide `micrometer-core` for the binders
and Spring Beans for the Near Cache binders (`DisposableBean`).

| Binder | Constructor inputs | What to provide |
|---|---|---|
| `HazelcastIMapNearCacheMetricsBinder` | Hazelcast instance and map filters | Neither JCache nor `hazelcast-toolkit-runtime` is needed for this call. |
| `HazelcastNearCacheMetricsBinder` | JCache manager and Hazelcast instance | `javax.cache:cache-api` and a `javax.cache.CacheManager`, not just Spring's cache manager. |
| `HibernateL2MetricsBinder` | Entity manager factory and `HzToolkitProperties` | `io.github.javaquasar:hazelcast-toolkit-runtime` at the matching toolkit version supplies the properties type. |

On Java 17, type checking all three calls with and without each of
JCache API and toolkit runtime produced eight successes and four
missing-type errors, as indicated above. Use typed arguments for this
check: replacing missing inputs with literal `null` hid all four errors.
The [standalone consumer](../experiments/direct-binders/README.md)
requires this matrix both with Gradle Module Metadata and with POMs
only. This is Gradle resolution in both cases. It checks the selected
constructors and fails on unexpected compiler diagnostics.

Compilation alone does not establish that the registry receives readings.
Separate provider processes compare meter values with actual hit counts:
IMap without either optional dependency, IMap and JCache together without
toolkit runtime, and Hibernate L2 with toolkit runtime and a JCache store.
This tests one provider stack, not a broader version support policy.
The [manual HTTP controller](actuator-operations.md#when-the-maps-route-is-missing)
has separate prerequisites even for its IMap route.

## Hibernate registration

From 0.48.0-SNAPSHOT a failed `HibernateL2MetricsBinder.bindTo` can
be retried on the same binder and registry. Fix the underlying failure
first. There is no automatic retry. A successful repeat is a no-op;
overlapping attempts on that registry fail fast rather than waiting
inside a Micrometer callback. Different registries remain independent.

Some meters may be visible after a partial failure. On retry the binder
reuses its own meters with the new statistics source and does not remove
application meters. A conflicting meter from another source is an error:
resolve the ID conflict before retrying. Registry filters still apply.
The binder relies on synchronous meter-added callbacks; use a separate
registry for independently owned sources with identical tags.

## IMap without JCache

From 0.34.0-SNAPSHOT, a client application with Micrometer core and
no JCache API can use the same settings, for example:

```properties
hazelcast.toolkit.metrics.enabled=true
hazelcast.toolkit.metrics.near-cache-include[0]=orders
```

Configure the client Near Cache separately. These properties select
what to observe; they do not enable caching. Bind the resulting
`hazelcastNearCacheMetricsBinder` to a registry through Boot's metrics
infrastructure or explicitly through `MeterBinder.bindTo`. A registry
bean is not required for binder creation. Check
`hazelcast.toolkit.near.cache.hits` with `cache=orders` and `kind=imap`
against the client's local statistics after repeated reads.

Without the API the starter uses `HazelcastIMapNearCacheMetricsBinder`.
With the API it still uses the combined binder, which needs a JCache
manager even if the Spring adapter is absent. Excluding the JCache
configuration is not the same as removing the API. Supply your own
manager in that case. An application-provided IMap-only binder or an
override under the standard bean name prevents duplicate registration.
Use explicit filters to limit cardinality. The binder is off by default
and is not created in member mode.

## Two-client meters

In the [Boot 3 experiment](multi-cluster-decision.md#0350-experiment),
the `multiClientNearCacheMetrics` binder adds `client` to `cache` and
`kind`. Bind through Boot Actuator or call `bindTo` on this binder
with one shared registry. One included IMap per client yields 16 IDs,
including two independent hit counters. Exclusions win over includes.
Do not use mutable endpoint details or tenant data as client IDs.

Both public Near Cache binder types also accept a trailing logical ID
after the include and exclude lists. Use 1 to 32 characters matching
`[a-z][a-z0-9-]{0,31}`, for example `orders-eu`. The
[0.53.0 tests](plan-0.53.0.md#meter-compatibility) exercise both
constructors at the length boundary and verify independent readings
with either client registered first. No meter name, tag, query or
default changes in this milestone. Existing constructors keep the
two-tag schema. Do not mix schemas in one registry or reuse an active
ID, even before maps exist. Filters must preserve the three identifying
tags and meter names. Reserve these IDs for the binder. Cleanup skips
already replaced meters and serializes toolkit changes per registry.
Micrometer removes by ID, not atomically by instrument identity: external
code must not concurrently remove and recreate the same ID during cleanup.

## What is protected

- [Client startup](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/metrics/test/ClientMetricsContract.java)
  checks the optional configuration boundary, explicit opt-in, diagnostics
  and binder backoff on each Boot line. A filtered classloader alone cannot
  prove that the JVM can link the starter without Micrometer core. The
  [Maven applications](plan-0.31.0.md#delivery-and-verification) also
  compile and start without the library in fresh processes.
- [L2 startup](plan-0.31.0.md#a1-capture-the-failure-before-changing-production-code)
  uses a separate persistence classpath. Without core, enabling L2 still
  supplies the Hibernate customizer, not a metrics binder. The probe
  checks the minimal JCache property map and application precedence.
  With core, metrics opt-in and an entity manager factory, binder creation
  does not require a registry bean. Collecting meters still needs a registry.
  The [0.33.0 tests](plan-0.33.0.md#b-starter-change-and-compatibility)
  also check the L2 binder with JCache filtered out. Application overrides
  for the binder and the Hibernate customizer are independent. This does
  not enable IMap Near Cache meters without JCache.
- [MeterContract](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/metrics/test/MeterContract.java) compares names, exact tag pairs, ID
  types and instrument interfaces. Tag order and registration order do
  not matter. Ordinary counters cannot substitute for function counters.
  In isolated registries even extra names and duplicate rows fail.
- [Near Cache](../toolkit-metrics-spring/src/test/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/HazelcastNearCacheMetricsBinderTest.java)
  checks both kinds, changing statistics, unavailable handles, filtering,
  discovery, removal and recreation. A registered target without stats
  reads zero. After destruction, owned series disappear; application
  meters, including replacements, survive. Reads must not enumerate or
  create distributed objects. Same-name targets of different kinds are
  tested together in isolation.
- [Hibernate](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/HibernateMetricsTestSupport.java)
  exercises reflection with the loaded Hibernate interfaces, all three
  configured region factory labels, six separate counters, both gauge
  states, repeated binds and a second registry. Label tests do not imply
  provider support. The integration suites use real JCache L2 hits.
- Each starter checks known targets with distinct names in a live
  registry, including meter values against backing statistics. The
  settings for diagnostics, metrics and L2 remain independent. Boot 3
  needs Docker. See [the configuration checks](configuration-compatibility.md)
  for property binding.

## Run locally

Use Java 17, Docker and Python 3.10+ from the repository root. Start
with the four modules below. For a full run, replace the first command
with `HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test`.

```sh
./gradlew :toolkit-metrics-spring:test :toolkit-spring-boot2:test :toolkit-spring-boot3:test :toolkit-spring-boot4:test
python -B scripts/check_meter_tests.py
python -B scripts/test_meter_checks.py
```

[CI](../.github/workflows/hazelcast-compatibility.yml) uses the PR head
for the baseline and staged jobs. The [JUnit check](../scripts/check_meter_tests.py)
requires executed suites and methods, including parameterized scenarios.
An absent, empty, failed or skipped suite is not evidence. Inspect
`build/test-results/test` in each module for details. Use a fresh checkout
or clean stale reports before checking a different revision.

## Artifact evidence

Run the [Java API comparison](java-api-compatibility.md#run-locally)
against the same stage as the consumer grid. In
`build/reports/api-compatibility/report.json`, inspect `metricsClasses`
for both inventories and per-class SHA-256 digests. Only verified binary
JARs are compared. Resources, timestamps and archive ordering do not
count as class changes. This evidence is separate from the normalized
Java findings and the runtime tests.

If any class differs, review the delta and run the same isolated tests
against the two verified versions on separate classpaths before sign-off.
Do not infer compatibility from a successful Java signature check, or
refresh expectations automatically. Report missing evidence as blocked.
The [consumer grid](compatibility-matrix.md) is not nine executions of
these meter assertions.

## Boundaries

No exporter-specific naming, application tags or filters, HTTP response
schema or multi-cluster support is implied. Keep synthetic target names
in diagnostics. [Retry support](#hibernate-registration) does not add
a detach operation for long-lived shared registries.
See the [multi-cluster decision](multi-cluster-decision.md) before
proposing new dimensions or changing ownership.

## 0.25.0 local review

Base `f68c0ff`, Java 17, Docker, one Gradle worker. The resolved module
test runtimes matched the [planning inventory](plan-0.25.0.md#verified-starting-point):
Micrometer 1.12.13 in the metrics module and Boot 2/3, 1.16.0 in Boot 4;
Hibernate 5.6.15.Final, 6.6.33.Final and 7.1.8.Final respectively.

- The full suite reported 468 tests with no failures or skips. The XML
  gate checked 87 of those in 11 suites. An early control showed that
  counting meters alone misses a rename. Default parameterized test
  names also obscured methods in Gradle XML; explicit scenario names
  now distinguish each kind, workload and ownership case.
- The staged Boot 2/3/4 consumers passed 13/21/12 tests per Hazelcast
  version (5.7.0, 5.6.0 with the existing exclusion, 5.5.0). All 138
  passed without retries or skips. Boot 4 JVM, AOT JVM, negative controls
  and image input verification passed. Linux native execution remains
  a separate CI check.
- All six metrics class entries matched the verified 0.17.0 binary.
  No Java API differences or blocking metadata findings. No test fixture
  artifact, helper classes or new application dependencies in the checked
  stage. The manifest SHA-256 stayed
  `09165d1fc8e93f603ce580aa0c7217ef60f0c8257bfb236135cd5df55a554aa1`.
  This is evidence for one local snapshot, not a publication.

## CI confirmation for 0.25.0

[PR #30](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/30)
merged as `ba488ad3d4e6b396fdd03bb2c58f20edbe0aa2f4`. All 20 PR checks
passed on the first attempt for head `693c3b0ac8de02d81442b018825be16ce07ed83d`.
The [compatibility run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51975034426)
passed both reports, all nine consumers and the
[baseline including the Micrometer XML check](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51975034426/job/160698352405).
The [native probe](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51975034426/job/160698732054)
compiled and ran twice. The separate [all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51975055353)
passed at the same head. No release was published. The
[HTTP plan](plan-0.26.0.md) covers a separate compatibility surface.
