# 0.54.0 plan: optional diagnostics and direct metrics

**Status: merged without release. Stage C remains open.** The maintainer
[approved all four items](roadmap-to-1.0.md#0540--optional-diagnostics-and-direct-metrics)
within Stage C. Base: main `0fc1be7128552a75f90e31635d0d43fa4b4b8921`
after [PR #58](plan-0.53.0.md#merge-and-ci). The working baseline was
`0.53.0-SNAPSHOT`. This milestone used `0.54.0-SNAPSHOT`. See the
[unreleased notes](unreleased.md). Do not advertise a published version.

## Consumer contract

A service using Hazelcast maps can opt into manual HTTP diagnostics
without a JCache manager. The opt-in must not prevent startup by itself.
It must not expose a new route either. When the application or starter
provides a suitable manager, the existing route must still list maps.
The separate Micrometer opt-in must retain its own prerequisites.

### Evidence on the planning base

Earlier local probes used Java 17, Hazelcast 5.7.0, a supplied member,
a seeded IMap and normal Boot auto-configuration. See the
[observed HTTP behavior](actuator-operations.md#when-the-maps-route-is-missing).
There were 18 servlet startup attempts, not 18 successful HTTP calls:
two contexts failed before a request. The supplied manager was a test
double; the starter-created manager used the real provider. These were
exploratory runs, not permanent CI coverage.

| Diagnostics | JCache setup | Boot 2.7.18 / 3.5.7 before | Boot 4.0.0 before | Required on all three |
|---|---|---|---|---|
| Off | API absent | 404 | 404 | 404 |
| On | API absent | 404 | 404 | 404 |
| Off | API present, JCache auto-configuration excluded, no manager | 404 | 404 | 404 |
| On | Same exclusion and no manager | Startup failure | 404 | 404 |
| On | Same exclusion, application manager | 200 | 200 | 200 |
| On | Starter creates the manager | 200 | 200 | 200 |

The probe used `GET /hz-toolkit/hz/maps`, without application security
filters. A 404 means a running application with no toolkit mapping.
A 200 must include the seeded name. It does not certify JCache statistics.
The expected migration impact is narrow: Boot 2/3 applications relying
on a startup exception to spot a missing manager must instead check
the controller or route. Document this in the [upgrade guide](upgrade-guide.md).
No property changes for working installations.

## P1: Controller registration

Start with the failing row above on Boot 2 and 3. Run Boot 4 as the
control. Verify the root cause is a missing `javax.cache.CacheManager`
for the controller, not an unrelated failure. Use diagnostics only:
leave Near Cache metrics and Hibernate L2 off.

- In Boot 2 and 3 move **managed registration** out of
  `HazelcastToolkitAutoConfiguration`. Follow the
  [Boot 4 companion](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/HazelcastDiagnosticsAutoConfiguration.java).
  Order the companion after both toolkit and JCache configurations.
  Register it in Boot 2's `META-INF/spring.factories` and Boot 3's
  `AutoConfiguration.imports`. Keep Boot 4 as the reference.
- Require the controller and JCache classes, a `HazelcastInstance` and
  a JCache manager bean, plus explicit
  `hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true`.
  Preserve the name `hzToolkitMetricsController`, back off for an
  application controller of the same type under any name and never
  create a manager just to expose diagnostics.
- Retain the public Boot 2/3 method
  `hzToolkitMetricsController(CacheManager, HazelcastInstance)` and
  its return type for direct calls, without a second bean definition.
  Check the descriptor and invocation with `MethodHandles.publicLookup()`.
  Review the registration annotation change separately from binary linkage.
  Explicit imports of just the original class can lose registration;
  test this path and document how to register the factory result explicitly.
  The companion is internal, not an importable public extension point.
- Preserve exclusions of the original Boot 2/3 entry through the existing
  `NotExcluded` pattern. Test property and annotation exclusions even
  with both prerequisite beans supplied. Excluding only JCache must
  still allow a supplied manager. Keep Boot 3's `@SingleClient` guard
  and rejection of the diagnostic option in multi-client mode.

**Avoid the tempting one-line fix.** On Boot 2 and 3, registration of
the original factory preceded the starter's `jCacheManager` definition.
An early `@ConditionalOnBean` can miss it. Conversely, splitting out a
manager-free maps controller could expose names where the route was
absent. Neither change meets the accepted contract.

## P1: Regression coverage

Use [ClientMetricsContract](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/metrics/test/ClientMetricsContract.java),
[OptionalCacheMetricsTestSupport](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/OptionalCacheMetricsTestSupport.java)
and the three starters' condition and registration suites. Update explicit
configuration lists without replacing discovery tests.

- Assert startup and zero controllers with a missing manager, only a
  Spring cache manager, or no instance when both instance creation and
  JCache configuration are disabled. Check default-off with both beans
  present. Check exactly one controller with either manager source,
  user controller identity, and operation without Micrometer core.
- Retain the existing failure when the **combined Near Cache binder**
  is explicitly enabled, the API is present and the manager is missing.
  No fallback to IMap-only binding in that case.
- Add a dedicated servlet fixture under [http-contract](../gradle/http-contract.gradle).
  The existing passive fixture excludes JCache and can supply two managers.
  Do not weaken its passivity checks or use it to prove provider startup.
  Run all six rows on each Boot line. Use a fresh cluster name, loopback
  and ephemeral ports, one member and a seeded map. Close the context,
  manager and member according to ownership, also after a failed start.
- For absent API rows use an isolated test JVM without `cache-api` or
  typed JCache references in its fixture. Assert class absence. Boot 3
  needs an explicit exclusion. Check status and JSON content, not only
  that Spring started. Run the new cases under `check` and Compatibility;
  keep manual diagnostics distinct from the 105 passive HTTP controls.
- Extend [named HTTP verification](../scripts/check_http_tests.py) and
  [negative fixtures](../scripts/test_http_checks.py) for the actual
  suite, task and starter of each row. Reject missing, substituted,
  duplicate or skipped cases. Preserve the existing startup, concurrency
  and meter checks and update workflow path filters for new files.

## P2: Direct metrics dependencies

A caller using the metrics artifact without a starter must know which
types it needs. Keep [the documented inputs](micrometer-compatibility.md#using-binders-without-a-starter)
explicit. Do not solve a missing type by adding transitive dependencies.

Planning rechecked the local 0.53.0 manifest from
[the prior stage](plan-0.53.0.md#local-verification). In the metrics POM
the only direct edges were toolkit core (compile) and SLF4J API (runtime).
The Gradle API variant had core; the runtime variant had both. Of the
three starters only Boot 3 declared JCache API at runtime. The resolved
HTTP test classpaths all contained JCache 1.1.1 and Hazelcast 5.7.0;
they cannot prove optionality. Do not confuse these with the direct
consumer graph.

**Permanent check.** Use a separate non-starter probe alongside
[the Maven harness](../experiments/maven-consumer/graph.py) and the
[upgrade harness](../experiments/upgrade/build.gradle). Reuse manifest
verification and the [typed caller checks](../experiments/upgrade/callers.py)
where practical. Keep existing starter counts and the frozen 0.17.0
upgrade fixtures independent. Compare the candidate POM and Gradle
module variants with the direct edges above. Verify actual resolved
compile and runtime graphs and loaded toolkit origins, not only declared
scopes. Use a single pinned Java 17 stack, no starter, project output or
test fixtures on consumer classpaths.

Compile each typed call separately with Hazelcast, Spring Beans and
Micrometer held fixed. Toggle the JCache API and toolkit runtime
independently. The planning probe found the following results; make
them required for both resolution paths.

| Constructor | Neither | JCache only | Runtime only | Both |
|---|---|---|---|---|
| `HazelcastIMapNearCacheMetricsBinder` | Pass | Pass | Pass | Pass |
| `HazelcastNearCacheMetricsBinder` | Missing manager type | Pass | Missing manager type | Pass |
| `HibernateL2MetricsBinder` | Missing properties type | Missing properties type | Pass | Pass |

Expect eight passing calls and four specific negative controls per
path. Confirm the missing type is `javax.cache.CacheManager` or
`HzToolkitProperties`, respectively. A failed dependency download,
an unrelated compiler error or a literal `null` argument is not proof.
Add a negative fixture for an accidentally included optional JAR.

Keep provider tests separate from the constructor matrix. In fresh
processes check a real reading against provider statistics for the
IMap-only binder without JCache or runtime, the combined binder with
JCache but no toolkit runtime, and Hibernate with toolkit runtime and
a statistics-enabled factory. Verify meter names and tags, release
listeners and close resources. Existing starter tests remain controls;
a successful constructor does not prove a meter was bound. Exercise
one pinned provider stack, not a new support matrix.

## P2: Adapter audit

The [review after PR #58](library-audit.md#stage-c-adapter-review-after-pr-58)
records repeated client and member mappings and the 275 focused baseline
tests. Retain the findings and update the observed diagnostic difference
after verification. Preserve customizer order, managed serializer lookup,
member ownership, Boot 2 YAML handling, Boot 3 multi-client isolation,
Boot 4 indexed listeners and the no-JCache entry points. Do not extract
a common superclass, change public overloads or merge starter modules.
Record any further drift as evidence for review, not additional scope.

## Delivery and verification

1. **Regression and registration.** Capture the two old startup failures
   and positive manager controls first. Implement the companions and
   direct-call, registration and exclusion checks together.
2. **HTTP and CI.** Add the isolated servlet cases, negative report
   fixtures and workflow checks. Verify the manager supplied by the
   starter through real discovery, not just an explicit import.
3. **Standalone consumers and documentation.** Add staged graph,
   compilation and meter evidence. Update the operator, upgrade,
   dependency and audit notes. Distinguish the old observed failure
   from the new behavior. Keep examples and defaults unchanged.

The main cost is isolated JVM and provider startup. Reuse the existing
Compatibility stage, not a second publication or workflow. Require
reports tied to the same candidate SHA, version, stage digest and run.
An independent reviewer must check exclusions, public factory linkage
and inadvertent exposure before merge.

Verification commands (Bash, Java 17, disposable checkout with Docker).

```bash
set -euo pipefail
for b in 2 3 4; do
  ./gradlew ":toolkit-spring-boot$b:test" \
    --tests '*AutoConfigurationConditionTest' \
    --tests '*AutoConfigurationRegistrationTest' \
    --tests '*OptionalCacheMetricsTest'
done
./gradlew :toolkit-spring-boot{2,3,4}:httpTest --no-build-cache
python3 -B scripts/test_http_checks.py
python3 -B scripts/check_http_tests.py
export HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0
./gradlew clean build --no-build-cache
python3 -B scripts/check_operational_tests.py
python3 -B scripts/check_meter_tests.py
./gradlew stageCompatibility -PreleaseVersion=0.54.0-SNAPSHOT
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew apiCompatibilityFixtures apiCompatibilityReview metadataFixtures metadataReport \
  "-PexpectedManifestDigest=$digest"
run=$(date +%s)-$$
for mode in module pom; do
  ./gradlew -p experiments/direct-binders checkDirectBinders --no-build-cache \
    "-PtoolkitStagingRepo=$PWD/build/development-repo" "-PdirectMetadata=$mode" \
    "-PexpectedManifestDigest=$digest" "-PdirectVerificationRun=$run" \
    -PreleaseVersion=0.54.0-SNAPSHOT -PapiPython=python3
done
python3 -B experiments/direct-binders/probe.py --check "$(git rev-parse HEAD)" 0.54.0-SNAPSHOT "$digest" "$run"
python3 -B experiments/maven-consumer/verify.py \
  --repo build/development-repo --manifest build/consumer-manifest.json \
  --digest "$digest" --version 0.54.0-SNAPSHOT --revision "$(git rev-parse HEAD)"
git diff --check
```

Check the [Compatibility workflow](../.github/workflows/hazelcast-compatibility.yml)
against the same stage: three examples across Hazelcast 5.5.0, 5.6.0
and 5.7.0, Maven starter variants, direct binders, upgrade pairs,
logging modes, Java API and metadata. No unexplained differences,
skipped Docker cases or stale reports. On a requested PR, a separate
read-only monitor checks automatic Compatibility and Integration Tests
at its head, including four tracing reports, Docker proof, 22 JMH smoke
cases, AOT and both native builds and comparison. Do not dispatch a
duplicate run.

**Planning roles.** The coordinator verified the base, resolved graphs,
staged metadata and shared scope. An independent API reviewer
(`gpt-6.3-astra`, high) assessed registration and exclusions. A test
designer (`gpt-6.2-sol`, medium) assessed direct consumer isolation.
Both reviews were read-only. For implementation, separate HTTP fixtures
and direct-consumer probes between two writers; the coordinator owns
starter wiring, shared build files, workflows and final verification.
Token usage unknown. The exploratory results are not 0.54.0 test results.

## Local verification

These are Java 17 working-tree results based on `0fc1be7`, not hosted CI
or publication evidence. Separate workers implemented the diagnostic
servlet cases and the [standalone consumers](../experiments/direct-binders/README.md).
An independent reviewer inspected the registration conditions, exclusions,
public factory and servlet isolation. The coordinator integrated both
paths and ran the build and consumer checks. Token usage unknown.

Before the fix, the focused missing-manager cases failed on Boot 2 and
3 with `NoSuchBeanDefinitionException` for `javax.cache.CacheManager`.
Boot 4 already backed off. On the candidate, all 105 passive and 18
manual HTTP cases passed. Each Boot line returned the six expected
responses in the table above. The API-absent JVMs verified both class
absence and the presence of the starter's properties bean.

The full build with forced execution and no build cache passed 1,195
tests without skips, including those 123 HTTP cases. The meter and
operational checks passed, including the isolated Boot 3 single-client
guard with both input beans. All 19 Docker cases in eight Boot 3 suites
ran. The separate test kit confirmed mapped-address routing on
`hazelcast/hazelcast:5.7.0`. All 22 report-checker tests and four
standalone proof controls passed.

The isolated stage contained 350 files. All ten production JARs matched
the corresponding full-build JARs entry by entry. Manifest SHA-256:
`fec42843a043799dcbd739addb3686aae338fd4527a5e38ec1d6d8619aae4c20`. The nine Gradle
cells passed with no skips: 52/60/49 cases on Boot 2/3/4 respectively
for each Hazelcast line (483 total). The unbounded Near Cache still
reported `NOT_CONVERGED` in every cell. Strict and TTL checks passed;
see the [read freshness guidance](upgrade-guide.md#0500-read-freshness).
The Maven CLI harness verified 29 starter variants and 135 launches
(9/11/9 variants and 41/53/41 launches by Boot line) against this same
manifest. These launches are separate from the direct Gradle POM check.

Both standalone Gradle paths passed on this stage: each selected the
eight expected constructors and rejected four calls for exactly the
missing type. Meter and provider hit counts increased together from
zero to four for IMap alone and for each combined target, and from
zero to one for Hibernate L2. The two reports matched the same stage
and verification run, with distinct provider run IDs.

All three upgrade pairs from 0.17.0 passed, including unchanged and
rebuilt callers, negative controls and the Boot 3 scanner case. Both
logging resolution paths passed their expected outcomes, including the
known [Boot 2 fluent API incompatibility](upgrade-guide.md#boot-2-logging).
These checks do not imply that arbitrary SLF4J 2 callers work on 1.7.

The API gate initially rejected the two unreviewed changes to Spring
annotations. The [register](../gradle/api-review.json) now records both
as framework wiring with [manual import guidance](upgrade-guide.md#manual-diagnostics-in-0540).
All 19 review tests passed. The repeat offline comparison reproduced
both normalized reports on Windows:

- Java API: 79 reviewed findings across ten modules against 0.17.0,
  no reported binary or source breaks. SHA-256:
  `88acc1527ec7daedf0f1049474acaa5b81c0714cbec9a95fa54403620fa1ca76`.
- Spring metadata: unchanged from [0.52.0](plan-0.52.0.md#local-verification),
  37 advisory findings. SHA-256:
  `c7bd4881318182dfce97c4cb99b7f536221295ae75050d740c553d4299921b13`.

## Merge and CI

[PR #59](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/59)
merged into main as `55c80c5f0a4ffb9c9bb4c6ace83f13c3ab3e65a6`.
Its tree matched the reviewed head `56a0fe54d277c4dedeb68de0a681f541604b66da`.
All 32 checks passed on the first attempt. The read-only GitHub monitor
(`gpt-6.2-sol`, low) checked both automatic workflows.

[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52975884359)
passed all 25 jobs, including the nine Gradle cells, Maven consumers,
three upgrade pairs, AOT, both native builds, their comparison and the
22-case JMH smoke. Its three tracing reports and the separate
[Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52975884184)
report each recorded ten passes. Both workflows confirmed Docker routing.

The coordinator verified all 123 HTTP results and both direct binder
reports. The module and POM runs selected distinct metadata variants
and reproduced the local provider readings. Both used the same CI
manifest, SHA-256 `c926d710fefaa49289b7dd21be6ec0cac027823f7d147c62a1877cddd1998486`.
The initial and repeated Java API and Spring metadata findings matched
the local JSON content. No tag or publication followed the merge.

**Stage C remained open at merge.** The subsequent
[support decision](roadmap-to-1.0.md#approved-compatibility-policy)
is separate from this milestone. No Stage D work, tag or publication
was authorized by the merge.
