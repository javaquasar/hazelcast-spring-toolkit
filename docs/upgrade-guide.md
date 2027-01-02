# Hazelcast Toolkit upgrades

## Direct upgrade and cold rollback

Use the [published 0.55.0 baseline](release-registry.md) for a direct
upgrade. Keep the [0.17.0 path](#upgrade-from-hazelcast-toolkit-0170)
for older consumers, including the [Boot 2 logging change](#boot-2-logging).
The direct rehearsal uses **one application JAR per Boot line**, built
on Java 17 with 0.55.0. Only the toolkit runtime changes between JVMs.
The candidate below is a local snapshot, not an available release.

From a disposable checkout, with Bash, Python 3.11 or newer and Java 17:

```bash
set -euo pipefail
export VERSION=$(sed -n 's/^version=//p' gradle.properties)
export EXPECTED_SHA=$(git rev-parse HEAD)
export POLICY_RUN="local-$(date -u +%Y%m%d%H%M%S)"
./gradlew clean stageCompatibility "-PreleaseVersion=$VERSION"
export DIGEST=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew -p experiments/upgrade checkDirectUpgrade checkRetainedRollback \
  "-PtoolkitStagingRepo=$PWD/build/development-repo" \
  "-PexpectedManifestDigest=$DIGEST" "-PreleaseVersion=$VERSION" -PapiPython=python3
```

For diagnosis add `-Pboot=3` to the final command; a single line does not
qualify the build. After warming dependencies repeat it with `--offline`.
When consuming CI artifacts, use the digest from the producing job.
If the [pinned release](../experiments/upgrade/direct-baseline.json) or
the stage cannot be verified, stop. Do not select another version or
replace hashes from a failed run. Baseline rotation requires review of the
release registry, published binaries, POMs, Gradle metadata and example
inventory. It must not replace the historical API baseline.

Inspect `experiments/upgrade/build/direct/boot{2,3,4}/report.json`.
Require `phase: passed`, the intended revision, attempt and manifest,
and ordered `baseline`, `candidate`, `rollback` observations. Compare
the consumer and packaged resource hashes, non-toolkit graph and loaded
toolkit identities. Each JVM uses a fresh loopback member and cluster.
Do not upload the neighboring local `inputs.json`, which contains paths.

| Runtime (Hazelcast and Hazelcast Spring 5.7.0) | Check before returning traffic |
|---|---|
| Boot 2.7.18 | Legacy native cache profile, member write and client-owned JCache |
| Boot 3.5.7 | JCache profile, single-member routing, shared Hibernate cache, Compact and listener delivery |
| Boot 4.0.0 | Strict member health, member-owned JCache, Hibernate L2 and listener removal |

For the direct Boot 2 exercise both graphs apply the [logging exclusion](#boot-2-logging)
to the additional scanner dependency. They require SLF4J 1.7.36 and an
active Logback 1.2.12 provider. The frozen 0.17.0 graph deliberately keeps
the old request. Its successful startup is not proof of working logging.

**Recovery checklist.** Save the original deployable, full dependency set,
configuration and recovery source before upgrading. On a failed check,
stop the affected instance, preserve the first failure and verify resource
shutdown. Restore the complete previous set together. Confirm the original
settings, dependency origins, cache behavior and health before resuming.
The test repopulates an empty disposable map from a fixed value and checks
that a candidate-only key is absent after restart. A fresh map is not
proof that retained data can be read by the old code. Never clear a shared
cache or replay writes as a rollback step. Stop if retained data needs a
migration or the source of truth is unavailable.

## Rollback with retained cache data

`checkRetainedRollback` answers a different question: can a restored
0.55.0 client read an update from its replacement **without a refill**?
Use the command above. Each line compiles a separate small client once
against 0.55.0. The starter runs in client mode with Spring Cache backed
by the same JCache manager. One non-lite member stays up on loopback.

1. The published client creates a disposable cache and writes two Compact
   records via JCache. Spring reads both.
2. The candidate reads both through both APIs before overwriting just the
   first through Spring. Raw JCache must see the new value.
3. Another JVM on the original dependencies reads both keys through both
   APIs without writing. After each client exits, the member independently
   checks the stored fields as GenericRecords without the application model.

Inspect `experiments/upgrade/build/retained/boot{2,3,4}/report.json`.
Require the same member UUID, port and process throughout each sequence,
distinct clients, zero remaining connections and exact record digests.
On the only data member the cumulative put count must be 2, 3, 3:
even a rewrite of the same value during rollback fails the check.
In a second isolated sequence only, the fixture removes the update. The
restored client must report `missing-B` while the control still reads
correctly. A crash or loss of the entire cache does not pass.

If a real rollback fails, isolate affected clients and preserve the data.
Check the cache name, manager and cluster before diagnosing a decoding
error. Compare the deployed serializer and field contract with the writer.
Rehearse any required migration on a copy before restoring traffic.
This exercise keeps the schema and member version fixed. It does not
qualify member restarts, persistence, Near Cache or application-specific
serializers. The test-only removal is not a recovery procedure.

## Upgrade From Hazelcast Toolkit 0.17.0

Start with a toolkit-only change. The Boot 3 example keeps Java 17,
Spring Boot `3.5.7`, Hazelcast `5.7.0`, and the same packaged configuration.
Its rehearsal compiles the consumer against published `0.17.0` and runs it
first on that version, then on locally staged `0.59.0-SNAPSHOT`. The snapshot
is a local candidate, not a Maven Central release. See the
[support policy](support-policy.md) for the tested scope and removal rules.

In a disposable Gradle consumer with the matching Boot and Hazelcast
dependencies and a verified local staging repository, the version change is:

```diff
-implementation 'io.github.javaquasar:hazelcast-toolkit-spring-boot3:0.17.0'
+implementation 'io.github.javaquasar:hazelcast-toolkit-spring-boot3:0.59.0-SNAPSHOT'
```

In Maven, change the version of the same starter dependency. Keep all toolkit
modules on one version, including any you declare directly. The dependency
snippet shows the coordinate change; use the paired harness below to test
already compiled bytes without rebuilding against the candidate.

## Stage and Inspect

1. Save the known-good deployable, configuration, and complete resolved
   dependency set, including lockfiles where used. Record Java, Boot,
   Hazelcast, and any optional integration dependencies.
2. Verify the baseline inputs and candidate stage. Use separate repositories
   for the published baseline and local snapshot; do not resolve candidate
   toolkit modules from another repository. For a deployment, select an
   artifact set whose availability you have independently verified.
3. Inspect the resolved dependencies before and after the substitution,
   including test classpaths. Check for one matching starter line, no mixed
   toolkit versions, and unchanged non-toolkit dependencies. Investigate
   transitive drift before attributing a failure to the toolkit.

Run the relevant commands in the consumer project:

```bash
./gradlew dependencies --configuration runtimeClasspath
./gradlew dependencies --configuration testRuntimeClasspath
./gradlew dependencyInsight --configuration runtimeClasspath --dependency hazelcast

./mvnw dependency:tree -Dscope=runtime
./mvnw dependency:tree -Dscope=test
```

From the toolkit repository root, use Java 17 and a Bash shell to stage and
rehearse the Boot 3 example with the current development version:

```bash
set -euo pipefail
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
version="${version%-SNAPSHOT}-SNAPSHOT"
./gradlew clean stageCompatibility "-PreleaseVersion=$version"
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew apiCompatibilityFixtures metadataFixtures apiCompatibilityReview metadataReport \
  "-PreleaseVersion=$version" "-PexpectedManifestDigest=$digest"
./gradlew -p experiments/upgrade checkUpgrade \
  "-PtoolkitStagingRepo=$PWD/build/development-repo" \
  "-PexpectedManifestDigest=$digest" "-PreleaseVersion=$version" '-Pboot=3'
```

Omit `-Pboot=3` to run all three example pairs. For a stage produced elsewhere,
use its independently supplied manifest digest. See the
[rehearsal plan](plan-0.27.0.md) for input verification and negative controls.
The [compatibility matrix](compatibility-matrix.md) is a separate check that
rebuilds consumers against the candidate.

The [verification build](../experiments/upgrade/build.gradle) uses the
committed example sources and resources from Git `HEAD`, not local edits
or example build outputs. It compares all paths and blob hashes with the
[0.17.0 inventory](../experiments/upgrade/examples.json) from `b219b94`.
If an example evolves, preserve the old fixture for comparison instead
of regenerating the pins from the candidate. Checkout line endings do not
change the bytes packaged into the consumer.

Each pair uses the baseline runtime classpath to compile the example and
probe together. Dependencies remain separate JARs. This checks an existing
binary, not the compile-time dependency declarations of a new project.
The [runner](../experiments/upgrade/upgrade.py) orders dependencies by
group and artifact, compares versions and SHA-256 hashes of external JARs
and checks the actual class origins at launch. It rejects a second successful
baseline JVM as a substitute for the candidate, even with identical results.

Inspect `experiments/upgrade/build/boot{2,3,4}/report.json` for the
selected lines. A complete report ends at `phase: passed` and includes
the stage digest, application and resource hashes, both dependency graphs,
loaded toolkit hashes and observations. Only these reports are uploaded
by CI. The adjacent local `inputs.json` files contain machine-specific paths.

## Java callers in 0.51.0

Keep the two- or four-argument `HazelcastNearCacheMetricsBinder` call
for existing untagged meters. To add the client tag, use the five-argument
constructor with a valid logical client alias after the include and exclude
lists. A null alias is invalid, not a way to disable the tag. For IMap
meters alone, `HazelcastIMapNearCacheMetricsBinder` takes the instance,
include and exclude lists, and optionally the alias. Neither the new type
nor the five-argument call compiles against 0.17.0. Keep old calls while
you still build for that baseline.

Inspect `experiments/upgrade/build/bootN/report.json` for the selected
line. The [caller probes](../experiments/upgrade/callers/) are separate
from the frozen application. Compare `callers.control` with `unchanged`
(same bytes, different toolkit) and `rebuilt` (same sources recompiled).
Check direct calls and typed references, not only startup. Null expressions
probe Java selection, not support for null filter lists. The `new` and
`negative` cases check the candidate-only signatures. Boot 3 also rebuilds
the [scanner example](#optional-scanner-migration). These graphs include
JCache; they cannot establish behavior without it.

See the [review decisions](java-api-compatibility.md#reviewing-changes)
before relying on exposed helpers or Spring configuration classes.
The [Boot 2 logging change](#boot-2-logging) has its own rehearsal.

## Expected Observations

Run the control and candidate in separate JVMs using identical application,
probe, and profile bytes. Confirm the loaded artifact origins and the winning
property sources, not just version strings or values that happen to match
defaults. For each selected line, require the following in both launches:

| Boot | What to check |
|---|---|
| 2.7.18 | The packaged legacy profile selects native Spring Cache. Writes reach the expected member map; a separate JCache manager uses the same client. |
| 3.5.7 | Legacy client routing selects `SINGLE_MEMBER`. The `jcache` profile supplies the Hibernate region-factory setting; Spring Cache and Hibernate share the expected JCache manager. A Compact value round-trips and a map listener receives the expected event. |
| 4.0.0 | The packaged strict data-member policy binds and startup is healthy with a data member. JCache uses the expected instance, a repeat read in a separate transaction hits Hibernate L2, and JVM listener delivery and removal are checked. |

Use the [meter contract](micrometer-compatibility.md) and
[passive HTTP checks](actuator-operations.md#passive-http-contract-tests)
to check the candidate separately. They do not compare historical meter or
HTTP behavior in this rehearsal, and healthy startup with a data member
does not prove lite-only refusal. Do not invoke active diagnostics as a
parity check.

## Manual diagnostics in 0.54.0

On Boot 2 and 3, a missing `javax.cache.CacheManager` no longer causes
startup to fail just because manual diagnostics are enabled. As on
Boot 4, the controller is absent instead. If you previously relied on
that failure, check for the `hzToolkitMetricsController` bean or verify
the [maps route](actuator-operations.md#when-the-maps-route-is-missing)
in a protected environment. The opt-in remains off by default.
This does not relax the combined Near Cache binder's requirements.

Normal Boot auto-configuration needs no import changes. Importing only
`HazelcastToolkitAutoConfiguration` on Boot 2 or 3 no longer registers
the controller. Prefer normal Boot discovery: the companion is internal
and checks both beans after JCache configuration. For a manually wired
application that **always supplies both beans**, the original public
method remains callable. An explicit configuration can use it like this:

```java
@Bean
@ConditionalOnProperty(name = "hazelcast.toolkit.metrics.diagnostic-endpoint.enabled",
                       havingValue = "true")
HzToolkitMetricsController hzToolkitMetricsController(
        HazelcastToolkitAutoConfiguration toolkit, javax.cache.CacheManager manager,
        HazelcastInstance instance) {
    return toolkit.hzToolkitMetricsController(manager, instance);
}
```

This explicit application bean requires both inputs when enabled.
Do not add it to applications using automatic discovery. The Boot 2/3
companion respects exclusions of the original configuration. No new
diagnostic route or map-only fallback is enabled.

## Passive readiness in 0.53.0

A client could previously return UP with cached membership when both
disconnect and reconnect events arrived during the same check. That
observation now reports DOWN with unavailable counts (-1). With the
toolkit contributor in readiness and default status mapping, expect
HTTP 503 for that read. The summary still returns HTTP 200; inspect
its `status` field. Liveness is independent. A new read with a usable
socket and qualifying members can immediately return UP.

No application setting, meter query or startup warning needs to change.
Check alert rules that interpret a single `CLIENT_DISCONNECTED` as a
continuing outage. Use a fresh observation to confirm recovery. See
[passive health semantics](actuator-operations.md#passive-http-contract-tests).

## Configuration in 0.52.0

No YAML migration is required from 0.51.0. In particular, keep working
legacy settings. A higher-priority profile can restore the legacy client
destination by setting the shared cluster name to a blank string and
the shared seed list to `[]`. Omitting either property can leave a lower
profile's value in effect. An invalid **winning** shared seed fails
validation before connection; it does not select the legacy address.

The IDE hint for member maps now distinguishes the fixed size policy
(`PER_NODE`) from the eviction policy (`LRU` or `LFU`). For example,
on a disposable toolkit-created member:

```yaml
hazelcast:
  toolkit:
    instance:
      mode: MEMBER
    member:
      maps:
        - name: lookup
          eviction:
            size: 10000
            policy: LRU
```

Use a positive size. Do not put `PER_NODE` in `eviction.policy`.
This example enables eviction and can remove data. When upgrading
from 0.17.0, review the [original map migration risks](#member-map-configuration-in-0360)
and the [reviewed key differences](configuration-compatibility.md#0520-configuration-review).

## Keep Existing Settings

- **Cluster and seeds:** A nonblank `hazelcast.toolkit.cluster-name` and a
  nonempty `hazelcast.toolkit.network.seed-members` take precedence. Without
  them the client falls back to `hazelcast.client.cluster-name` and
  `hazelcast.client.network.cluster-members`; a member falls back to
  `hazelcast.toolkit.member.cluster-name` and
  `hazelcast.toolkit.member.network.join.tcp-ip-members`. Do not rewrite
  working fallback settings just to upgrade. Check the
  [known IDE metadata gaps](configuration-compatibility.md#interpreting-changes)
  before treating a missing suggestion as a removed key.
- **Cache modes:** `hazelcast.toolkit.spring-cache.mode` controls Spring's
  application cache; `hazelcast.toolkit.hibernate.l2.region-factory` controls
  Hibernate's second-level cache. Native Spring Cache can coexist with
  JCache-backed Hibernate L2. The
  [JCache provider implementation changed](compatibility-matrix.md#jcache-instance-binding);
  verify the manager still binds to the intended live client or member
  rather than asserting the old provider class.
- **Instance ownership:** In `hazelcast.toolkit.instance.mode=none`, supply
  one `HazelcastInstance`. The toolkit does not create it or own its
  shutdown. Keep its configuration and lifecycle with the supplier; check
  that application context shutdown leaves the borrowed instance usable.
- **Hazelcast version:** Change it in a separate exercise. In particular,
  the [5.6.0 exclusion](compatibility-matrix.md#selecting-an-older-runtime)
  applies only with `hazelcast-spring:5.6.0` on the classpath. Do not add it
  to the 5.7.0 rehearsal.

## Boot 2 Logging

**Before trying 0.28.0 or later**, check whether your application calls
SLF4J 2 methods such as `Logger.atInfo()` and how it obtains the API.
This is a local development candidate, not a published release. The Boot 2
starter now requests 1.7.36 on its own dependency paths, matching the
Boot 2.7.18 default Logback 1.2.12 binding. Standalone core and scan-api
still export 2.0.16. [Modern Boot defaults](compatibility-matrix.md#application-logging)
are unchanged.

An application that relied on the Boot 2 starter to supply SLF4J 2 may
fail to compile, or throw `NoSuchMethodError` on an existing binary.
Replace fluent calls with the common API and rebuild before upgrading.
For example:

```diff
-logger.atInfo().log("Loaded {}", count);
+logger.info("Loaded {}", count);
```

Check application code and third-party libraries. If a dependency needs
SLF4J 2, do not force it onto 1.7. Retain the previous dependency set until
you have verified an application-managed, compatible API and provider.
Adding a second backend is not a remedy.

```bash
for cfg in compileClasspath runtimeClasspath testRuntimeClasspath; do
  ./gradlew dependencyInsight --configuration "$cfg" --dependency org.slf4j:slf4j-api
done
./gradlew dependencyInsight --configuration runtimeClasspath --dependency logback-classic
```

With the default Boot 2 stack, check that `LoggerFactory.getILoggerFactory()`
returns `ch.qos.logback.classic.LoggerContext` and that an application
message and a toolkit event actually appear. An ignored binding warning
or `org.slf4j.helpers.NOPLoggerFactory` indicates lost events even if
startup succeeds.

An extra direct dependency on core or scan-reflections can independently
request SLF4J 2. Remove unnecessary direct declarations. If one is
necessary, and the application uses the Boot 2 default stack and only
the common API, exclude just the facade on that **additional** path:

```groovy
implementation("io.github.javaquasar:hazelcast-toolkit-spring-boot2:$toolkitVersion")
implementation("io.github.javaquasar:hazelcast-toolkit-scan-reflections:$toolkitVersion") {
    exclude group: 'org.slf4j', module: 'slf4j-api'
}
```

Apply the same exclusion to a direct `hazelcast-toolkit-core` declaration
if present. Recheck all paths, including test-only dependencies. This
recipe was exercised with Gradle, including Gradle reading Maven POMs
without Gradle metadata redirection. It is not a Maven execution result.

The original frozen Boot 2 comparison intentionally keeps its direct
scanner and identical external dependencies. It can still select NOP on
both sides. The separate [logging rehearsal](plan-0.28.0.md#4-keep-the-binary-upgrade-check-honest)
measures the starter-only API change and the direct dependency cases.

## Optional Scanner Migration

`CompactClassesScanner` and `CompactScanResult` have been deprecated since
0.9.0, are not marked for removal, and have no removal date in this guide.
Existing callers do not need to rewrite their scanner code to try the upgrade.

For standalone JVM discovery and registration, see
[`ScannerExample.verify()`](../experiments/upgrade/scanner/java/upgrade/scanner/ScannerExample.java)
and its [two annotated value types](../experiments/upgrade/scanner/java/upgrade/scanner/ScannerTypes.java).
The Boot 3 pair runs this fixture on both classpaths using the
`hazelcast-toolkit-scan-reflections` and `hazelcast-toolkit-runtime` modules:

```java
ClassScanner scanner = new ReflectionsClassScanner();
Set<Class<?>> discovered = scanner.findAnnotated(root, HzCompact.class);

SerializationConfig serializationConfig = new SerializationConfig();
new CompactClientConfigSupport(scanner).registerCompactTypes(serializationConfig, root);
```

Use the resulting serialization configuration on the client or member
before startup. `findAnnotated` discovers both reflective and explicitly
serialized classes. It is not a drop-in replacement for the reflective-only
`scanCompactSchemas()`. The legacy `scan()` returns reflective classes in
`compactClasses()` and explicit serializer instances in `serializers()`.
The fixture asserts that split, both discovered classes, and both actual
registrations. Its reflective inspection of Hazelcast 5.7 registration
metadata is a test detail, not application code.

The standalone helper constructs an explicit serializer through its
no-argument constructor unless a custom resolver supplies an instance.
In Spring, configure [the starter's scan roots and serializer beans](../README.md#compact-scan-roots-and-serializer-beans)
instead of duplicating registration. The starter prefers a unique matching
bean and falls back to no-argument construction when none matches.

## Failures and Rollback

A missing or failing baseline blocks comparison; it is not evidence of a
regression. With a passing baseline, investigate any candidate failure before
proceeding. Check the input hashes, class origins, property sources, and the
first failed observation. For deployment rollback, redeploy the previous
complete application and dependency set with its matching configuration.
Restoring binaries does not restore data or undo writes; use a separate
data recovery plan.

This rehearsal is a cold restart with fresh test data, not a rolling upgrade
or a serialized-data migration. It does not certify mixed Hazelcast
versions, a Boot-line change, shaded applications, alternate class loaders,
or every consumer configuration. [Multiple clusters](multi-cluster-decision.md)
and [AOT/native images](aot-native-decision.md) are outside this upgrade path.

## 0.27.0 local review

Local working tree based on `9e62937`, Java 17, Hazelcast 5.7.0. All ten
published 0.17.0 JAR/POM pairs matched the baseline pins. All 350 staged
files matched the 0.27.0-SNAPSHOT manifest, SHA-256
`c1ed2089f0d8b5c4ec69ccd81a0299360e0f4ee85a0a346ccaf7d0b415b887b0`.
These hashes identify one local run, not a future CI build or release.

| Boot | Dependency JARs per launch | Consumer SHA-256 shared by both launches |
|---|---:|---|
| 2.7.18 | 73 | `a3f54c4ef60293f63e35f2bb111bb60136001115349fe7df1c358e134fb456e9` |
| 3.5.7 | 114 | `256ed8a3211a6cb28a413bc0a94da9658b5d7ff43411408c3451c4f8f411014f` |
| 4.0.0 | 110 | `e7885b189a2f07748fef8c416fb3352c42790db30896bf6657c91935a3625f74` |

All six primary launches passed with eight verified toolkit modules per
launch. On Boot 2, removing the native setting from a separate test JAR
lost the native manager. A system property restored the manager but failed
the check for the packaged setting. On Boot 3, omitting the JCache profile
failed the source check despite the default. On Boot 4, listener registrations
fell from one to zero while the borrowed member and observer stayed live.

Both Boot 2 runtimes selected SLF4J 2.0.16 with Logback Classic 1.2.12.
SLF4J ignored the old binding and used its no-op logger. This comparison
does not validate application logging. Check provider selection separately.

The final run passed all five harness tests and rejected a second baseline
as the candidate on each line. Earlier runs exposed wrapped property origins
on Boot 3/4 and Windows short paths in the origin check. The rerun after
those fixes and explicit Boot 4 loopback binding needed no retries.

The separate Docker-enabled suite passed 468 tests (including the 87
Micrometer checks), plus 78 HTTP tests, with no skips. All nine rebuilt
consumers passed without skips or retries: 13/21/12 tests on Boot 2/3/4
for each of Hazelcast 5.7.0, 5.6.0 with the existing exclusion, and 5.5.0.
The Java API comparison reported no findings. The ten metadata observations
were the same five known Boot 2 gaps on both sides.

Boot 4 JVM, AOT JVM, negative controls and image input verification passed
against the same stage. Linux native execution and PR checks remain CI work.

### CI confirmation for 0.27.0

[PR #32](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/32)
merged as `8d3290190fe69a20e35c69f1732b344d3eb55e23`. All 23 checks
passed at `c11bfc0be0eb469ffc66ec6a5f026d43c2bcaf46`, including
[all-tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52028075631).
The [three upgrade reports](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52028069142)
used one CI stage, SHA-256
`585c0891df13512e5224292db1d7f21864cb66c70af3bd9add8e675806147012`.
All six primary launches passed and each pair rejected a baseline replay.

[Two jobs needed a retry](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/32#issuecomment-8107290932).
The Boot 4 / Hazelcast 5.5.0 consumer received HTTP 429 before compilation.
The native client completed two exchanges but the OS reused port 46863.
On the same commit, the [consumer](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52028069142/job/160871099292)
passed and the [native probe](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52028069142/job/160871098794)
used distinct ports 33503 and 35437. This was not a release. The
[Boot 2 logging gap](plan-0.28.0.md) remained open at that point:
matching results did not establish that either application delivered events.

## 0.28.0 local review

Working tree based on `8d32901`, Java 17, Gradle 8.14. The unchanged
0.27.0 stage failed the new Boot 2 probe with `NOPLoggerFactory`.
Boot 3 and 4 delivered events on that same control stage. The published
0.17.0 Boot 2 example smoke test also confirmed the NOP fallback.

The 0.28.0-SNAPSHOT stage contained 350 files, manifest SHA-256
`4892eebb7046d634a23604068fb57bf60f3e0412fbd6402f4f7d4f53e1ecb8f8`.
All ten 0.17.0 JAR/POM pairs matched the baseline pins. The staged
POMs and Gradle descriptors agreed on dependency scopes and exclusions.
The [starter-only comparison](../experiments/upgrade/logging_upgrade.py)
verified the following with both Gradle module metadata and POM-only
resolution. The same baseline-compiled probe ran on each graph.

| Boot 2.7.18 with Logback 1.2.12 | SLF4J API | Factory | Toolkit INFO events |
|---|---|---|---:|
| 0.17.0 starter | 2.0.16 | NOP | 0 |
| 0.28.0 candidate starter | 1.7.36 | Logback | 1 |
| Candidate plus direct core or scan-reflections, tested separately | 2.0.16 | NOP | 0 |
| Same two direct cases with the [targeted exclusion](#boot-2-logging) | 1.7.36 | Logback | 1 |

**Compatibility impact:** the Boot 2 fluent caller compiled
against 0.17.0 failed at `Logger.atInfo()` with `NoSuchMethodError` on
the candidate, and recompiling it failed on the same missing method.
The common-API caller passed both ways. Standalone core and scan-api
callers retained 2.0.16 and passed compilation and execution. There were
no toolkit Java API findings; that report does not cover this transitive
API loss. Configuration review found the same five Boot 2 metadata gaps
on each side and no blocking changes.

The Docker-enabled suite passed 468 tests including 87 meter checks,
plus 78 HTTP tests. All nine staged combinations passed without skips
or retries: 13/21/12 tests on Boot 2/3/4 per Hazelcast version. All 18
main and test runtime checks delivered the marker and toolkit event.
Empty discovery produced no toolkit event. A test-only property disabling
toolkit INFO and a successful process returning no report were both
rejected. All eight harness controls and six frozen primary launches
passed. Boot 4 JVM, AOT JVM, negative controls and image inputs passed.
Linux native execution and PR checks remain unverified locally.

### CI confirmation for 0.28.0

[PR #33](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/33)
merged as `2487a3b764b725c9735076f9ea408bc2037ecd74`. The accepted
trade-off restores default Boot 2 logging at the cost of the transitive
SLF4J 2 API. [Migrate and rebuild fluent callers](#boot-2-logging)
before switching. The merge did not publish a release.

[All 23 checks](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/33#issuecomment-8109601340)
passed on the first attempt at `c64200e8780c6bbe47ed1354cec81b0def2a79df`,
including [all-tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52041880207).
The [compatibility run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52041852225)
used one CI stage, manifest SHA-256
`0251ba0036200df7a1aae5dd83de1f307cadec3fb5780b02d1d69b6add54f960`.
The 14 reports covered nine staged consumers (18 main and test logging
checks), three frozen upgrade pairs and two logging comparisons. Both
module and POM-only comparisons ran under Gradle, not Maven.
The [native probe](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52041852225/job/160912685467)
completed both exchanges on distinct ports 40433 and 36093.

## Optional Micrometer core

On the 0.29.0 snapshot, Boot 2.7.18 and 3.5.7 clients can fail on a
missing `MeterBinder` even with metrics disabled. The workaround is to
add `io.micrometer:micrometer-core` under the application's Boot BOM.
Setting `hazelcast.toolkit.metrics.enabled=false` is not a workaround.

From the 0.30.0 development milestone, omit this dependency if it was
added solely to start the client. Keep it if the application needs
meters. Enabling Near Cache metrics without core leaves the binder
absent. When core is available, a registry **bean** is not required
to create the binder. Keep the application registry for collecting
metrics. A user-supplied binder takes precedence.

This concerns client Near Cache metrics, not all optional integrations.
Do not exclude Boot's observation or commons libraries. The diagnostic
controller has its own opt-in and does not require Micrometer core.

### Hibernate L2 without Micrometer

On 0.30.0-SNAPSHOT, enabling `hazelcast.toolkit.hibernate.l2.enabled`
without core fails during Spring introspection on Boot 2, 3 and 4.
Keep BOM-managed `io.micrometer:micrometer-core` on that snapshot;
disabling metrics does not avoid the linkage error.

On the 0.31.0 development line, normal starter discovery no longer
requires core to configure L2. Keep the persistence dependencies for
your Boot line and keep core if you use the meters. Without it, even
explicit metrics opt-in creates no binder. Existing applications can
still exclude `HazelcastHibernateL2AutoConfiguration` or supply their
own `hazelcastHibernateL2PropertiesCustomizer`. The public binder factory
retains its original signature. Use starter discovery, not a direct
import of the typed configuration, when running without core.

## Optional JCache

On 0.34.0-SNAPSHOT distinguish the JCache API from Spring's adapter.
For Spring annotations backed by JCache, supply both `javax.cache:cache-api`
and Boot-aligned `org.springframework:spring-context-support`. Without
the adapter, default and explicit `jcache` skip the toolkit Spring wrapper
but retain the underlying JCache manager when the API is present.
This does not select native mode. On 0.33.0-SNAPSHOT the same setup
could prevent startup on Boot 2 or 3. See the
[reproduction and workarounds](plan-0.34.0.md#baseline-experiment).

If you excluded the API and already enabled metrics, check your dashboards
and [map filters](micrometer-compatibility.md#imap-without-jcache):
the missing IMap series will now appear when bound to a registry.

On 0.31.0-SNAPSHOT, keep `javax.cache:cache-api:1.1.1` on Boot 2 and
do not exclude it on Boot 3. Spring can otherwise fail to inspect the
public diagnostic factory even with diagnostics off. Adding Micrometer
or selecting native Spring Cache does not fix that snapshot.

From 0.32.0-SNAPSHOT, use normal starter discovery for applications
without JCache. Boot 2 and 3 select a separate configuration when
`javax.cache.CacheManager` is missing. A direct import of the public
configuration is not a substitute for discovery on this classpath.
Both annotation and property exclusions of the original class still
apply. Boot 3 retains its runtime dependency; no exclusion is required.

The default mode remains `JCACHE`. Without the API the toolkit does
not create a JCache manager or its diagnostic controller, and does not
silently switch to native caching. For native Spring Cache, explicitly
set `hazelcast.toolkit.spring-cache.mode=native` and supply the matching
`com.hazelcast:hazelcast-spring`. An application manager takes precedence.
Keep the API and provider for actual JCache use. These checks do not
qualify enabled Hibernate L2 without JCache.

### Hibernate L2 without JCache

On 0.32.0-SNAPSHOT,
keep `javax.cache:cache-api:1.1.1` when enabling toolkit L2 even in
minimal mode. Spring can resolve the missing manager type before
customization. See the [reproduction](plan-0.33.0.md#reproduction-on-0320).

On 0.33.0-SNAPSHOT, use starter discovery rather than importing a
JCache-typed configuration directly. When your application supplies its
own region factory, `hazelcast.toolkit.hibernate.l2.enabled=true` with
the default settings only supplies the second-level cache flag. An
explicit `false`, a configured factory and other application values win.
This path needs neither JCache nor Micrometer core. Keep dependencies
required by your actual provider. Boot 3 still includes the JCache API
at runtime unless you exclude it.

For `region-factory=JCACHE` and `extended-config=true`, keep the API
and a `javax.cache.CacheManager` bean. Without the bean the customizer
throws `IllegalStateException` when invoked. A native Spring Cache
manager is not a substitute. To take ownership supply a bean named
`hazelcastHibernateL2PropertiesCustomizer` or exclude the original
`HazelcastHibernateL2AutoConfiguration`. A customizer override alone
does not disable eligible Hibernate meters.

## 0.29.0 local review

The [Maven fixture](../experiments/maven-consumer/pom.xml) ran on Windows
with Maven 3.9.11 and Java 17 on a working tree based on `2487a3b`.
The 350-file stage for `0.29.0-SNAPSHOT` had manifest SHA-256
`d3a86c017be4113c127ae9090fad9d704397a9661f1f661e306061e119876084`.
Each profile used an empty private Maven repository and verified seven
toolkit JAR/POM pairs. Both Hazelcast dependencies resolved to 5.7.0.
No SLF4J or Logback overrides were supplied.

| Boot | Runtime JARs | SLF4J | Logback | Micrometer core | Normal / empty toolkit events |
|---|---:|---|---|---|---|
| 2.7.18 | 34 | 1.7.36 | 1.2.12 | 1.9.17 | 1 / 0 |
| 3.5.7 | 36 | 2.0.17 | 1.5.20 | 1.15.5 | 1 / 0 |
| 4.0.0 | 37 | 2.0.17 | 1.5.21 | 1.16.0 | 1 / 0 |

With just the Boot starter, toolkit starter, Hazelcast pair and JCache
API, Boot 2 compiled but startup failed while inspecting
`ClientNearCacheMetricsConfiguration`: `MeterBinder` was missing even
with metrics off. Add `io.micrometer:micrometer-core` under the Boot BOM
if it is not already present. The fixture includes it for all three
profiles. A follow-up should test moving the optional class condition to
the configuration class before changing the starter contract.

Every profile bound a unique cluster name and obtained a factory from the
toolkit's own auto-configuration. The [startup check](../experiments/maven-consumer/src/main/java/smoke/StarterProbe.java)
supplied a Hazelcast instance and excluded toolkit JCache configuration.
It did not connect to a server. Separate JVMs on the same Maven graph
verified logging. Excluding the toolkit configuration removed the factory;
suppressing toolkit INFO preserved the application marker but lost the
toolkit event. Both controls were rejected on each profile.

This tests the [candidate application](plan-0.29.0.md#4-verification-and-ci),
not a Maven upgrade from 0.17.0, a signed bundle or a Central download.

The verifier passed 24 tests; Windows skipped the symlink case because
creating one was not permitted. The Docker-enabled toolkit modules
passed 450 tests (including 87 meter checks) plus 78 HTTP tests.
All nine staged Gradle consumers passed without skips: 13/21/12 tests
on Boot 2/3/4 per Hazelcast version. All three frozen upgrade pairs
passed. Both Gradle logging comparisons reproduced the expected baseline
NOP behavior; the [Boot 2 linkage limitation](#boot-2-logging) remains.
There were no Java API findings or blocking metadata differences. The
same five Boot 2 IDE gaps were present on both sides. Boot 4 JVM, AOT JVM,
negative controls and image inputs passed. Linux native execution and
PR checks are not part of this local result.

### CI confirmation for 0.29.0

[PR #34](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/34)
merged as `105b8e004f7dba1dfed597cb93027b08a3219fdd`. All 24 checks and
[all-tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52046667391)
passed on the first attempt at `70a7d07a34bfaeaea7a5e8048f29dd01c7be2ea5`.
This was a development merge, not a release.

The [17 consumer reports](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/34#issuecomment-8110251870)
referenced the same 350-file stage, manifest SHA-256
`4df221a96b8265c072bac3867e4fdd3d356fc3957347d7b8e8d86927a226141b`.
The [Maven job](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52046634027/job/160928074308)
verified seven toolkit JAR/POM pairs per profile with Micrometer core
present. The nine Gradle combinations passed 138 tests without skips.
All three frozen upgrade pairs and both Gradle logging comparisons passed.
The [Linux native client](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52046634027/job/160928074366)
completed both exchanges on distinct ports 37049 and 34605.

## 0.30.0 local review

Working tree based on `105b8e0`, Windows, Java 17 and Maven 3.9.11.
Before moving the two class conditions, the new no-core probes against
the unchanged 0.29.0 stage failed all six Boot 2 and 3 launches on
`MeterBinder`. Boot 4 passed all three. The filtered classloader tests
also caught the configuration being registered on Boot 2 and 3.

The [candidate verification](plan-0.30.0.md#4-verification-and-delivery)
used one 0.30.0-SNAPSHOT stage, manifest SHA-256
`28cda0b91f945e62d476ae05aef720317244952a85ea833737950c0766fa7bea`. All six Maven builds
matched the same seven toolkit JAR/POM pairs per starter. The final local
run took about 338 seconds including dependency resolution and cleanup.

| Boot | Runtime JARs without / with core | No-core launches | Core version when supplied |
|---|---:|---|---|
| 2.7.18 | 31 / 34 | 3 passed | 1.9.17 |
| 3.5.7 | 33 / 36 | 3 passed | 1.15.5 |
| 4.0.0 | 34 / 37 | 3 passed | 1.16.0 |

With the flag unset, false or true, each no-core JVM bound the expected
client properties and started without a Near Cache binder. The graph
retained JCache API 1.1.1 and, for Boot 3 and 4, observation and commons.
The supplied Hazelcast instance and JCache exclusion are unchanged from
the 0.29.0 check. Each with-core build also passed startup and logging
checks and rejected both negative controls. The verifier passed 32 tests;
Windows skipped one symlink case. See [optional Micrometer core](#optional-micrometer-core)
for the distinction between starting the application and collecting meters.

The Docker-enabled toolkit suites passed 462 tests, including 99 meter
checks, plus 78 HTTP tests. The nine staged Gradle combinations passed
138 tests without skips. All three frozen upgrade pairs and both Gradle
logging comparisons passed, with the existing [Boot 2 fluent API
limitation](#boot-2-logging). No Java API findings or blocking metadata
changes were reported. The five known Boot 2 IDE gaps were unchanged.
Boot 4 JVM, AOT JVM, negative controls and image inputs passed locally.
Linux native execution and GitHub checks remain pending.

### CI confirmation for 0.30.0

[PR #35](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/35)
merged as `ac73cfaefc7cd38bc06aa801e8c76ad62967cbc6`. All 24 checks passed
at `84df635f4f1e4ecac1ba0b0eb3411ef687ebf2b9`. Both
[compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52051792892)
and [all-tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52051806465)
passed on the first attempt. No release was made.

The [17 consumer reports](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/35#issuecomment-8111083572)
used one 350-file stage, manifest SHA-256
`d49b3c2a512e8393f939a56f8e78babd59339179913e848e02d2e638ac5ded62`.
All six Maven builds and all nine no-core client launches passed **with
Hibernate L2 off**. The nine Gradle combinations passed 138 tests without
skips. The [Linux native client](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52051792892/job/160944752278)
completed both exchanges on distinct ports 34733 and 35439.

## 0.31.0 local review

The [L2 reproduction](plan-0.31.0.md#reproduction-on-0300) ran on Windows,
Java 17 and Maven 3.9.11. The unchanged 0.30.0-SNAPSHOT stage at
`ac73cfa` had manifest SHA-256
`28cda0b91f945e62d476ae05aef720317244952a85ea833737950c0766fa7bea`.
All nine L2-on, no-core failures had both a `NoClassDefFoundError` and
an underlying `ClassNotFoundException` for `MeterBinder`, with metrics
unset, false and true on each line. L2 off, original-name exclusion and
the with-core control succeeded. The failures were not build errors.

The local 0.31.0-SNAPSHOT working tree used manifest SHA-256
`db843643aa84328bdb6107876c497353f053288a9846eaf9fc70611e1c52cde8`.
Three small callers compiled against the previous stage invoked the
public `hibernateL2MetricsBinder` factory on the new starter JARs without
recompilation. The final Maven run used four separate builds per Boot
line and one fresh private cache per line. Counts below are runtime JARs.

| Boot | Minimal, no core / core | L2, no core / core | L2 JVMs passed | Time for all four builds and probes |
|---|---:|---:|---:|---:|
| 2.7.18 | 31 / 34 | 32 / 35 | 7 | 126.25 s |
| 3.5.7 | 33 / 36 | 34 / 37 | 7 | 115.65 s |
| 4.0.0 | 34 / 37 | 59 / 62 | 7 | 227.57 s |

All 45 process outcomes matched expectations, including the original
negative controls. With core absent, each L2 probe checked the effective
settings and absence of the binder. For enabled L2 the starter customizer
set the cache flag on an empty map and preserved an explicit false.
The original configuration exclusion and application-owned customizer
were honored. These tests use a supplied instance and exclude toolkit
JCache configuration; they do not prove a live cache hit without core.
The Maven verifier passed 34 tests; Windows skipped one symlink case.

The API review against the pinned 0.17.0 JARs found exactly three
`ConditionalOnClass` changes on the original L2 configurations, one per
Boot line, all source and binary compatible. All ten pinned JAR/POM pairs
matched. The [metadata comparison](configuration-compatibility.md) reported
40 to 45 visible properties for Boot 2, unchanged 52 for Boot 3 and
50 for Boot 4. Only the five baseline gaps and five Boot 2 additions
in each of the JAR and starter views were reported. No blockers. The
offline repeat had identical findings SHA-256
`6adfced73e3e297e5fb86e73d1510ca744b2283fe5be670d390c11930977e0d3`.

The first Docker-enabled run passed 464 of 465 toolkit tests and all
78 HTTP tests. Boot 3's `HAZELCAST_LOCAL` performance check with Near
Cache measured 20.87 ms average warm reads against a 16.07 ms limit
while Maven was also running. All 150 Boot 3 module tests passed on a
separate rerun with unchanged code and thresholds (1.65 ms average).
Both measurements recorded eight L2 hits. No toolkit or HTTP skips.
The [meter gate](micrometer-compatibility.md) confirmed 102 tests.

All nine staged Gradle combinations passed without skips: 13 Boot 2,
21 Boot 3 and 12 Boot 4 checks on each of Hazelcast 5.7.0, 5.6.0 and
5.5.0 (138 total). The positive integration stack, unlike the no-core
map probes, exercised real cross-transaction L2 hits.

All three frozen upgrade pairs and both Gradle logging comparisons
passed, including the expected [Boot 2 limitation](#boot-2-logging).
Boot 4 JVM, AOT JVM, negative controls and image inputs passed locally.
These are not results for a Linux native executable or GitHub Actions.

### CI confirmation for 0.31.0

[PR #36](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/36)
merged as `e5c90945c46b07fc1bc9db7601cfb6847ee344c4` without a release.
All 24 PR checks passed on `d214f43fa8d027816722331c277fe528efd0d915`.
[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52115737700)
passed all 18 jobs on the first attempt. The
[17 consumer reports](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/36#issuecomment-8121665963)
used one 350-file stage, manifest SHA-256
`63651b1235c18d6ec54b3186462abd562b345a20503233b48d8f3bca4b4a3ac8`.
All 138 Gradle checks ran without skips; all 45 Maven JVM outcomes
matched expectations, including 21 L2 checks. API and metadata findings
matched the local review. The [Linux native client](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52115737700/job/161149281786)
completed both exchanges on distinct ports 37411 and 43633.

The separate [all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52115796556/attempts/2)
passed on the second attempt. Maven Central returned HTTP 429 resolving
Hazelcast 5.7.0 before the first attempt reached tests. The successful
job did not retain individual test XML; it does not establish that the
opt-in [test kit container case](plan-0.32.0.md#b-docker-test-evidence) ran.

## 0.32.0 local review

The Windows working tree based on `e5c9094` used Java 17 and a single
unsigned local stage for 0.32.0-SNAPSHOT. Manifest SHA-256:
`de47daf621297427404387ddc008ec5d8d7392c12670c0f57676d9187c84fc77`.
The [baseline reproduction](plan-0.32.0.md#reproduction-on-0310)
failed on Boot 2 and 3 in all eight default/native startup cases;
Boot 4 already passed. The candidate kept the original 45 Maven JVM
outcomes and added 30 without the JCache API. All 75 matched expectations.

| Boot | Maven 3.9.11 builds | No-JCache runtime JARs without / with core | Total time for the line |
|---|---:|---:|---:|
| 2.7.18 | 6 | 30 / 33 | 102.18 s |
| 3.5.7 | 6 | 32 / 35 | 136.12 s |
| 4.0.0 | 6 | 33 / 36 | 160.15 s |

Each line used a private dependency cache. Both core settings covered
default and native startup. Without core, six further checks covered
annotation and property exclusions, application manager backoff,
diagnostics opt-in, a missing `hazelcast-spring` runtime and live
write/read/eviction against the supplied member's IMap. No Maven time
budget change. Of 37 verifier tests, 36 passed; Windows skipped one
symlink case.

Two callers compiled against 0.31.0 ran unchanged with the candidate
Boot 2 and 3 starters and invoked the public diagnostic factory.
The original property methods retain both declared binding annotations.
Against 0.17.0, the API report showed the three previous L2 changes
plus a class condition and superclass on each of the two affected core
configurations. All five findings were source and binary compatible.
Metadata counts remained 45, 52 and 50; the same 15 nonblocking findings
as in 0.31.0. Both reports repeated byte-for-byte offline.

The three frozen upgrade pairs and both logging comparisons passed
with the known [Boot 2 limitation](#boot-2-logging). Boot 4 JVM, AOT JVM,
negative controls and image inputs passed. These local checks do not
establish a Linux native run, GitHub Actions results or publication.

The Docker-enabled root run passed 467 toolkit tests, 18 example tests
and 78 HTTP tests without skips. The meter verifier confirmed 102 of
the toolkit tests. The [test kit proof](release-confidence-checklist.md#before-the-tag)
accepted a fresh five-test report with the mapped-port case executed
once on `hazelcast/hazelcast:5.7.0`. Two separate negative runs were
rejected: an unset image produced a skipped test despite successful
Gradle execution, and an unavailable loopback registry caused a timeout
during image resolution, before any routing assertion. The latter was
an intentional infrastructure control, not a routing failure.

All nine staged Gradle combinations passed without skips: 13 Boot 2,
21 Boot 3 and 12 Boot 4 checks per Hazelcast version (5.7.0, 5.6.0
and 5.5.0), 138 total. The 55 Python tooling tests and 29 Node tests
passed, as did the historical registry check. The release fixtures
exercised the proof command locally, not the signing or upload workflow.

### CI confirmation for 0.32.0

[PR #37](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/37)
merged as `9b0154078c2d07536ae710049cedc5571c6efc6d` without a release.
All 24 PR checks passed without skips on
`7acdb4ce01b51da9b27283e3cc2ab443176fa1e4`.
[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52182372038)
and the separate [all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52182388399)
both passed on attempt 1. Both container reports confirmed the mapped-port
case on `hazelcast/hazelcast:5.7.0` for that candidate.

The [17 consumer reports](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/37#issuecomment-8132439263)
used one 350-file stage, manifest SHA-256
`5e688317c3912835670441c4d9cae0e624d02cd58f9c2146dfcc901295460129`.
All 138 staged Gradle tests and 78 HTTP tests passed. The 18 Maven builds
produced all 75 expected outcomes, including 30 without JCache. Those
30 left Hibernate L2 off. The Java and metadata findings matched local
review. The Boot 4 Linux native client completed two exchanges on
distinct ports 44859 and 40019.

## 0.33.0 local review

The new Maven probes first ran on the [0.32.0 CI stage](#ci-confirmation-for-0320).
All six no-JCache persistence builds compiled. The 12 minimal and extended
cases failed resolving `javax.cache.CacheManager`; the 24 controls passed.
The [reproduction](plan-0.33.0.md#reproduction-on-0320) documents the
dependency graphs. The failed extended cases never reached customization.

The Windows candidate on Java 17 used one unsigned 0.33.0-SNAPSHOT
stage based on `9b01540`, manifest SHA-256
`1cc1b38f0e583eaac4a6c2342373b084f5ab8433fc3800fbcef8fbbd17f57ed7`.
Three callers compiled against 0.32.0 invoked the public customizer and
meter factories unchanged on the corresponding new starter. The new
class-level condition checks for the manager type; public method
signatures and annotations are unchanged. Against 0.17.0, the five API
findings remained source and binary compatible. Normalized API and
metadata findings matched the previous local review and repeated offline.

On the first candidate run, Maven Central closed the download of
`zstd-jni:1.5.6-3` early during Boot 2 dependency graph generation,
before any probe ran. Boot 3 and 4 completed. A full rerun with fresh
private caches and unchanged inputs passed all 24 builds and 111 JVM
outcomes in one invocation: eight builds and 37 outcomes per Boot line.
The times were 179.72, 188.32 and 230.32 seconds respectively.
The 36 added cases included the six expected missing-manager errors at
customization, not startup. Of 39 Maven verifier tests, 38 passed and
one Windows symlink case was skipped.

The Docker-enabled run passed 506 toolkit tests, 18 example tests and
78 HTTP tests without skips. The 39 new starter tests include independent
application overrides for the L2 customizer and binder. The meter check
confirmed 102 tests and the container proof confirmed the mapped-port
case on `hazelcast/hazelcast:5.7.0`.

All nine staged Gradle combinations passed without skips. Each of
Hazelcast 5.7.0, 5.6.0 and 5.5.0 ran 13 Boot 2, 21 Boot 3 and 12
Boot 4 checks (138 total). The no-JCache Maven checks use 5.7.0 only.

The three frozen upgrade pairs, module and POM-only logging checks,
Boot 4 JVM, AOT JVM, negative controls and image inputs passed. These
are not GitHub Actions or Linux native executable results.

### CI confirmation for 0.33.0

[PR #38](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/38)
merged as `8c7df0a0e8b6769b7b05c6f1b72bcc79823d61d1` without a release.
Its tree matches the tested head `910aed36658408a670cff6dcbb0a034a0ef2d341`.
All 24 PR checks passed without skips.
[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52270344034)
and the separate [all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52270369858)
passed on attempt 1. Both container reports confirmed mapped-port
routing on `hazelcast/hazelcast:5.7.0`.

The [17 consumer reports](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/38#issuecomment-8146699836)
shared one 350-file stage, manifest SHA-256
`2aa8b1346662210e91a618e9fd1de05b9356da15500a4069776d2ffdf78e92c0`.
All 138 staged Gradle tests and 78 HTTP tests passed. The 24 Maven builds
produced 111 expected JVM outcomes, including 36 no-JCache L2 cases.
API and metadata findings matched local review. The Boot 4 Linux native
client completed both exchanges on distinct ports 33091 and 39919.
The [next investigation](plan-0.34.0.md#baseline-experiment) uses that
stage for cases outside the 0.33 suite.

## 0.34.0 local review

The [ten new JVM probes](plan-0.34.0.md#consumer-evidence) first ran
against the verified 0.33 CI artifacts. Six failed: default adapter
startup on Boot 2 and 3, the additional transitive Boot 3 case and
IMap metrics without the API on all three lines. The Boot 4 adapter
control and three combined binder controls passed. Before updating
the starters, 13 of the 36 new Spring tests failed.

Do not mix snapshots in the development repository. A first local
stage rejected multiple versions. A subsequent incremental Boot 4
build omitted `management.endpoint.hazelcast-near-cache.cache.time-to-live`
from the generated IDE metadata. It passed Maven runtime checks but
failed the metadata gate. A clean rebuild restored the key without
changing the baseline or suppressing findings. Use `clean stageCompatibility`
for qualification. The clean Windows stage on Java 17 has manifest SHA-256
`d45c45c86fc062c97cecbc758db8006dfd084cf843d7883c068ccecfa7ef7526`.

Three callers compiled against 0.33 used both existing Near Cache
binder constructors, bound a registry and destroyed the binder on
0.34 without recompilation. Against published 0.17, the Java report
showed no binary or source risks. The four additions are the IMap-only
binder, its constructor and two lifecycle methods. Boot 2 and 3 now
guard the existing Spring wrapper factory without changing its descriptor.
The clean metadata comparison found no blocking changes.

The 350-file stage passed both online and offline API and metadata
checks. All 25 Maven builds and 121 JVM outcomes passed on the clean
stage using the profile verifier with separate private caches and
reports (Boot 2: 40, Boot 3: 41, Boot 4: 40). In all six live IMap
probes the client's hit count and the Micrometer function counter
both increased from 0 to 5. These probes used Hazelcast 5.7.0.
Of 41 Maven verifier tests, 40 passed and one Windows symlink test
was skipped.

All nine staged Gradle combinations passed without skips, 13 Boot 2,
21 Boot 3 and 12 Boot 4 tests per Hazelcast version (5.7.0, 5.6.0 and
5.5.0). The three frozen application upgrades from 0.17 passed. Both
logging checks retained the [Boot 2 limitation](#boot-2-logging).
Boot 4 JVM, AOT JVM, negative controls and image inputs passed.

The Docker-enabled Gradle run passed 547 toolkit tests, 18 example
tests and 78 HTTP tests without skips. The meter verifier confirmed
143 tests, including 36 starter regressions. The fresh test kit report
confirmed the mapped-port case on `hazelcast/hazelcast:5.7.0`.
This is local evidence, not Linux native execution, CI or publication.

### CI confirmation for 0.34.0

[PR #39](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/39)
merged as `45a1dae5b61ae35693c80c217ccf7286bed4a68e` without a release.
Its tree matches the tested head `ee0abc42cc36b72fe7b8df8c01c30018bed27e89`.
All 24 PR checks passed without skips.
[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52295506097)
and [all-tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52295532162)
passed on attempt 1. Both container proofs confirmed mapped-port routing.

The [17 consumer reports](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/39#issuecomment-8150545030)
shared one 350-file stage, manifest SHA-256
`d1a25635924243b59ebd9cb3e6a2621335e490c8bfb4d1e60492624654b4def8`.
All 138 staged Gradle tests and 78 HTTP tests passed. The 25 Maven
builds produced 121 expected outcomes. In all six live IMap probes
the counter and client hits rose from 0 to 5. API and metadata findings
matched the clean local review. Boot 4 Linux native exchanges succeeded
on ports 40185 and 38703. These are single-client consumer checks.

## 0.35.0 local review

Single-client applications need no migration. For the Boot 3-only opt-in,
see the [configuration example](multi-cluster-decision.md#0350-experiment)
and [meter ownership rules](micrometer-compatibility.md#two-client-meters).
Do not treat a successful unqualified two-client startup as a safe migration.

The [local stage](multi-cluster-decision.md#local-evidence-for-0350) was
built on Java 17 on Windows. Previously compiled calls to both combined
binder constructors and the IMap-only constructor on 0.34 ran unchanged
on the candidate with the Boot 2, 3 and 4 classpaths. The offline API
comparison against published 0.17 reported no binary or source risks.
The metadata report had no blockers. Only the Boot 3 JAR contains the
new switch, in `META-INF/additional-spring-configuration-metadata.json`
with default false. It is not in the primary generated file; IDE
completion was not verified.

All 26 Maven builds and 132 JVM outcomes passed (40 / 52 / 40).
The 11 new outcomes are Boot 3 only, including three live paired runs.
Of 43 verifier tests, 42 passed and one Windows symlink test was skipped
for lack of privilege. All nine single-client Gradle combinations passed:
13 / 21 / 12 per Hazelcast version, 5.7.0, 5.6.0 and 5.5.0. All three
frozen application upgrades passed. Both logging checks reproduced the
[Boot 2 limitation](#boot-2-logging). Boot 4 JVM, AOT JVM, negative
controls and image input checks passed. This is not a Linux native run,
a CI result or publication.

After correcting the [Boot 3 imports expectation](multi-cluster-decision.md#local-evidence-for-0350),
the Docker-enabled Gradle run passed with 599 toolkit, 18 example and
78 HTTP tests, no failures or skips. The meter and HTTP report validators
passed. The fresh test kit report confirmed mapped-port routing on
`hazelcast/hazelcast:5.7.0`. All 350 staged files still matched the manifest.

### CI confirmation for 0.35.0

[PR #40](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/40)
merged as `6a0e5501235d136918e0a2737d1868519dc7cffe` without a release.
Its tree matches the tested head `93335f69cce588aeed2afc0c3c42287d480c3b68`.
All 24 checks passed. [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52319913074)
and [all-tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52319932484)
passed on attempt 1. Both container proofs confirmed mapped-port routing
on `hazelcast/hazelcast:5.7.0`.

The [CI stage and reports](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/40#issuecomment-8154558027)
used 350 files, manifest SHA-256
`fe8e286eb2dfb31def091e6360e2d1d6cc9f53cc99353a1575a69c5d6ebaa831`.
All 138 staged Gradle tests and 78 HTTP tests passed. The 26 Maven builds
produced 132 expected JVM outcomes (40 / 52 / 40). The three paired Boot 3
consumers on Hazelcast 5.7.0 recorded independent hit deltas of 3 and 7
and 16 / 8 / 0 meters across detachments. Only the API-free pair exercised
both member restarts. Two Boot 4 Linux native exchanges succeeded. API and
metadata findings matched local review. The paired experiment does not
extend the single-client support matrix.

## Member map configuration in 0.36.0

No migration is required unless you already set properties under
`hazelcast.toolkit.member.maps`. Previously ignored values may now
fail startup or remove data. Review all profiles before upgrading.
Use the [example YAML](../example-spring-boot3/samples/application-map-limits.yml)
with `hazelcast.toolkit.instance.mode=MEMBER` on every toolkit-created
data member. Apply identical settings before startup. Do not use this
option to modify a running cluster. Test with disposable data first.

- Use a **list** of records, not a map keyed by name. Quote numeric or
  boolean-looking names. Names are unique and case sensitive; start
  with an ASCII letter or digit and use only letters, digits, dot,
  underscore or hyphen. No wildcards, partition suffixes or `default`.
  A higher-priority profile replaces the whole list. Use `maps: []`
  to clear it. Do not use empty objects: Boot 3 and 4 can drop them
  before binding and represent an empty list as an empty string.
  In particular, `maps: {}` or `maps: [{}]` in a profile can leave
  lower-priority removal rules active. Only the effective Spring
  properties are validated. Use `maps: []` and verify the resulting
  member configuration when disabling retention.
- **Names are Hazelcast base names.** A rule on `orders.eu` also applies
  to `orders.eu@eu`: Hazelcast strips partition suffixes for config
  lookup. Do not opt in if suffixed maps require different retention.
- Set at least one limit. TTL counts seconds since the last write.
  Reads refresh idle time, not TTL. The first limit reached wins.
  Use zero to disable a timer; positive max idle must be at least two
  seconds. Expiration is not a guaranteed physical deletion deadline.
- For eviction specify a positive entry count and `LRU` or `LFU`.
  Hazelcast applies `PER_NODE` capacity per partition. Neither exact
  global size nor victim order is guaranteed. A client Near Cache
  setting only affects local copies; member rules remove cluster data.
- Omitted fields keep Hazelcast defaults. Ordered Java member
  customizers run after the list and may change or replace a config.
  A matching wildcard is not merged into the exact declaration.
- Nonempty lists require a fresh, non-lite member with toolkit-managed
  properties, factory and instance. Named collisions fail instead of
  reusing a member with different rules. Without maps, 0.36 retained reuse
  until the [0.48 ownership change](#0480-member-ownership-and-recovery).
  For application-owned members configure
  Hazelcast directly.

## 0.36.0 local review

On Java 17, the local 0.36.0-SNAPSHOT development repository with
manifest SHA-256
`50b1d2b61a4dc1bc2bbf9ba80e00f7e82fba328c7c7f7759d77e8cbcf5bb24f2`
passed all nine Gradle consumer combinations: Boot 2.7.18 / 3.5.7 /
4.0.0 ran 17 / 25 / 16 tests on each of Hazelcast 5.5.0, 5.6.0 and
5.7.0. All 174 passed, including 36 map cases. Each TTL test also
confirmed expiration on a suffixed map. The same stage passed 26 Maven
builds with 132 expected JVM outcomes (40 / 52 / 40). The original factory constructors
and configuration overloads compiled against the 0.35 CI stage ran on
the new runtime on all three Boot classpaths. The concurrent startup
and conflicting TTL tests passed on all three Hazelcast runtimes.
Compile the library against 5.7.0: the existing `ClientRouting` source
uses `RoutingMode`, unavailable at compile time in 5.5.0.

That incremental stage reproduced the 0.34 metadata issue:
the generated Boot 4 endpoint cache TTL was missing. A fresh build into
empty output directories restored it. All ten runtime JARs had identical
contents across the two builds except for generated Spring configuration
metadata in the Boot 3 and 4 starters. The clean manifest SHA-256 is
`61054aee5ff8dfa1e79636258a2fafd10cd810fc7b84607ad3b1ed3502d19117`.
Its offline metadata report had no blockers and the Java API comparison
against published 0.17.0 reported no binary or source risks. These are
local results, not release or reviewed-head CI evidence.

The local module run covered 789 toolkit tests, 18 example tests
and 78 HTTP tests. Boot 3 JPA L2 and map listener checks failed in a
parallel run; both passed in the full 268-test Boot 3 suite with
parallel Gradle execution disabled and four active processors, without
changing timeouts. The final sequential verification had no failures
or skips. The container proof on Hazelcast 5.7.0 and both HTTP and
meter report checks passed. All three frozen application upgrades
passed. Logging controls reproduced the [Boot 2 limitation](#boot-2-logging).

An AOT test then exposed a class-loader access error in the new Boot 4
post-processor factory. After making that factory method public, a fresh
stage (manifest SHA-256
`5448e69373e7b4c1cab21f80e705fed98c385718e6e85215ad4a97b9543c9390`)
changed only Boot 4 auto-configuration classes relative to the preceding
clean stage. All 174 Gradle consumer tests passed again against this
single stage. The affected Boot 4 Maven profile passed all 8 builds
and 40 outcomes again. Boot 4 JVM, AOT JVM, negative controls and
image inputs passed. Native Linux execution remains a CI check.

### CI confirmation for 0.36.0

[PR #41](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/41)
merged as `84887cdbd253664ccc61df1d53ba2e4a89113530` without a release.
Its tree matches the tested head `6c70c1d82d6cfdab4c4e959b72f927c033244912`.
Keep new samples outside the frozen example sources: the first head
failed Boot 3 upgrade verification because the extra YAML changed the
0.17.0 inventory. Moving the [profile](../example-spring-boot3/samples/application-map-limits.yml)
to `samples/` restored the original inputs without changing any pins.

All 24 checks passed on the corrected head. [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52347384273)
and [all-tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52347409096)
passed on attempt 1 with matching mapped-port container proofs.
The [CI stage](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/41#issuecomment-8158777597)
contained 350 files, manifest SHA-256
`c18f4ddf7d72fe36fa35cbef53ec2320e5cc9f4424520bcd823c7b97ddb00389`.
All 174 Gradle consumer tests, 78 HTTP tests, 26 Maven builds with
132 expected outcomes, three frozen upgrades and both logging checks
passed. The API and metadata findings matched local review. Boot 4
completed two native exchanges on Linux.

## Fenced lock decision in 0.37.0

**No application change.** There is no new starter bean, annotation,
property or published lock API. Do not rely on the presence of the
`FencedLock` interface: both the member and the matching Java client
reject `getCPSubsystem().getLock("job")` with `UnsupportedOperationException`
on Community 5.5.0, 5.6.0 and 5.7.0. No user action runs on refusal.
Do not substitute a local lock or a map key lock.

The [standalone Java 17 build](../experiments/fenced-lock/build.gradle)
is not part of the published Gradle graph. Follow the
[reproduction steps](plan-0.37.0.md#verification-and-stop-conditions)
in order. Inspect `experiments/fenced-lock/build/test-results/`:

| Evidence | What it establishes |
|---|---|
| 17 scripted tests | Input validation, synchronous token delivery, no retries, cancellation and ownership failure handling on doubles |
| 1 [Spring context](../experiments/fenced-lock/src/test/java/io/github/javaquasar/experiment/lock/SpringLockTest.java) | Explicit selection of one of two borrowed instances, no eager lookup or lifecycle ownership |
| 3 [H2 tests](../experiments/fenced-lock/src/test/java/io/github/javaquasar/experiment/lock/FencedWriteTest.java) | Older and equal tokens rejected even after reopening the database; an unguarded write overwrites newer data |
| 6 [Community cases](../experiments/fenced-lock/src/communityTest/java/io/github/javaquasar/experiment/lock/CommunityLockTest.java) | Actual runtime JAR, member and client, direct and wrapped refusal at lookup on each line |

The [prototype](../experiments/fenced-lock/src/main/java/io/github/javaquasar/experiment/lock/HazelcastFencedLockTemplate.java)
passes a token to a synchronous action. An acquisition wait is neither
a lease nor an end-to-end deadline. The store, not the Java callback,
must [compare and update atomically](plan-0.37.0.md#the-store-enforces-fencing).
Keep one durable high-water mark per resource in the same lock lineage.
This rejects stale writes after a newer commit; it does not undo side
effects or prevent an expired runner from executing. A release failure
does not imply a failed commit. Do not automatically replay the action.

**Public API deferred.** No authorized Enterprise fixture was available.
Neither mocks nor Community refusal prove CP safety. Before reconsidering,
require a verified CP mode, a three-member majority-backed group,
matching licensed clients, and [live ownership tests](plan-0.37.0.md#4-exercise-live-ownership-transitions)
for contention, loss of quorum, forced session loss, stale writes and
the successor's continued ownership. Revisit the compatibility matrix
separately. No Enterprise support or live CP behavior is claimed.

### 0.37.0 local review

Java 17 passed the 27 experiment cases above. In a separate copy of
the reports, substituting 5.5.0 XML for 5.6.0 correctly failed
`verifyExperiment`. The unguarded H2 reproducer and a JVM callback
throwing a checked exception both exposed failures before their fixes.
The callback failure now stays primary if release also fails.

Use an empty stage: an existing 0.34.0 repository failed the ten-JAR
inventory check. The isolated 0.37.0-SNAPSHOT stage had 350 files and
ten main JARs, manifest SHA-256
`20843c9ee32df2d3ac56ae5f465c3d8b7398e8b24bd17dcd658e2072e572a25d`.
All nine staged consumer cells passed (17/25/16 per Hazelcast line,
174 total). API and metadata findings matched PR #41.

The first Boot 4 HTTP run timed out in
`visibleComponentsRedactDetailsWhenNever`. A single-worker build with
unchanged timeouts and `HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0`
passed all 867 module tests (including 78 HTTP), 18 example tests and
the mapped-port container proof, without skips. This is local evidence,
not confirmation of Maven, frozen upgrades, AOT, native or GitHub CI.

### CI confirmation for 0.37.0

[PR #42](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/42)
merged as `818edfb17056590cb64c7a1797087f81f38a3e86` without a release.
Its tree matches `a4d060b24ec0fa1a284b6fb933034c91510f96db`. The first
head missed a Near Cache hit on Boot 3. Seeding policy maps before the
reader subscribes removed a possible invalidation race without relaxing
the assertion. The focused test passed twice locally.

All 25 checks passed on the updated head. [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52379668020)
and [all-tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52379677885)
passed on attempt 1. Both mapped-port proofs match the tested head.
The [CI stage](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/42#issuecomment-8163674660)
contained 350 files and ten main JARs, manifest SHA-256
`02360434240f3b2134371529399be0058b195e16beb02d55604d03247ff77843`.
All 27 experiment tests, 174 staged consumer tests, 78 HTTP cases,
26 Maven builds with 132 expected outcomes, three frozen upgrades and
two logging checks passed. API and metadata findings matched local
review. Boot 4 completed two native exchanges. The [CP decision](#fenced-lock-decision-in-0370)
is unchanged.

## Typed topic events in 0.38.0

**No migration required.** The [order example](../example-spring-boot3/samples/topic-events/README.md)
is test-only application code. It does not install a publisher in your
context or change existing listeners. Use a qualified instance, a
literal topic name and the matching transport. A normal topic and
a reliable topic named `orders` are independent.

Before deploying either endpoint, check its Compact type name, field
names and serializer registration. With an explicit writer but no
matching reader, the consumer can get a `GenericRecord` even though
publication returned normally. The sample rejects that representation
before changing state. A writer failure is a different case: the
publisher propagates the exception and makes no second attempt.
For uncertain outcomes use a stable event ID and durable deduplication,
not blind retries. The sample's local projection is not a durable inbox.

Let Hazelcast restore subscriptions on reconnect. A connected client
is not proof that the next message will be observed. Ordinary topics
do not replay missed messages; reliable topics depend on ringbuffer
retention and the application's resume and loss policies. Check
[listener semantics](../README.md#topic-listeners) before selecting one.
For paired Boot 3 clients look up the binding for every send. Detach
rejects later sends but does not revoke a handle already handed out,
cancel in-flight work or close a borrowed client.

The [staged cases](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/TopicEventCompatibilityTest.java)
exercise the same sample code with a separate member and client in one
JVM. [Boot 3 lifecycle tests](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/Boot3TopicListenerIntegrationTest.java)
cover client-originated sends, context replacement and reconnect.
[Paired routes](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/Boot3PairedTopicTest.java)
remain a Boot 3 experiment. These tests do not extend native support
or guarantee exactly-once processing.

### 0.38.0 local review

The initial missing-codec probe failed a typed assertion with a
`GenericRecord`. The staged negative control now observes the actual
listener rejection and verifies the wire fields on both transports.
The Boot 3 lifecycle and paired-client cases passed on three fresh
fixtures. A deliberately duplicated topic XML report failed qualification.

The isolated snapshot stage had ten main JARs and 350 files, manifest
SHA-256 `b11ae642aa29e03087f2bf086110a1bc027389641d5dac2544cbc7f38dd42b7d`.
No sample classes were packaged. All nine consumer cells and their
logging probes passed: 21 / 29 / 20 tests per Hazelcast line, 210 total
including 36 topic cases. A reused Boot 3 / Hazelcast 5.7.0 output
directory contained obsolete nested test classes. The same sources
passed in a fresh directory. Use clean test outputs after changing
fixture classes; keep the staged repository unchanged.

The Java 17 build passed with 872 module tests (including 78 HTTP)
and 18 example tests, none skipped. Gradle reused the test kit output
on the first pass. A forced rerun passed all five tests and confirmed
mapped-port routing with `hazelcast/hazelcast:5.7.0`. Java API and Spring
metadata findings matched the [PR #42 reports](#ci-confirmation-for-0370).
All 27 fenced-lock cases passed and the 28 frozen example files were
unchanged.

All eight upgrade verifier tests passed. The Maven verifier passed 42
of 43 tests, with one Windows symlink case skipped. These are checks of
the verifiers, not the Maven builds or upgrade rehearsals. Those runs,
Boot 4 AOT, Linux native and GitHub Actions remain pending for the PR.

### CI confirmation for 0.38.0

[PR #43](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/43)
merged as `b5cd032774512b1650a1fb774fcf5774b33df7c7` without a release.
Its tree matches `3d23aa64cf485219b037a51637d5589300d7e775`. All 25 PR
checks and the separate [all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52402359921)
passed. Maven Central returned HTTP 429 before the Boot 4 / Hazelcast
5.5.0 consumer ran. Only [that job](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52402165524/job/162098456977)
needed a rerun. [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52402165524/attempts/2)
finished with all 19 jobs passing on the same head.

The CI stage contained 350 files and ten main JARs, with manifest SHA-256
`e88d15d4feba55ac3e31f3b9aeba3ecc3c6d69f5b05757f1e4725fca3f73140a`.
All nine cells used that stage: 210 results, including the four topic
cases per cell. Both mapped-port proofs matched the head. All 27 lock
tests, 78 HTTP cases, 26 Maven builds with 132 expected outcomes, three
frozen upgrades and both logging checks passed. API and metadata findings
matched local review. Boot 4 completed two native exchanges. This does
not extend native support to the topic sample.

## Bounded book reads in 0.39.0

**No migration required.** The [sample](../example-spring-boot3/samples/bounded-reads/README.md)
is test-only Java application code. It does not configure your client or
intercept existing calls. Do not reduce the shared connection timeout
to enforce a per-request deadline. [Connection retries](../README.md#client-connection-resilience)
and internal Hazelcast invocation behavior remain independent.

| What the caller observes | Application decision |
|---|---|
| An empty result | The lookup completed with no title. Handle a normal miss. |
| Offline failure | Return unavailable by default. Only for a plain, replay-safe read, opt in to one additional call after 20 ms if it fits. The value can change between calls. |
| Timeout or interruption | Stop waiting. A queued task can be withdrawn; a claimed call may still run. Do not map the outcome to a miss. |
| Unknown write result | Reconcile using durable application state. Do not repeat a projection, increment or publication on the assumption that it failed. |

Use the remaining request budget on an interruptible caller thread. An
in-flight provider stage retains its slot after the caller times out.
Capacity exhaustion rejects new requests instead of adding unbounded
work. The [outage tests](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/OperationBudgetIntegrationTest.java)
exercise a client reconnecting to a replacement member. The
[consumer tests](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/OperationBudgetCompatibilityTest.java)
distinguish this from a queued expiry and a late mutation.

### 0.39.0 local review

The initial timeout-and-retry control committed twice instead of once.
Further regression tests reproduced dispatch after interruption, a lost
permit on an unexpected value type and incorrect cancellation at the
deadline. All 21 sample tests passed after correction. The three Boot 3
outage scenarios each passed on three fresh fixtures.

The Java 17 build passed with 902 module tests (including 78 HTTP)
and 18 example tests, none skipped. The five test kit cases included
fresh mapped-port evidence for `hazelcast/hazelcast:5.7.0`. All 27
fenced-lock controls passed. Java API and Spring metadata findings
matched [PR #43](#ci-confirmation-for-0380).

The isolated snapshot stage had ten main JARs and 350 files, manifest
SHA-256 `7f748997b13f11b4aef9dab89314dcf58bc28d01d70da8f2b5b92cd30cf85181`.
No sample classes were packaged. The final nine JVM cells passed 228
cases (23 / 31 / 22 per Hazelcast line), including both new controls
in every cell. Each logging probe passed. A duplicate operation report
in a separate output directory failed qualification as intended.

All 28 frozen example files were unchanged. Eight upgrade verifier tests
passed. The Maven verifier passed 42 tests with one Windows symlink
skip. The Maven builds, frozen upgrade rehearsals, Boot 4 AOT and Linux
native checks remain for GitHub Actions on a reviewed PR.

### CI confirmation for 0.39.0

[PR #44](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/44)
merged as `c142fb3a0b5fcd0e3281514e7444c7a686dc795d` without a release.
Its tree matches `b9aaa26dc63e19e6cdf7d713b4f4210be0bddf67`. All 25 PR
checks and the separate [all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52475519918)
passed on the first attempt. [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52475487171)
passed 19 jobs. Both mapped-port proofs matched the tested head.

The CI stage contained 350 files and ten main JARs, manifest SHA-256
`ab50d780041813cf21583c3eb095637b44022c7070e2f0b919682a9bcd9ef222`.
All nine JVM cells passed 228 tests, including both budget controls
in every cell. The 27 lock tests, 78 HTTP tests, 26 Maven builds with
132 expected outcomes, three frozen upgrades and both logging checks
passed. API and Spring metadata findings matched local review. Boot 4
completed two native exchanges. These runs do not establish remote
cancellation or any new starter retry policy.

## Spring Cache annotations in 0.40.0

**No migration required.** The [catalog example](../example-spring-boot3/samples/cache-annotations/README.md)
is test-only application code. It does not enable caching automatically,
change the default mode or add a new cache provider. Spring method
caching is independent of JPA entity caching and Hibernate L2.

Before switching adapters, inventory all cache names, including every
name in a grouped eviction. On the JCache path, provision those names
in the intended raw manager before invoking the service. On the native
path, check map policies for the same names. Do not expect values to
move between stores when switching adapters.

For stale reads after a write, check the proxy boundary and the
[selected manager](cache-modes-maturity.md#method-caching-and-manager-selection)
before changing expiration. An internal method call can bypass advice.
The [external command bean](../example-spring-boot3/samples/cache-annotations/java/sample/catalog/CatalogCommands.java)
crosses the proxy so the renamed title replaces its cached value and
the next summary read reloads from the source. A source exception before
mutation preserves warm entries in this example. A failure after a
successful mutation requires application-specific recovery.

### 0.40.0 local review

The initial self-invocation probe returned the old cached title after
the source changed. The [Boot 3 controls](../example-spring-boot3/samples/cache-annotations/test/sample/catalog/SpringCacheAnnotationTest.java)
retain that negative case and check the external call on a different
book. All seven sample cases passed on the final sources, alongside
eleven mode tests and two multi-cluster isolation tests.

The local stage contained ten main JARs and 350 files, manifest SHA-256
`5502190f0de998695ce42a663518bc05f10563b5c4a61fed5534527d1fbcaeb8`.
No sample classes were packaged. All nine JVM cells passed 264 tests
(27 / 35 / 26 per Hazelcast line) and their logging probes. The
[annotation suite](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/SpringCacheAnnotationCompatibilityTest.java)
contributed 36 tests. A duplicate XML report in a separate directory
failed qualification as intended. All 28 frozen inputs matched their
0.17.0 hashes.

The Java 17 build passed with 909 module tests (including 78 HTTP)
and 18 example tests. The five test kit cases included fresh mapped-port
proof for `hazelcast/hazelcast:5.7.0`. API and Spring metadata findings
matched [PR #44](#ci-confirmation-for-0390).

The separate fenced-lock suite initially failed to initialize Mockito
on Windows: Byte Buddy could not attach to the test JVM. All 27 controls
passed after loading the existing Mockito 5.17.0 JAR as a startup agent
for the local unit task. The experiment and CI configuration are unchanged.
All eight upgrade verifier tests passed. The Maven verifier passed 42
tests with one Windows symlink skip. Actual Maven builds, frozen upgrades,
Boot 4 AOT and Linux native checks remain for the PR.

### CI confirmation for 0.40.0

[PR #45](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/45)
merged as `8ba34068471956155c4265de19a9cc3f97b9c626` without a release.
Its tree matches tested head `a3548138475acaaef31678acf4abab8ea64b7c67`.
All 25 PR checks and the separate [all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52492000305)
passed on the first attempt. Both mapped-port reports identify that head.

[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52491973212)
passed all 19 jobs. The 350-file stage had manifest SHA-256
`a23d26ff74022ffe9ff2eaba3f1a90c592ad74792e74374e5128487720c81858`.
The 161 class files in its ten main JARs matched the 0.39.0 CI build
byte for byte. No catalog sample classes were packaged. All nine JVM
cells passed 264 tests, including all four annotation cases in each cell.
The 27 lock checks, 78 HTTP tests, 26 Maven builds with 132 expected
outcomes, three frozen upgrades and both logging comparisons passed.
Java API and Spring metadata findings matched local review. Boot 4
completed [two native exchanges](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52491973212/job/162392848942).

## Optional lookup tracing in 0.41.0

**No migration required.** The [sample](../example-spring-boot3/samples/traced-reads/README.md)
is application code, not a new starter feature. Keep the existing read
path if tracing is disabled. To adopt the pattern, supply an application
tracer and explicitly carry its context across executor and callback
boundaries. Keep only one owner for the logical span if an agent or
observation bridge already instruments the same operation.

Use the [outcome definitions](observability.md#optional-application-tracing)
when investigating a slow request. Do not turn timeouts into automatic
retries or infer cache effectiveness from these spans. No starter
dependency, configuration key, meter or HTTP response needs to change.

### 0.41.0 local review

Plain submission to an existing worker lost the caller's span. With
explicit propagation, all ten [tracing cases](plan-0.41.0.md#3-prove-behavior)
passed, including a real Hazelcast 5.7.0 client. The report verifier
rejected missing sources, a missing case, a duplicate report and a
skipped case. A separate staged fixture rejected injected OpenTelemetry
API and context dependencies.

The local stage contained 350 files, manifest SHA-256
`eb1b907ba1b256fdece28477126856196ed8736a60c60153dc10be6d8e15e354`.
All 161 class files across ten main JARs matched the **local** 0.40.0
build byte for byte. Java API and Spring metadata findings matched
[PR #45](#ci-confirmation-for-0400). All 28 frozen inputs matched their
pins. Nine staged JVM combinations passed 264 tests and their logging
checks without tracing libraries. The [cost check](../example-spring-boot3/samples/traced-reads/README.md#local-cost-check)
measured a completed future, not cluster or collector latency.

The Java 17 build passed. After explicitly rerunning the three suites
Gradle considered up to date, fresh reports covered 919 module tests
(including 10 tracing and 78 HTTP cases) and 18 example tests. The
meter verifier and mapped-port Docker proof passed. All 27 lock checks
passed with the same local Mockito startup agent as in 0.40.0.
The upgrade verifier passed eight tests. The Maven verifier passed 42
with one Windows symlink skip. Actual Maven builds, frozen upgrade
rehearsals, Boot 4 AOT and Linux native execution remain for PR CI.

### CI confirmation for 0.41.0

[PR #46](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/46)
merged as `36957340877167547ec12b5c8660712681c9abdf` without a release.
Its tree matches tested head `b5aa3c4562445358d391761ff1d44901e25dcfb3`.
All 25 PR checks and the separate manual
[Integration Tests / all-tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52514701420)
passed on the first attempt. Both that run and the
[5.7 baseline](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52514672655/job/162468772764)
executed `tracingTest` and `verifyTracingResults`. Both Docker proofs
identify the tested head. No separate successful tracing report was
uploaded. These runs did not exercise enabled tracing on 5.5 or 5.6.

[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52514672655)
passed 19 jobs. The 350-file stage had manifest SHA-256
`39e84541389311dafd7e2ac9b22a774b708dbb516b67f452610e65dc0cad03b8`.
The 161 class files in ten main JARs matched the 0.40.0 CI build.
All nine ordinary JVM combinations passed 264 tests without tracing
dependencies. The 27 lock checks, 78 HTTP tests, 26 Maven builds with
132 expected outcomes, three frozen upgrades and both logging comparisons
passed. API and Spring metadata findings matched local review. Boot 4
completed [two native exchanges](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52514672655/job/162469377811).

### 0.42.0 development snapshot

No application migration, new property or runtime dependency is needed.
The [tracing suite](../example-spring-boot3/samples/traced-reads/README.md)
now verifies the loaded Hazelcast JAR and resolved OpenTelemetry version.
All ten cases passed locally on each of 5.5.0, 5.6.0 and 5.7.0. The
[JMH experiment](../experiments/lookup-jmh/README.md) is not published.
All 161 class files across ten main JARs matched the local 0.41.0 build;
all 28 frozen application inputs are unchanged. All 264 tests passed
across the nine staged consumer combinations. API and Spring metadata
findings matched PR #46.

### CI confirmation for 0.42.0

[PR #47](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/47)
merged without publication as `519f740c91294d4fdcd61ef8e62af912fcd99652`.
Its tree matches tested head `3b7fb07a9c37ff26a2e9ffa9459e3db899b5609c`.
All 29 checks passed. Both [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52538048550)
and automatic [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52538048523)
ran on that head. Each produced Docker proof. The three Compatibility
tracing reports and the independent 5.7.0 integration report each
contained ten passing tests. All 22 JMH smoke cases passed. A controlled
full run is still needed before drawing performance conclusions.

All 350 staged files matched manifest SHA-256
`6c4560cf37961c63f7d5f9426c3dfd0798e639fc7f8b90ea7319c39a75a7cdad`.
The 161 class files across ten main JARs, API findings and Spring
metadata findings matched PR #46. The nine JVM cells passed 264 tests.
The 26 Maven variants, three frozen upgrades, both logging comparisons,
27 lock tests, 78 HTTP tests and the [Boot 4 native probe](aot-native-decision.md#0420-evidence-and-0430-scope)
passed. This does not certify the starter for general Native Image use.

## 0.43.0 development snapshot

No JVM migration is required for the separate
[Boot 4 Native Image catalog client](../experiments/boot4-native-client/README.md).
Keep existing starter configuration and discovery settings. The recipe's
generated indexes and wiring are private to the experiment, not upgrade
steps or extension points. [C3 remains experimental](aot-native-decision.md#0420-evidence-and-0430-scope)
even after the two CI builds passed. Use the
[separate JVM launch](../experiments/boot4-native-client/README.md#ordinary-jvm-and-fallback)
when native compilation or execution is unsuitable.

### CI confirmation for 0.43.0

[PR #48](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/48)
merged without publication as `6ff2a2b15550efa8002a1c130d9bd11fd75ee7ed`.
Its tree matches tested head `d86ad1139d2ec1fdec8e13ca5e5287d1a7446515`.
All 32 checks passed on the first attempt. [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52555455943)
and [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52555455814)
provided Docker evidence and four tracing reports with ten passes each.
All 22 JMH smoke cases passed. The two independent Linux builds completed
in 5m03s and 4m40s. The [comparison](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52555455943/job/162612612379)
validated both reports and four successful exchanges. Output hashes
differed; these results do not establish byte-for-byte reproducibility.

## 0.44.0 first startup

No dependency, API or configuration migration is required. Boot 2, 3 and
4 keep their existing defaults and property precedence. Check the
[Quick Start](../README.md#quick-start) to run a local member or configure
an external client. The demo member is not a production deployment model.

When the toolkit creates an instance it now logs a warning for each
[listed misplaced key](../README.md#troubleshoot-first-startup), even
when the correct setting also exists. Replace the typo; do not retain
both keys. Warnings use fixed property names, never supplied values.
They do not change binding, add aliases or turn ignored keys into errors.
Existing validation still applies to the effective configuration.

Detection is deliberately narrow: literal property names and lists
starting at index zero in map-backed sources (including YAML) and Spring's
simple command-line source. It skips opaque sources and does not infer a
typo from a normalized environment variable. Client-only keys are not
checked for members. There is no
diagnostic for a supplied instance, mode `none` or the explicit Boot 3
two-client configuration. Check your logging level if warnings are hidden.

The starter JARs now describe client cluster, seed and routing keys.
The shared runtime metadata describes the mode and precedence of shared
cluster and seed settings. These are completion hints, not new defaults.

### CI confirmation for 0.44.0

[PR #49](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/49)
merged without publication as `dec75b6284ee40478d57f039b2762e92f786714a`.
Its tree matches tested head `190ad4321327fe6ba6d9846226fe18f15f811840`.
All 32 checks passed. [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52589902726)
verified 285 tests across nine Gradle cells without skips, 29 Maven
variants and 22 JMH smoke cases. Both independent Boot 4 catalog builds
and their [comparison](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52589902726/job/162732639795)
passed. The [baseline](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52589902726/job/162728384408)
and [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52589902703/job/162728383851)
provided separate Docker evidence. The four tracing reports covered
40 passing tests on the same head.

## 0.45.0 listener cleanup

No migration is required. Earlier versions could leave a listener active
on an application-owned client if its first removal threw during close
or after a late refresh failure. The first destruction now makes one
additional pass over newly failed registration IDs after trying their
siblings. A failed startup rollback already used its first attempt;
destruction gives that ID one further attempt, not two. The original
startup failure stays primary.

Removal is synchronous. With N owned IDs at first destruction there
can be at most N extra calls, not a fixed deadline. A slow provider can
delay other client bindings and meter disposal. A normal `false` result
does not trigger another attempt. Persistent exceptions can leave an
active subscription. A retained count means the removal is unresolved,
not proof that callbacks are still being delivered. A later explicit
registrar destruction can try each retained ID once. There is no
background retry or guarantee of another Spring destruction callback.

Keep the client lifecycle with its owner; never stop a shared client
as a shortcut for removing one subscription. Inspect removal warnings
before replacing a failed context. Even successful removal cannot
recall already dispatched callbacks. Keep handlers idempotent and see
the [runnable example](../README.md#closing-a-listener-context).

### CI confirmation for 0.45.0

[PR #50](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/50)
merged without publication as `fb84b4df54416797c1f5334633252201d403f4d3`.
Its tree matches tested head `7eff349aa2feee90fdb822cf87f6ee1e7360aedf`.
All 32 checks passed. [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52624805053)
verified 321 tests without skips across nine Gradle cells, including
four listener cleanup cases per cell, 29 Maven variants and 22 JMH
smoke cases. Both independent Boot 4 catalog builds passed. Their
[comparison](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52624805053/job/162852244401)
confirmed matching inputs, not byte-identical executables.
The [baseline](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52624805053/job/162848087005)
and [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52624805245)
provided independent Docker evidence. The four tracing reports covered
40 passing tests on the same head.

## 0.46.0 Compact serializer lookup

No migration is required. Previously, building a client or member
configuration in a child context could instantiate an unrelated lazy
Compact serializer from an ancestor and fail on its missing dependency.
The resolver now consults the nearest visible definition. A local
singleton without a definition still hides a same-name ancestor.

Declare the serializer's value type on `@Bean` methods when possible.
Do not rely on eager side effects of unrelated serializers. Raw or
inconclusive metadata may still require bean creation. Errors creating
an eligible bean still propagate. A unique managed proxy retains its
advice; `@Primary` does not break ties. Constructor fallback still
requires a no-argument constructor when no matching bean exists.
See the [parent and child example](../README.md#parent-and-child-contexts).

### CI confirmation for 0.46.0

[PR #51](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/51)
merged without publication as `05ecb9a2d106645e8edd6088aff541020524dff6`.
Its tree matches tested head `dea38db5432333745599abf473f90bdcb82c44e7`.
All 32 checks passed on the first attempt.
[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52649866679)
passed all nine Gradle cells with the two required Compact hierarchy
cases, [Maven consumers](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52649866679/job/162932900314),
22 JMH smoke cases, Boot 4 AOT and both catalog builds with
[independent comparison](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52649866679/job/162935835315).
The baseline and [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52649866479)
passed their Docker checks. Both workflows together retained four
tracing reports for the reviewed head.

## 0.47.0 Near Cache binding

No migration or new setting is required. The default remains disabled.
When a client and a member share configuration, keep all values
convertible even if one of them does not apply the rules.

| Symptom | When it occurs | Action |
|---|---|---|
| An unknown `eviction.policy` prevents startup | Spring binds the shared properties, including for a disabled client or member | Use `LRU`, `LFU`, `RANDOM` or `NONE`, or remove the invalid entry. |
| A negative TTL is rejected | An enabled client applies the rule before customizers | Set a nonnegative TTL. Zero disables expiration by age. |
| Some map reads never hit the local cache | The bound map key no longer contains its wildcard | Use `"[orders-*]"` in YAML and check the effective lookup, not just the input text. |

The switch does not disable user customizers. An enabled member-side
map setting is independent of these client rules. See the
[tested YAML and troubleshooting example](../README.md#which-maps-use-the-near-cache).

### CI confirmation for 0.47.0

[PR #52](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/52)
merged without publication as `ca3a37746793fad4931269283ac85f1bf19e813a`.
Its tree matches tested head `2c8dd59377f9cdb6af894688e2adb3d1ec28215a`.
All 32 checks passed on the first attempt.
[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52715459705)
verified 357 tests across nine Gradle cells without skips, including
both Near Cache cases per cell. Maven consumers, 22 JMH smoke cases,
Boot 4 AOT and both native builds with
[independent comparison](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52715459705/job/163150997582)
passed. The baseline and
[Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52715459701)
provided separate Docker proof. The four tracing reports contained
40 passing tests on the same head.

## 0.48.0 Member ownership and recovery

- Check the final member name after customizers. The default starter
  now rejects a collision even without map declarations. Use distinct
  names within the JVM or [supply a borrowed bean](production-member-mode.md#member-ownership).
  Direct calls to the runtime factory retain their existing reuse rules.
- A client disconnected before monitoring began can now make readiness
  fail even when the previous member list is still available. Keep
  [liveness separate](actuator-operations.md#passive-http-contract-tests).
- Retry a failed [Hibernate metrics bind](micrometer-compatibility.md#hibernate-registration)
  explicitly. Do not bind the same registry concurrently or assign the
  same meter IDs to independent statistics sources.

## 0.49.0 Tenant catalog and reader outage

No runtime migration is required. The [example](../example-spring-boot3/samples/cache-catalog/README.md)
keeps its versioned String keys and caches separate from the scalar
sample. Applications adopting it should coordinate the switch, drain
old writers, refill from the tenant-aware source and avoid legacy
fallback. Check rollback isolation before reverting. Never treat a
reconnect event as proof that a missed invalidation has been applied.
Use bounded uncached IMap reads for the strict route and distinguish
absence from offline, timeout and admission failure.

## 0.50.0 Read freshness

No migration or new default. If a reader must not return a local copy
after a missed update or deletion, audit **all** matching rules on its
actual client, including wildcards and late customizers. Check the
injected IMap, not just the writer. Use a separate application-owned
client only when the same map also needs a cached path. Keep the
uncached path on failure and during rollback. Do not clear the shared
map to refresh one client. For tolerant reads, measure refill load and
latency before choosing a positive local TTL. See the [decision table](../example-spring-boot3/samples/cache-catalog/README.md#choose-a-read-route).

## Compact evolution

Run `checkCompactEvolution -Pboot=3` in the upgrade experiment with the
same verified repository and digest as the direct upgrade. The client
fixture is compiled once against 0.55.0. Six JVMs use one type name and
one model-free Hazelcast 5.7.0 member. The member inspects GenericRecord
fields and write counts after each phase. See `build/evolution/report.json`
under the experiment.

For an additive field, deploy tolerant readers first. The new reader
uses "legacy" only when label is absent. An old reader sees the updated
revision without erasing label, but an old writer replacing the value
loses label. Stop such writes or preserve the unknown data separately
before rollback. A STRING revision must fail in the INT32 reader: use a
new field or type and migrate the data before switching readers. This
is a serializer example, not automatic unknown-field preservation or a
server upgrade.

## Member upgrade boundary

Do not use the client matrix as permission to mix server minors.
[Hazelcast rolling upgrades](https://docs.hazelcast.com/hazelcast/5.7/maintain-cluster/rolling-upgrades)
require Enterprise for the minor transitions tested here. Keep the
cluster homogeneous while upgrading the application. For Community,
plan a separate replacement cluster and a verified data migration or
a maintenance window with a tested restore. Do not stop the only
in-memory copy of production data.

Run `checkMemberBoundary -Pboot=3` alongside the direct experiment.
Separate Java 17 processes exercise 5.5.0 -> 5.6.0 and 5.6.0 -> 5.7.0.
Only explicit edition/version rejection counts, not a timeout or joiner
mismatch. The original seed must retain its UUID, port and data. A peer
of the original version must then join, read the sentinel, write its UUID
and leave. Inspect `build/members/report.json`. This is not a test of
Enterprise, persistence, mixed patches, or uninterrupted failover.

## Independent reconnect control

The [catalog outage scenario](../example-spring-boot3/samples/cache-catalog/README.md)
uses three distinct clients. Only the cached reader is isolated. The
writer changes one tenant's keys while an independent uncached reader
checks the acknowledged state. For each key, fresh, stale and unavailable
counts must exactly partition post-reconnect samples. CONVERGED requires
three consecutive matching pairs. NOT_CONVERGED is a valid observation,
not proof of safety. One local 5.7.0 run observed 135 stale reads per key
and no unavailable reads in the 15-second window. Without local TTL,
stale hits and spontaneous convergence are observations, not required
outcomes. No defaults changed.

Invalidation can be missed during disconnection even when enabled.
Keep strict IMap reads on the uncached client from the first request,
including after reconnect and during rollback. Verify the actual reader
has no matching exact or wildcard Near Cache rule after late customizers.
Never fall back to cached results or report unavailability as absence.
Do not use readiness or reconnect as a freshness signal. For tolerant
IMap reads, keep invalidation enabled and evaluate a positive local TTL
against refill cost. Age starts at local insertion; neither TTL nor
max idle gives a freshness deadline from a write or reconnect, and max
idle alone cannot bound a hot key. These checks do not qualify JCache
or imply automatic clearing or failover.

Keep the reconnect observation separate from the
[connected expiry controls](../example-spring-boot3/samples/cache-catalog/README.md#check-the-expiry-evidence).
A second accepted TCP connection is not a disconnect verdict: the count
does not identify the original connection or say whether it survived.
To credit expiry on a continuously connected reader, require the
original relay pair through the final direct reads and corroborating
reader and writer lifecycle history. A lost or ambiguous original pair
blocks attribution even if subsequent reads match and the UUIDs are
unchanged.

## Application migration drill

Run the [direct and retained checks](#direct-upgrade-and-cold-rollback)
and the three rebuilt examples via the unsigned final-payload rehearsal
on one revision and manifest. Review each Boot line separately. Keep
Java 17, the Boot version, cluster and serializers fixed for this move.

1. Save the original binary, dependency graph, configuration and a recovery
   source. Stop on any unreviewed API or configuration difference. A
   toolkit-only switch from 0.55.0 needs no new setting in these fixtures.
2. Run the unchanged client on the new graph. Check the bound client
   address, instance mode, JCache ownership, Spring delegation and read
   back the Compact update. Close the context before changing settings.
3. In the disposable fixture only, retry the same candidate with
   `hazelcast.toolkit.spring-cache.mode=invalid-migration-mode`. Require
   a binding failure on that exact property, no remaining client or
   member in the application JVM and no mutation of the remote cache.
   Look for `failedMigration: invalid-cache-mode:rejected:closed` in
   the positive sequence's candidate result. A generic crash is a failure.
4. Restore the original graph and valid configuration in a fresh JVM.
   Check the updated record and untouched control through both cache APIs
   on the same member. Do not repair state by refilling it.
5. Check the separately rebuilt Boot 2, 3 and 4 examples, their dependency
   origins and lifecycle reports before returning traffic. A starter
   major change, custom serializer conversion or server replacement is a
   separate application migration, not covered by this rollback.

## Stage D assessment

Use the final-payload rehearsal to review one candidate, not a collection
of unrelated green runs. Match the baseline descriptor and candidate
module hashes in the direct API comparison. Inspect retained configuration
failure and recovery, both member boundaries, all Compact phases and the
per-key reconnect counts (update followed by deletion). A successful
unsigned rehearsal does not qualify a signed bundle or close Stage D. See the [assessment](stage-d-assessment.md).
