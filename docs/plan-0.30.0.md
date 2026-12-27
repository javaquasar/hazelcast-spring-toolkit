# 0.30.0 plan: client startup without Micrometer core

**Status: merged in PR #35, not released.** See the
[local review](upgrade-guide.md#0300-local-review) and
[CI results](upgrade-guide.md#ci-confirmation-for-0300).
Base: [PR #34](upgrade-guide.md#ci-confirmation-for-0290),
`105b8e004f7dba1dfed597cb93027b08a3219fdd`.
This [milestone](roadmap-to-1.0.md#0300--optional-micrometer-core)
does not authorize a release.

## Reproduction on 0.29.0

A client that does not publish Near Cache metrics should not have to add
`io.micrometer:micrometer-core` just to start. The
[existing Maven applications](upgrade-guide.md#0290-local-review) all
passed with core present. A missing registry bean is not a missing library.

The planning experiment removed only the direct `micrometer-core`
dependency from a temporary copy of the 0.29.0 consumer POM.
Build each Boot profile with Maven 3.9.11, Java 17 and a fresh private
repository. Use the same 350-file local stage as the 0.29.0 review,
manifest SHA-256 `d3a86c017be4113c127ae9090fad9d704397a9661f1f661e306061e119876084`.
Verify the graph, then run [StarterProbe](../experiments/maven-consumer/src/main/java/smoke/StarterProbe.java)
in normal mode in three fresh JVMs per profile. Vary only the system
property `hazelcast.toolkit.metrics.enabled`. Leave client mode at its
default, JCache API 1.1.1 present, toolkit JCache configuration excluded,
Hibernate L2 off, Hazelcast and hazelcast-spring at 5.7.0. Use the supplied
instance. This checks startup, not a live client connection.

| Boot | Other Micrometer artifacts retained | Unset | False | True |
|---|---|---|---|---|
| 2.7.18 | None | Failed | Failed | Failed |
| 3.5.7 | observation and commons 1.15.5 | Failed | Failed | Failed |
| 4.0.0 | observation and commons 1.16.0 | Started | Started | Started |

All three builds compiled. Each of the six failures was a Spring
introspection error on `HazelcastToolkitAutoConfiguration$ClientNearCacheMetricsConfiguration`
with `NoClassDefFoundError` and a missing
`io.micrometer.core.instrument.binder.MeterBinder`. Boot 4 returned the
expected startup marker each time. The old probe did not assert binder
absence; that is a new acceptance criterion. Do not remove observation
or commons to manufacture a missing-core test.

## 1. Establish the regression first

Extend the [Maven fixture](../experiments/maven-consumer/verify.py)
before touching the starters. Keep the existing Boot profiles. Put the
explicit core dependency behind a separate `with-micrometer` profile;
activate it explicitly alongside the Boot profile in the current lane.
The second lane selects only the Boot profile. Compile both POM variants
independently, without exclusions or deleting JARs from a resolved graph.

- Start with an empty private cache per Boot line. Build no-core first.
  A second build may reuse that cache only within the same profile pair.
  Keep separate working directories, target outputs and Java processes.
  Recheck every toolkit JAR and POM against the same manifest in both lanes.
- In [graph.py](../experiments/maven-consumer/graph.py), require core at
  the reviewed BOM version in the positive lane (1.9.17, 1.15.5, 1.16.0).
  In the negative lane reject direct or transitive core and copies of
  `MeterRegistry.class` or `MeterBinder.class` in compile or runtime JARs,
  including multi-release entries. Require the JCache API in both lanes.
- In the no-core JVM, check both types by name with initialization off.
  Only `ClassNotFoundException` proves absence. A linkage error is a failure.
  Do not import a binder type into the probe. Assert a bound cluster name,
  client mode, the expected metrics property, the supplied instance and a
  starter-owned factory. Reject a bean named `hazelcastNearCacheMetricsBinder`.
  Preserve the existing origin checks. Correlate results to a fresh nonce,
  Boot line, dependency variant and setting.
- Require the table above on unchanged starter code before the fix. Keep
  a record of the specific failures; compilation errors, a missing cache
  API, a disabled starter, HTTP failures and timeouts are not reproductions.
  Never accept the old exception in the candidate's passing CI path.

## 2. Change only the optional configuration

In the [Boot 2](../toolkit-spring-boot2/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot2/config/HazelcastToolkitAutoConfiguration.java)
and [Boot 3](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/HazelcastToolkitAutoConfiguration.java)
starters, move the existing `@ConditionalOnClass` check for
`HazelcastNearCacheMetricsBinder`, `MeterRegistry` and `CacheManager` from
the factory method to the nested client metrics configuration. Use
[Boot 4](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/HazelcastToolkitAutoConfiguration.java)
as the control. The condition must exclude the configuration before
Spring resolves its method signatures. Do not guard the whole starter.

Keep the default/client mode condition, explicit metrics opt-in and
missing-bean backoff. When core is missing, even explicit opt-in should
leave the binder absent and let the client start, as in Boot 4. Document
that a successful startup does not mean metrics are being collected.
With core and a cache manager available, the binder must not require
a registry bean at creation time.

Do not change dependency scopes, starter registrations, property defaults,
meter names, tags, diagnostic endpoints, logging or public methods.
Hibernate L2 has separate public binder factories; investigate optional
linkage there separately with L2 enabled. A client startup check with L2
off does not establish that Hibernate works without core.

## 3. Preserve working integrations

- Extend `Boot{2,3,4}AutoConfigurationConditionTest` where coverage is
  missing. Exercise explicit client and default mode, opt-in and opt-out,
  a user-supplied binder, member mode and independent diagnostics. Use
  a filtered classloader as a fast condition check only. It cannot replace
  a fresh JVM missing the library.
- Retain `metricsBindersDoNotRequireMeterRegistryAtBeanCreationTime`,
  `memberModeDoesNotCreateClientNearCacheMetricsBinder`, the live meter
  checks and [dashboard contract](micrometer-compatibility.md). Require
  new critical test names in [the suite verifier](../scripts/check_meter_tests.py)
  and its tests. Do not rely on a passing aggregate test count.
- Test the verifier with an unexpected transitive core, an embedded class,
  a missing positive dependency, a wrong property, duplicate or omitted
  variants, swapped markers and stale reports. Require the precise reason
  for rejection. Keep the existing disabled auto-configuration and
  suppressed logging controls.

## 4. Verification and delivery

During implementation only, set `0.30.0-SNAPSHOT`. Use the existing
[compatibility job](../.github/workflows/hazelcast-compatibility.yml)
and its stage input. Keep the three per-Boot JSON files. Include two
named variants in each, with verified coordinates, hashes, phase, settings,
results and timings. Keep logging checks on the with-core lane only.
Reject a partial or mixed run. Measure the extra time against the existing
25-minute job limit before changing concurrency or timeouts.

The [runner](../experiments/maven-consumer/verify.py) writes
`build/maven-consumer/boot{2,3,4}.json`. Each file contains
`variants.no-core` (three startup settings) and `variants.with-core`
(original startup, logging and controls). The verifier checks the saved
reports against the in-memory results and rejects duplicate keys.

Run from the repository root with
Java 17, Maven 3.9.11, Python 3.11+ and Docker:

```bash
set -euo pipefail
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
[[ "$version" == 0.30.0-SNAPSHOT ]]
python -B -m unittest discover -s experiments/maven-consumer -p 'test_*.py'
python -B scripts/test_meter_checks.py
./gradlew clean stageCompatibility
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
python -B experiments/maven-consumer/verify.py \
  --repo "$PWD/build/development-repo" --manifest "$PWD/build/consumer-manifest.json" \
  --digest "$digest" --version "$version" --revision "$(git rev-parse HEAD)"
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
python -B scripts/check_meter_tests.py
./gradlew apiCompatibilityFixtures metadataFixtures apiCompatibilityReport metadataReport \
  "-PexpectedManifestDigest=$digest"
git diff --check
```

Acceptance requires six Maven builds, nine successful no-core startups
with no Near Cache binder, and all three existing with-core applications
and controls. Run the [remaining compatibility gates](plan-0.29.0.md#4-verification-and-ci)
on the same candidate: nine Gradle combinations, HTTP and meter suites,
frozen upgrades, logging comparisons, Boot 4 AOT and Linux native.
Check all PR workflows and the separate `all-tests` run on the same head.
Report missing, skipped or retried cases separately. Block on any
unexplained dependency, API, configuration or meter change.

Update the [README](../README.md), [upgrade guide](upgrade-guide.md),
[compatibility matrix](compatibility-matrix.md) and [unreleased notes](unreleased.md)
with the verified limits. Keep the 0.29.0 findings and its workaround
for affected snapshots. Do not claim support for missing JCache API,
other classpath combinations, or a Central release.

## Ownership

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator owns
the version, POM, runner, report schema, CI and all build runs. Assign
two `gpt-6.2-sol` medium workers disjoint changes: no-core graph and
JVM checks with their tests; starter condition tests and the two nested
guards. Hold production edits until the coordinator captures the red
baseline. Use `gpt-6.3-astra` high for independent review of class loading,
positive controls and report integrity. A read-only `gpt-6.2-sol` low
monitor follows a later PR by SHA. No tags, release registry changes,
signing or publication.
