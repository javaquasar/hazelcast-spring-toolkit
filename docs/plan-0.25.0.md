# 0.25.0 plan: Micrometer compatibility

**Status: merged in PR #30, CI passed, not released.** Base: main `f68c0ff` after PR #29.
See the [verification procedure and scope](micrometer-compatibility.md).
This covers metric names and tags in the [1.0 criteria](roadmap-to-1.0.md#100--release-criteria).
The [Java API](java-api-compatibility.md) and [configuration](configuration-compatibility.md)
checks cannot catch a broken dashboard query when a meter is renamed.

## Decision

Can an application keep its existing Micrometer queries after a toolkit
upgrade? Check the raw registry contract for Near Cache and Hibernate
statistics. Compare a reviewed inventory with actual binder output and
exercise real auto-configuration on all three Boot lines. Protect meter
ownership during removal and recreation. Do not change the production
binders, public API, defaults, supported versions or dependencies in this
milestone. A behavior change needs separate review and migration guidance.

Keep HTTP schemas separate. A registry ID is not a Prometheus series name
or an Actuator field. Exporter conventions, application meter filters,
common tags, scrape formats and performance targets are not part of this
contract. No new cluster, instance, entity or tenant tags. The known
[same-name collision across two clients](multi-cluster-decision.md#conditions-to-reopen)
is still a blocker for multi-cluster support.

## Verified starting point

The [registry](release-registry.md) identifies 0.17.0 as the latest
confirmed publication. During planning, the published metrics JAR matched
its [SHA-256 pin](../gradle/api-baseline.json) and the staged 0.24.0-SNAPSHOT
metrics JAR matched the [reviewed manifest](configuration-compatibility.md#0240-local-review).
Both contained the same six class entries with identical bytes. That
check does not verify runtime behavior, dependency versions or 0.25.0.
Recheck the baseline before implementing; do not compare whole ZIP bytes.

Resolved Java 17 test runtime inputs at planning time:

| Suite | Micrometer core | Hibernate core |
|---|---|---|
| toolkit-metrics-spring | 1.12.13 | Not needed by the current Near Cache tests |
| Boot 2.7.18 | 1.12.13 | 5.6.15.Final |
| Boot 3.5.7 | 1.12.13 | 6.6.33.Final |
| Boot 4.0.0 | 1.16.0 | 7.1.8.Final |

These are module tests, not the classpaths of published consumers.
Keep these runtime controls separate from the nine staged consumer jobs.

## Reviewed meter inventory

The following suffixes join their prefix with one dot. Check case and
spelling literally. Use the interface as well as the Micrometer ID type:
a regular counter and a function counter both have type `COUNTER`.

| Prefix | Suffixes | Interface | Exact toolkit tags |
|---|---|---|---|
| `hazelcast.toolkit.near.cache` | `enabled`, `owned.entries`, `owned.entry.memory.bytes` | Gauge | `cache`, `kind` |
| `hazelcast.toolkit.near.cache` | `hits`, `misses`, `invalidations`, `evictions`, `expirations` | FunctionCounter | `cache`, `kind` |
| `hazelcast.toolkit.hibernate.l2` | `hit.count`, `miss.count`, `put.count` | FunctionCounter | `regionFactory` |
| `hazelcast.toolkit.hibernate.query.cache` | `hit.count`, `miss.count`, `put.count` | FunctionCounter | `regionFactory` |
| `hazelcast.toolkit.hibernate` | `statistics.enabled` | Gauge | `regionFactory` |

- [Near Cache](../toolkit-metrics-spring/src/main/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/HazelcastNearCacheMetricsBinder.java):
  `cache` is the logical object name, not a prefixed wire name. The exact
  `kind` values are `imap` and `jcache`. One controlled map and one cache
  produce 16 IDs for eight names. A registered target can have no stats;
  then all reads, including `enabled`, return zero. Destruction removes
  owned meters, which is different from returning zero.
- [Hibernate](../toolkit-metrics-spring/src/main/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/HibernateL2MetricsBinder.java):
  `regionFactory` comes from the configured enum name, not the provider
  class. Expect seven IDs for one factory setting; the gauge represents
  whether statistics are enabled, not whether the binder exists.
- In an isolated fixture with both families, expect 15 distinct names
  and 23 IDs. Do not assert 23 against an application registry with
  extra Hibernate regions, caches, framework or user meters.

## Work slices

### 1. Demonstrate a silent break

Start with the [existing binder test](../toolkit-metrics-spring/src/test/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/HazelcastNearCacheMetricsBinderTest.java).
Its count check and selected reads do not protect every suffix. In a
temporary copy of a captured inventory rename only
`owned.entry.memory.bytes`. Show the count still passes while the new
assertion identifies both missing and unexpected IDs. Do not edit the
real binder, staged artifacts, or shared golden data for this control.

Add independent negative cases for a missing counter, extra tag, renamed
tag, inverted kind, changed factory value, duplicate row, gauge/counter
swap, ordinary counter replacing a function counter, and swapped hit/miss
readers with unchanged IDs. Reordering tags or registration must pass.

### 2. Check registration and values

Use one reviewed test-only inventory, independent of production constants.
Share the assertion code via a test source directory or existing internal
fixtures. Prefer a small typed Java fixture to an external parser. Do not
put Micrometer on an application classpath to share tests. If using
[common test fixtures](../toolkit-spring-common/build.gradle), use
`testFixturesCompileOnly` for Micrometer and verify no fixture publication
or project dependency cycle. Keep JPA namespace-specific setup in starters.

- Capture sorted rows of (name, sorted tag pairs, ID type, interface) from
  a dedicated unfiltered SimpleMeterRegistry. Compare lists, not sets
  that hide duplicates. Capture all registrations in isolated tests so
  an unexpected prefix or tag cannot be discarded by the selection.
  Use only synthetic object names. No real cache names, hostnames,
  values, environment or connection details in fixture output.
- Extend existing map and JCache doubles with distinct nonzero values
  per statistic. Read all eight meters for each kind, change the backing
  values and read again. Require the exact memory cost in bytes, counts
  and boolean gauges. Cover missing stats, closed cache and an unavailable
  proxy. Keep the existing 100/1,000-map and one/two-registry controls:
  no new distributed-object enumeration on reads, no map creation.
- Check listener-before-scan discovery, duplicate creation, filter
  exclusion precedence, late destroy, rebind, destroy/recreate and
  shutdown. Verify both registries independently. Application meters
  must survive cleanup, including replacement meters with the same ID.
- For Hibernate, use a public statistics test double with different
  counts for each of the six getters and both gauge states. Exercise
  the actual reflective unwrap path on a classpath containing Hibernate;
  do not rely on the metrics module alone for JPA or toolkit runtime.
  Check each region factory label in isolation, repeated binds and a
  second registry. A synthetic label test does not certify a provider.
  Do not assume Hibernate implements Near Cache teardown. Record binder
  retention and retry after failed unwrap as separate lifecycle questions.

### 3. Verify starters and provenance

Extend the three `Boot*MetricsIntegrationTest` suites rather than
starting a second application per assertion. In controlled contexts
compare all seven Hibernate IDs and both eight-ID Near Cache families
for known test targets. Use bounded waits for asynchronous registration.
Check representative live values against the underlying statistics
without relying on exact totals from a busy cluster. Do not discard an
unexpected tag by querying only the expected tag subset.

Keep the existing `*AutoConfigurationConditionTest` controls for opt-in,
optional classes, user overrides and client vs member mode. Verify the
Near Cache binder is client-specific, and Hibernate metrics require L2
and metrics opt-in independently of Near Cache. Distinguish metric
registration from enabling a diagnostic HTTP controller.

For provenance, compare exactly the metrics-module class inventory and
class hashes in pinned and staged JARs using the existing
[verified inputs](../scripts/api_inputs.py). Record the baseline version,
manifest digest and actual test classpaths. Class equality is supporting
evidence, not a mandatory byte-for-byte compatibility rule. If classes
differ, run the same isolated contract fixture against each version on
separate verified classpaths with matching toolkit siblings before
claiming equivalent behavior. Never load both versions together. If
that comparison cannot be made, report it as blocked. Do not claim a
published runtime test from a source comparison.

### 4. Merge gates and handoff

The [compatibility workflow](../.github/workflows/hazelcast-compatibility.yml)
now runs starter tests and `:toolkit-metrics-spring:test` in its
baseline job. Cover any new fixture paths. Require actual execution of the contract suites,
including the Docker-backed Boot 3 integration. Check JUnit XML for
missing, failed or skipped cases; archive evidence on failure. Keep the
manual [all-tests](../.github/workflows/integration-tests.yml), API and
configuration checks, AOT probe and all nine consumers independent.
Do not count the grid as nine metric contract runs.

Java 17, Docker available, from the repository root during implementation:

```sh
./gradlew :toolkit-metrics-spring:test
for boot in 2 3 4; do
  ./gradlew ":toolkit-spring-boot${boot}:dependencies" --configuration testRuntimeClasspath
  ./gradlew ":toolkit-spring-boot${boot}:test" --tests '*Metrics*Test' --tests '*AutoConfigurationConditionTest'
done
python -B scripts/check_meter_tests.py
./gradlew clean stageCompatibility
./gradlew apiCompatibilityFixtures metadataFixtures apiCompatibilityReport metadataReport
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
git diff --check
```

Reuse the stage for the [consumer grid](plan-0.19.0.md#execution-and-release-boundary)
and [AOT checks](../experiments/boot4-aot/README.md). Document actual
counts, skips, reruns, classpath versions and findings. Stop on drift,
missing evidence, an unexplained new series or changed ownership. Do not
refresh expectations automatically. Review any addition for cardinality
and any rename or removal for dashboard migration before proceeding.

## Delegation and next boundary

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator owns
the inventory, shared assertions, Gradle and CI, baseline verification
and final evidence. After the fixture API is agreed, use two
`gpt-6.2-sol` workers at medium effort: one owns Near Cache module tests,
the other the Hibernate controls and three starter suites. One writer
per file, one coordinator Gradle run at a time. Use `gpt-6.3-astra` at
high effort to review false passes, meter ownership and optional
dependencies. A read-only `gpt-6.2-sol` monitor at low effort tracks the
later PR and manual workflow at the exact head SHA.

Propose a separate HTTP milestone next: characterize the passive
`/actuator/hazelcastToolkit` summary and health detail visibility over
real HTTP on all three Boot lines. Treat the active Near Cache probe
and legacy MVC controller separately: entity loading, eviction or
map lookup are not read-only diagnostics. Do not expand exposure here.

The implementation uses `0.25.0-SNAPSHOT` and [unreleased notes](unreleased.md).
Follow the [hybrid strategy](release-publishing.md#hybrid-release-strategy).
No tag, release branch, registry entry, signing or publication.
