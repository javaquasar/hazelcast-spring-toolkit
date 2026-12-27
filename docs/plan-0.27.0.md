# 0.27.0 plan: upgrade an existing consumer from 0.17.0

**Status: merged in PR #32, CI passed, not released.** See the
[local evidence](upgrade-guide.md#0270-local-review) and
[CI confirmation](upgrade-guide.md#ci-confirmation-for-0270). Base: main `9e62937` after
[PR #31](actuator-operations.md#ci-confirmation-for-0260). This addresses
the upgrade guide and existing application checks in the
[1.0 criteria](roadmap-to-1.0.md#100--release-criteria).

## Decision

Can an application compiled against the last confirmed publication
start and perform the same work with the candidate toolkit, without
recompilation or changes to its configuration? Compile one small consumer
per Boot line against 0.17.0. Run the exact same application and test
bytes twice, in separate JVMs. Change only the toolkit runtime artifacts.

Deliver a reproducible check and a user-facing upgrade guide. Do not
change production code, defaults, dependencies shipped to applications,
supported combinations or deprecation policy to make an example pass.
A real incompatibility needs a separate fix or migration decision.

This is a cold restart with fresh test data, not a rolling cluster upgrade,
a serialized-data migration or a guarantee for every application. It
does not certify mixed Hazelcast versions, shaded applications, alternate
class loaders or an upgrade to a different Boot line.

## Evidence at planning time

- The [registry](release-registry.md) identifies 0.17.0 at `b219b94` as
  published. The ten cached JAR/POM pairs matched the
  [reviewed pins](../gradle/api-baseline.json). All 350 entries listed
  in the [0.26.0 local manifest](actuator-operations.md#0260-local-review)
  matched their file digests. Neither result verifies a future candidate.
- Offline Gradle resolution of the three example `testRuntimeClasspath`
  graphs, first with published 0.17.0 and separately with locally staged
  0.26.0-SNAPSHOT, selected Boot 2.7.18, 3.5.7 and 4.0.0 respectively
  and Hazelcast 5.7.0 in both sets. This does not prove equality of every
  transitive dependency or launch any old binary.
- The example `src/main` trees are unchanged between those revisions.
  Six toolkit production files changed, covering client routing, the
  routing diagnostic, JCache provider selection and Boot 4 listener
  registration. The [Java API check](java-api-compatibility.md) cannot
  prove those runtime behaviors. The [consumer grid](compatibility-matrix.md)
  rebuilds applications against the candidate. Keep both checks.

## Work slices

### 1. Demonstrate a false pass

Start with [the Boot 2 smoke test](../example-spring-boot2/src/test/java/io/github/javaquasar/hazelcast/toolkit/example/boot2/ExampleSpringBoot2LegacyNativeCacheSmokeTest.java).
It specifies native cache mode both in YAML and in a higher-priority
test property. In a separately hashed disposable fixture remove only
the YAML setting. Keep its explicit expected digest and results outside
the normal comparison. Never bypass verification of the original. Show
that the override can hide the change, then require the new probe to
fail for the missing native manager. Do not edit the checked-in profile,
or accept a startup failure for an unrelated reason as proof.

Separately, feed the comparison two successful baseline runs mislabeled
as baseline and candidate. The origin check must fail even when their
observations are identical. A version printed by the harness is not
evidence of which classes the JVM loaded.

### 2. Compile once, launch twice

Use an isolated verification build under `experiments/upgrade/` following
the [Boot 4 experiment](../experiments/boot4-aot/README.md) for staging
and task isolation. No dependency from a published project to the
experiment. Keep the existing consumer tasks unchanged.

1. Pin the relative paths and SHA-256 of the baseline example main sources
   and resources from `b219b94`. Compare the complete inventory, including
   additions, using Git blob contents rather than platform-specific checkout
   line endings. Materialize those verified bytes for compilation and
   packaging. A shallow checkout can use the current blobs and a reviewed
   manifest without fetching the historical release. Test equivalent LF
   and CRLF checkouts and reject a substantive change. If examples
   evolve, preserve a reviewed fixture rather than moving the baseline
   silently. Do not run Gradle scripts from an old revision.
2. Reuse [verified inputs](../scripts/api_inputs.py) for the published
   JARs and POMs and the one unsigned stage, including its externally
   supplied manifest digest. Resolve published inputs independently of
   staging. Restrict candidate toolkit coordinates to the staging repository.
   Use separate configurations, not the existing global staging switch
   for both versions. Verify the actual compile and runtime files, not
   just a dependency report or the set of all ten available modules.
3. Compile the application and its new probe once per Boot line with
   Java 17 and only the verified 0.17.0 toolkit on the compile classpath.
   Package application, probe and profile resources once. Hash the output
   before both runs. Compare packaged bytes exactly without normalizing
   line endings. Neither launcher may recompile or consume the normal
   example project's build outputs. Keep harness-only dependencies such
   as JUnit and test helpers out of the application artifact.
4. Launch a baseline control and then the candidate in distinct JVMs
   with the same application, probe, profile, Java, external dependencies
   and classpath order. Use the same toolkit module slots with the
   corresponding verified version. Compare resolved non-toolkit coordinates
   and file hashes; report dependency drift separately instead of masking
   it with a forced substitution. Reject project outputs, missing or
   duplicate modules, other starters, loose classes and injected JARs.
5. Check loaded class origins in both processes using the
   [consumer origin checks](../gradle/consumer-origin/java/ConsumerOriginTest.java)
   as a pattern. Cover each selected toolkit module and the Boot and
   Hazelcast entry points. Cross-check runtime origins with the expected
   graph, version and digest. Require the candidate version even when
   some module bytes are identical. Do not require every JAR to differ.

### 3. Assert application behavior

All pairs use Java 17 and Hazelcast 5.7.0. Use a fresh loopback cluster
per process, random names, ephemeral ports, disabled discovery, finite
connect and process timeouts and explicit teardown. Allow only documented
fixture overrides for isolation, timeouts and test database identity.
Do not override cache mode, routing, health, listener or L2 settings.

| Boot | Frozen application inputs | Required observations in both launches |
|---|---|---|
| 2.7.18 | [legacy-native-cache](../example-spring-boot2/src/main/resources/application-legacy-native-cache.yml) | Start a real client against a fixture member. Resolve the native Spring cache manager and a separate JCache manager bound to that client. Write through Spring Cache and verify the corresponding map on the member. |
| 3.5.7 | [application.yml](../example-spring-boot3/src/main/resources/application.yml) plus [jcache](../example-spring-boot3/src/main/resources/application-jcache.yml) | Verify single-member routing from the legacy client setting, Spring and Hibernate sharing the expected JCache manager, a Compact round trip and a bounded map listener event. Use a mock web context, not a publicly listening service. |
| 4.0.0 | [application.properties](../example-spring-boot4/src/main/resources/application.properties) | Start the configured member. Verify strict policy binding and healthy startup, JCache ownership and a Hibernate L2 hit after a repeat read in another transaction. Check ordinary JVM listener delivery and removal using a probe-owned annotated bean and a live observer. |

Check active profiles and the winning property source, not just effective
values. On Boot 3, `hazelcast.toolkit.hibernate.l2.region-factory` must
come from `application-jcache.yml`. Omit profile activation in a negative
control: the origin assertion must fail even though `JCACHE` is the default.
On Boot 4, verify `hazelcast.toolkit.health.require-data-member=true`
comes from the packaged resource and binds to the toolkit properties.
An `UP` result with a data member does not prove lite-only refusal. Keep
that behavior in the [dedicated HTTP suite](actuator-operations.md#passive-http-contract-tests),
not among the historical parity claims.

Reuse the [Boot 3 assertions](../example-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/example/boot3/AbstractExampleSpringBoot3SmokeTest.java)
and [Boot 4 transaction sequence](../example-spring-boot4/src/test/java/io/github/javaquasar/hazelcast/toolkit/example/boot4/ExampleSpringBoot4SmokeTest.java)
as references, not candidate-compiled tests. Do not use the Boot 2
proxy infrastructure for live cache reads. For Boot 4, verify removal
while the instance is still usable in a separate borrowed-instance
control; disappearance after member shutdown is not evidence of removal.
Do not invoke the active Near Cache endpoint or legacy MVC diagnostics.

Require each expected outcome independently before comparing the two
results. Compare stable facts, not raw logs, timestamps, ports, random
names or absolute cache statistics. For asynchronous events wait for
a unique correlation value with a deadline. Verify shutdown and resource
ownership even after assertion failures. Never call global shutdown.

### 4. Write the upgrade guide

Create `docs/upgrade-guide.md`, linked from the README and compatibility
matrix. Start with one tested example of changing the toolkit version
while keeping Boot and Hazelcast fixed. Label a snapshot as local only.
Include Gradle and Maven dependency inspection commands, a checklist for
staging, expected observations and a rollback to the previous complete
application dependency set. Do not promise that rollback restores data.

- Explain shared cluster and seed settings versus legacy fallbacks, the
  difference between Spring Cache and Hibernate L2, and the ownership of
  a single supplied instance. Distinguish unchanged behavior from changes
  in underlying provider implementation. Link the
  [configuration gaps](configuration-compatibility.md) and the precise
  [5.6.0 exclusion](compatibility-matrix.md#selecting-an-older-runtime).
  Keep changes of Hazelcast version separate from the upgrade rehearsal.
- Provide compile-tested examples for the deprecated
  `CompactClassesScanner` and `CompactScanResult` (since 0.9.0, not marked
  for removal). No forced rewrite or removal date. For discovery, show
  `ClassScanner.findAnnotated(root, HzCompact.class)` with
  `ReflectionsClassScanner`. It includes explicitly serialized classes;
  it is not the reflective-only result of `scanCompactSchemas()`.
  For registration, show `CompactClientConfigSupport.registerCompactTypes`
  on a `SerializationConfig` before startup. Use one reflective type and
  one explicit serializer. Verify both, including the legacy result split.
  Distinguish standalone construction from Spring-managed resolution.
- Link the [meter](micrometer-compatibility.md) and [HTTP checks](actuator-operations.md#passive-http-contract-tests)
  as candidate checks, not historical comparisons. Keep
  [multiple clusters](multi-cluster-decision.md) and [AOT/native](aot-native-decision.md)
  outside the supported upgrade path.

## Verification and merge gates

Add three paired jobs to the [compatibility workflow](../.github/workflows/hazelcast-compatibility.yml),
each consuming the same `stage` output. Check out the exact PR head.
Cover the new experiment, fixture inputs and validation scripts in the
path filters. Require six successful primary launches, not just three
green tasks. A missing, skipped, timed out or failed baseline blocks
comparison; it is not a candidate regression. A failed candidate on a
passing control blocks the PR until explained. Never silently retry.

Local verification from the repository root (Bash, Java 17):

```bash
set -euo pipefail
./gradlew clean stageCompatibility
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew apiCompatibilityFixtures metadataFixtures apiCompatibilityReport metadataReport \
  "-PexpectedManifestDigest=$digest"
./gradlew -p experiments/upgrade checkUpgrade \
  "-PtoolkitStagingRepo=$PWD/build/development-repo" \
  "-PexpectedManifestDigest=$digest" "-PreleaseVersion=0.27.0-SNAPSHOT"
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
./gradlew :toolkit-spring-boot{2,3,4}:httpTest --no-build-cache
python -B scripts/check_http_tests.py
python -B scripts/check_meter_tests.py
git diff --check
```

Include the scanner examples and negative controls in `checkUpgrade`.
Test a missing resource, shadowed configuration, changed consumer bytes,
a stale or incomplete report, a mixed toolkit graph and external version
drift. Require failure at the intended check. Archive sanitized results
per Boot line: revision, stage digest, application and profile hashes,
ordered runtime inventory, scenario names, outcomes and failure phase.
Do not archive dependency binaries, raw configuration or application data.

Retain the [nine consumers](plan-0.19.0.md#execution-and-release-boundary),
the Boot 4 minimal profile, AOT checks and the separate
[all-tests workflow](../.github/workflows/integration-tests.yml) on the
same head. Record actual counts, skips and retries. Do not count the
nine rebuilt combinations as nine binary upgrade checks.

## Ownership and delivery

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator owns
the paired launcher, classpath checks, per-run result format, Gradle,
CI and final verification. After the first baseline proof, assign two
`gpt-6.2-sol` workers at medium effort disjoint files: one owns the
three application probes; the other owns the guide, scanner examples
and README links. Only the coordinator runs Gradle. Use an independent
`gpt-6.3-astra` reviewer at high effort for classpath contamination,
false passes and migration claims. A read-only `gpt-6.2-sol` monitor at
low effort follows the later PR by exact SHA.

Keep provenance controls, application probes, documentation and CI
separately reviewable. Only during implementation set
`0.27.0-SNAPSHOT` and update [unreleased notes](unreleased.md).
Follow the [hybrid strategy](release-publishing.md#hybrid-release-strategy).
No tag, release branch, registry entry, signing or publication.
