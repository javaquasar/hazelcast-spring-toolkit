# Upgrade From Hazelcast Toolkit 0.17.0

Start with a toolkit-only change. The Boot 3 example keeps Java 17,
Spring Boot `3.5.7`, Hazelcast `5.7.0`, and the same packaged configuration.
Its rehearsal compiles the consumer against published `0.17.0` and runs it
first on that version, then on locally staged `0.27.0-SNAPSHOT`. The snapshot
is a local candidate, not a Maven Central release.

In a disposable Gradle consumer with the matching Boot and Hazelcast
dependencies and a verified local staging repository, the version change is:

```diff
-implementation 'io.github.javaquasar:hazelcast-toolkit-spring-boot3:0.17.0'
+implementation 'io.github.javaquasar:hazelcast-toolkit-spring-boot3:0.27.0-SNAPSHOT'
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
rehearse the Boot 3 example:

```bash
set -euo pipefail
./gradlew clean stageCompatibility
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew apiCompatibilityFixtures metadataFixtures apiCompatibilityReport metadataReport \
  "-PexpectedManifestDigest=$digest"
./gradlew -p experiments/upgrade checkUpgrade \
  "-PtoolkitStagingRepo=$PWD/build/development-repo" \
  "-PexpectedManifestDigest=$digest" "-PreleaseVersion=0.27.0-SNAPSHOT" '-Pboot=3'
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
