# 0.28.0 plan: restore application logging on Spring Boot 2

**Status: merged in PR #33, not released.** See the
[compatibility decision and CI results](upgrade-guide.md#ci-confirmation-for-0280),
the [Boot 2 migration](upgrade-guide.md#boot-2-logging) and the
[local review](upgrade-guide.md#0280-local-review).
Base: main `8d32901` after
[PR #32](upgrade-guide.md#ci-confirmation-for-0270). This is a development
milestone under the [roadmap](roadmap-to-1.0.md#0280--application-logging),
not a publication request.

## Decision

A Gradle application using the Boot 2 starter, the ordinary Boot 2.7.18
platform and its default logging starter should receive toolkit log events
without forcing a dependency or installing another backend. Prove this
with a real toolkit event. A healthy application and two matching upgrade
runs previously hid the same missing output.

Fix only the Boot 2 starter's dependency paths if the checks below pass.
Keep Boot 3, Boot 4 and independent library users on their existing
contracts. The application owns the backend, configuration, levels and
appenders. Do not change production logging calls, introduce a provider,
change Hazelcast logging defaults or make log wording public API.

## Evidence and risk

The [0.27.0 local review](upgrade-guide.md#0270-local-review) observed a
no-op SLF4J factory on both the published 0.17.0 and local 0.27.0 Boot 2
upgrade classpaths. This is not a new regression in 0.27.0. On Java 17,
Gradle 8.14, the staged examples resolved the following `runtimeClasspath`
versions. Each uses a normal platform, not an enforced platform.

| Boot | SLF4J API selected | Logback Classic | Expected API after the change |
|---|---|---|---|
| 2.7.18 | 2.0.16 instead of the platform's 1.7.36 | 1.2.12 | 1.7.36 |
| 3.5.7 | 2.0.17 | 1.5.20 | 2.0.17 |
| 4.0.0 | 2.0.17 | 1.5.21 | 2.0.17 |

[Core](../toolkit-core/build.gradle) and [scan API](../toolkit-scan-api/build.gradle)
export `slf4j-api`. [The Reflections scanner](../toolkit-scan-reflections/build.gradle)
and [metrics](../toolkit-metrics-spring/build.gradle) request it at runtime.
All four use the shared [2.0.16 property](../gradle.properties). A temporary
`-Pslf4jVersion=1.7.36` experiment on project dependencies selected the
expected API versions above on both runtime and test runtime graphs.
This was dependency resolution only, not a staged fix or a logging test.

**Reject a global downgrade.** Local `javap` inspection found
`Logger.atInfo()` in 2.0.16 but not 1.7.36. A caller relying on an exported
dependency can lose source compatibility or fail at linkage even when
the [toolkit API report](java-api-compatibility.md) has no findings.
Do not change the shared version, remove the existing API exports, edit
the published baseline locks or substitute an example-only fix.

## Work slices

### 1. Prove lost output first

Before editing dependencies, run the new probe against the unchanged
0.27.0 stage (or a control built from the same commit). Keep the control
separate from the future candidate stage. Record the module paths with
`dependencyInsight`, the selected API, Logback Classic and Core, loaded
factory and event count. Require a reproducible Boot 2 failure caused by
NOP or missing delivery, not by an unavailable repository, compiler error
or startup exception. Compare the modern starters as positive controls.

- Use a small Java 17 probe in the existing [consumer verification
  build](../gradle/consumer-compatibility.gradle). Launch a fresh JVM with
  the example's actual main runtime, separate from Gradle, JUnit and test
  dependencies. Repeat on the test runtime. Keep probe classes separate;
  never add another SLF4J API, binding or implementation for the probe.
  Verify both the runtime inventory and class origins. A Gradle test
  worker's own logger is not application evidence.
- Check the active factory is the expected Logback context. Check one
  binding on Boot 2 and one provider on Boot 3/4, using the mechanism for
  that line. Reject a no-op, duplicate or wrong provider, shadowed API
  classes and mismatched Logback versions. Check an application marker
  and a real event from [CompactClientConfigSupport](../toolkit-runtime/src/main/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/compact/CompactClientConfigSupport.java).
  Supply a deterministic scanner returning one annotated fixture and a
  unique nonempty scan root. Empty discovery returns before logging.
- Capture the event in memory on the expected logger, correlate its argument
  with the unique root, and require exactly one matching INFO event. Do
  not match the whole message or rely on stderr warnings. Also check the
  configured console output for the unique application marker in the
  default setup. Do not install a substitute root logger or force INFO.
  Detach and stop any test appender even on failure. Include a negative
  fixture where startup succeeds but the event is missing.
- Exercise the actual Boot startup path as well. A raw SLF4J main method
  alone does not test Boot's logging initialization. Use a minimal
  non-web Spring application without toolkit auto-configuration for the
  isolated probe; use the existing full example smoke tests for real
  startup, with an assertion after context initialization. Do not edit
  the frozen example main sources or resources.

### 2. Limit the dependency change to Boot 2

Prototype the change in [toolkit-spring-boot2/build.gradle](../toolkit-spring-boot2/build.gradle).
Exclude only `org.slf4j:slf4j-api` along all five sibling edges: core,
runtime, scan-reflections, metrics-spring and spring-common. Retain their
current scopes. Supply a normal, non-strict 1.7.36 API dependency on the
starter so compile and runtime consumers still receive the facade.
A lower direct request alone loses to the existing transitive requests.
Do not exclude the whole SLF4J group, force dependency resolution or add
a runtime backend to any toolkit publication.

Review all ten staged POMs and Gradle module descriptors, especially
the Boot 2 API and runtime variants. Check exclusions, scopes, coordinates
and effective resolution. Test Gradle metadata and a POM-only resolution
that disables Gradle metadata redirection. Neither proves Maven behavior;
only report Maven results if a separate Maven consumer actually ran.
Check for accidental changes in unrelated modules and packaged test code.

### 3. Protect applications outside the default path

| Case | Required evidence |
|---|---|
| Default Boot 2 starter | The existing example needs no forced version. Compile, runtime and test graphs agree on the API. The default logger delivers both events. |
| Boot 3 and 4 | Existing versions remain selected and both events arrive. Keep Boot 4 minimal coverage separate, without adding optional integrations. |
| Boot 2 plus a direct scanner or core | Resolve each separately. A direct edge can restore 2.0.16 outside the starter exclusions. Detect the mismatch and test an explicit application-side alignment for this configuration. Do not count the aligned run as the default fix. |
| Standalone core and scan-api | For each module alone, no Boot BOM or explicit SLF4J dependency, compile a tiny `Logger.atInfo()` caller against verified 0.17.0. Execute the same bytes with the candidate and recompile against it. Check the API origin and 2.x selection. This is linkage evidence, not provider evidence. |
| Existing Boot 2 caller using SLF4J 2 methods | Compile the same call on the historical starter graph, then run and recompile against the natural candidate graph. Record loss of fluent methods as a compatibility decision, not a passing upgrade. |

A restored 1.7 default cannot also provide the 2.x fluent API. If the
last case fails, **require explicit maintainer acceptance before merging
the dependency change**. Document affected callers and a tested migration:
use the common API with the Boot 2 default stack, or retain an explicitly
managed compatible API and provider in the application. Do not recommend
adding a second backend. Do not claim support for an untested alternative.
If the trade-off is rejected, retain the current published dependency
contract and offer a verified, opt-in application recipe instead. Report
the default defect as unresolved in that case.

### 4. Keep the binary upgrade check honest

The [upgrade build](../experiments/upgrade/build.gradle) directly requests
`scan-reflections` on all lines. Its Boot 2 classpath can therefore keep
2.0.16 even after a starter-only fix. Preserve this historical control
and its scope. The [runner](../experiments/upgrade/upgrade.py) must still
reject every external version or digest difference in the original pairs.
Do not add an SLF4J exception to `compare_graphs`, change historical pins
or claim that the old pair proves the new default.

Separately, rehearse a Boot 2 application using just the starter as the
toolkit entry point. Resolve both natural graphs independently, show
the old and new logging outcomes and inventory the change. Reuse a
baseline-compiled probe restricted to the common API; confirm identical
probe bytes and unchanged Boot, Hazelcast, Logback and other external
artifacts. Expect only the SLF4J API transition, with recorded coordinates
and file hashes, in this separate check. An unexpected extra difference
blocks attribution. Do not compile the new logging probe against a
candidate-only API or use the old NOP result as a success criterion for
the candidate.

### 5. Integrate and document

Wire the default logging check into `qualifyConsumer` for the nine existing
staged combinations. Require individual fresh results for the selected
line and stage, reject absent, duplicate, stale and skipped evidence,
and retain the [5.6.0 exclusion](compatibility-matrix.md#selecting-an-older-runtime)
only where it already applies. Run the separate standalone, POM-only
and migration cases once on 5.7.0. Reuse the single stage in
[Hazelcast Compatibility](../.github/workflows/hazelcast-compatibility.yml).
Cover new inputs in workflow filters. Keep reports small: revision,
manifest digest, selected versions, origin hashes, factory, event counts,
outcome and failure phase. No raw application output or local paths.

During implementation only, set `0.28.0-SNAPSHOT`, update
[unreleased notes](unreleased.md), [the matrix](compatibility-matrix.md)
and [the upgrade guide](upgrade-guide.md). Keep the 0.27.0 findings as
historical evidence. Document how to inspect dependency paths and identify
a NOP factory, the direct-module exception, application-owned logging and
the accepted migration or fallback. Do not advertise a released fix.

## Verification and delivery

Use Java 17 and a clean stage. From the repository root in Bash, run
through the first loop on both revisions. Save the control evidence
before cleaning and continue with the full gates on the candidate only.

```bash
set -euo pipefail
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
[[ "$version" == *-SNAPSHOT ]]
./gradlew clean stageCompatibility
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
staged=(-PusePublishedToolkit=true -PtoolkitStagingRepo=build/development-repo -PverifyConsumer=true)
for cfg in compileClasspath runtimeClasspath testRuntimeClasspath; do
  ./gradlew :example-spring-boot2:dependencyInsight --configuration "$cfg" \
    --dependency org.slf4j:slf4j-api "${staged[@]}"
done
[[ "$version" == 0.28.0-SNAPSHOT ]]
./gradlew :example-spring-boot{2,3,4}:verifyLogging "${staged[@]}"
for pom in false true; do
  ./gradlew -p experiments/upgrade checkLoggingCompatibility "-PloggingPomOnly=$pom" \
    "-PtoolkitStagingRepo=$PWD/build/development-repo" \
    "-PexpectedManifestDigest=$digest" "-PreleaseVersion=$version"
done
./gradlew apiCompatibilityFixtures metadataFixtures apiCompatibilityReport metadataReport \
  "-PexpectedManifestDigest=$digest"
./gradlew -p experiments/upgrade checkUpgrade \
  "-PtoolkitStagingRepo=$PWD/build/development-repo" \
  "-PexpectedManifestDigest=$digest" "-PreleaseVersion=$version"
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
./gradlew :toolkit-spring-boot{2,3,4}:httpTest --no-build-cache
python -B scripts/check_http_tests.py
python -B scripts/check_meter_tests.py
for hz in 5.7.0 5.6.0 5.5.0; do
  args=()
  if [[ "$hz" != 5.7.0 ]]; then args+=("-PconsumerHazelcastVersion=$hz"); fi
  ./gradlew :example-spring-boot{2,3,4}:qualifyConsumer "${staged[@]}" "${args[@]}" --rerun-tasks
done
git diff --check
```

The per-example `build/logging/report.json` files record the latest
main and test observations. Each CI matrix job archives its own copy.
The [starter migration build](../experiments/upgrade/build.gradle)
writes separate reports to `experiments/upgrade/build/logging/{module,pom}/report.json`.
The module report also includes the standalone and Boot 2 linkage cases.
An expected linkage failure makes the test pass only when its specific
diagnostic and runtime error match. The application remains incompatible.
Do not upload the neighboring local input files or raw logs.

Also require the new focused controls, [Boot 4 JVM, AOT JVM and Linux
native checks](../experiments/boot4-aot/README.md), release tooling,
CodeQL and [all-tests](../.github/workflows/integration-tests.yml) on
the same PR head. Compare actual counts with the 0.27.0 evidence; report
new cases, skips, reruns and blocked environments separately. A failed
baseline, unexplained linkage loss or unreviewed compatibility trade-off
blocks the merge. No tag, registry change, signing or upload.

## Ownership and follow-ups

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator owns
dependency declarations, Gradle and CI wiring, evidence and all Gradle
runs. Assign two `gpt-6.2-sol` medium workers disjoint tasks: event probes
and their negative controls; standalone linkage and migration fixtures.
After integration use `gpt-6.3-astra` high for independent API and false-pass
review. A read-only `gpt-6.2-sol` low monitor follows the later PR by SHA.

Keep two CI issues from [PR #32](upgrade-guide.md#ci-confirmation-for-0270)
out of this milestone:

- In a separate reliability PR, test two loopback members with distinct
  ephemeral ports held concurrently, separate identities and sequential
  clients. Exercise partial startup, cancellation, cleanup and resource
  use in the [AOT harness](../experiments/boot4-aot/src/main/java/probe/Harness.java).
  Retain the [two-endpoint assertion](../experiments/boot4-aot/native-smoke.sh);
  do not rely on fixed ports or retries to prove isolation.
- Record cache hits, affected coordinates and timing if HTTP 429 recurs.
  Only trial lower matrix concurrency if contention is supported by
  evidence. Keep all nine combinations and do not retry failed assertions.
