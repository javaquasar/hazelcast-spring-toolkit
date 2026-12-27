# 0.29.0 plan: Maven starter consumers

**Status: merged in PR #34, not released.** See the
[CI results](upgrade-guide.md#ci-confirmation-for-0290).
Base: [PR #33](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/33),
`2487a3b764b725c9735076f9ea408bc2037ecd74`. See the
[local review](upgrade-guide.md#0290-local-review). This is a development
milestone, not a publication.

## Question and evidence

Can a Maven application declare the documented starter, start the toolkit
through Boot auto-configuration and receive its log events? The
[README](../README.md) lists Maven coordinates. The [0.28.0 checks](upgrade-guide.md#ci-confirmation-for-0280)
tested POMs with Gradle, which does not establish what Maven selects.
There is no tracked Maven application at the base revision.

Use Java 17 and one Maven 3.9.11 installation. Read the Boot versions
from [gradle.properties](../gradle.properties) and test these three cases:

| Profile | Boot BOM | Hazelcast and hazelcast-spring | Expected SLF4J / Logback classic and core |
|---|---|---|---|
| boot2 | 2.7.18 | 5.7.0 | 1.7.36 / 1.2.12 |
| boot3 | 3.5.7 | 5.7.0 | 2.0.17 / 1.5.20 |
| boot4 | 4.0.0 | 5.7.0 | 2.0.17 / 1.5.21 |

These are the expected versions. The locally cached
Boot 2.7.18 and 4.0.0 BOMs specify Hazelcast 5.1.7 and 5.5.0 respectively.
Import the Boot BOM and explicitly manage both Hazelcast artifacts in
the application POM. Do not rely on overriding an imported BOM property.
Leave logging to Boot. Maven dependency management may mask the historical
Boot 2 problem; do not require a NOP result on 0.17.0 or infer that the
[fluent caller migration](upgrade-guide.md#boot-2-logging) is unnecessary.

## 1. Start with failures that a green build can hide

Add tests for the verifier before accepting any positive report. Each
case must fail for the specified reason, not because Maven is offline.

- On a working application, suppress only toolkit INFO. Keep a successful
  context startup and application marker. Reject the missing toolkit event.
  Separately disable toolkit auto-configuration and require a missing-bean
  diagnostic even if the standalone logging probe still passes.
- Replay a previous success with the wrong run ID, profile, version or
  manifest digest. Reject a zero exit with no fresh report. Reject an
  aggregate missing one profile or containing two copies of another.
- In disposable fixtures substitute a POM, swap a JAR, remove a transitive
  module and inject an extra provider. Check the precise failing coordinate
  or origin. Test warmed-cache contamination without touching the user's
  repository. Never mutate the shared stage for a negative control.
- Select a wrong Hazelcast version for one artifact in a test graph.
  Reject misalignment before running the application. Retain the actual
  selected graph for diagnosis, not just the requested properties.

## 2. Resolve a real application

Create a standalone `experiments/maven-consumer/pom.xml` with common
Java sources and three mutually exclusive profiles. Select one toolkit
starter per profile, the matching Boot starter and the application
dependencies needed by the smoke case. No additional direct toolkit
modules, logging overrides, test bindings or system-scoped JARs. Compare
with the [Boot 2 example](../example-spring-boot2/build.gradle) and its
Boot 3/4 counterparts. Document every required non-starter dependency.

Use a small runner to invoke Maven in a fresh work directory per profile.
Pin lifecycle and dependency plugin versions. Supply controlled user and
global settings, an empty private `-Dmaven.repo.local` and no inherited
project extensions or extra JVM classpath. Allow release downloads for
external dependencies and plugins. The sole snapshot repository is the
stage's absolute file URI. No `install`, copying into the cache, renaming
snapshots, workspace substitution or Gradle-generated classpath.

Verify the supplied SHA-256 of `build/consumer-manifest.json` before
resolution, its inventory against the stage before and after the run,
and the expected toolkit version independently. Resolve the timestamped
POM and main JAR via staged snapshot metadata. For every selected toolkit
module compare the actual Maven cache bytes to the matching manifest
entries, accounting for Maven's local SNAPSHOT filenames. Require the
expected starter and transitive closure per profile; reject omissions,
duplicates, mixed versions and other starter lines.

Run Maven compilation and capture the effective dependency tree plus
ordered compile and runtime classpaths. Check scopes and selected versions,
including both Hazelcast artifacts. Declare both as dependencies in
the fixture; dependency management alone does not add them to the
classpath. Distinguish omitted conflicts from loaded artifacts.
Start fresh Java processes with application classes
and the Maven runtime classpath only. Check code sources against that
graph, including Boot, starter, toolkit runtime, Hazelcast and logging.
Never use a plugin classloader as the application classpath.

## 3. Prove startup and logging separately

1. Start a non-web Boot context with auto-configuration enabled. Bind a
   distinctive toolkit property and check its value on `HzToolkitProperties`.
   Require the toolkit's `HazelcastClientFactory` bean and verify its origin.
   Do not import the starter configuration by hand or supply those beans.
   A supplied instance may isolate infrastructure; document that this is
   not a network interoperability test. Close all resources under a timeout.
2. On that same resolved graph, compile the existing [LoggingProbe](../gradle/logging-probe/java/logging/LoggingProbe.java)
   with Maven and reuse the [output checks](../experiments/upgrade/logging_checks.py).
   Supply origin paths from the verified graph. Require one application
   marker and one matching toolkit INFO event in normal mode, and zero
   toolkit events in empty mode. Reject NOP, multiple providers or warnings
   about ignored bindings. The probe alone does not test auto-configuration.
3. Produce a small JSON report per profile: revision, run ID, stage digest,
   versions, selected coordinates and hashes, bean checks, event counts,
   control outcomes and elapsed time. Correlate child output by nonce.
   Keep local paths, settings, environment and raw output out of artifacts.

## 4. Verification and CI

Run from the repository root with Maven 3.9.11, JDK 17 and Python 3.11+
on PATH. Bash example (CI uses Python 3.13):

```bash
set -euo pipefail
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
[[ "$version" == 0.29.0-SNAPSHOT ]]
python -B -m unittest discover -s experiments/maven-consumer -p 'test_*.py'
./gradlew clean stageCompatibility
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
python -B experiments/maven-consumer/verify.py \
  --repo "$PWD/build/development-repo" --manifest "$PWD/build/consumer-manifest.json" \
  --digest "$digest" --version "$version" --revision "$(git rev-parse HEAD)" \
  --profiles boot2 boot3 boot4
git diff --check
```

The [runner](../experiments/maven-consumer/verify.py) writes
`build/maven-consumer/boot{2,3,4}.json`. To investigate one profile,
pass only its name to `--profiles`. Do not combine reports from different
runs. A failed graph check includes the selected coordinates; a failed
probe includes the verified graph and the failing phase.

Use one bounded job in [Hazelcast Compatibility](../.github/workflows/hazelcast-compatibility.yml)
and include the fixture and verifier in its path filters. Check out the
expected PR head, verify Java and Maven versions and download the existing
`staged-consumers` artifact. Use the stage job's digest and version, not
a fresh digest computed from the download. Run profiles sequentially,
record all failures, and upload only sanitized reports. Do not restage or
cache toolkit snapshots. Separate download failures from assertion failures.

Acceptance requires three independent Maven builds, three context checks,
three normal and three empty logging runs, and the negative controls.
Run the module tests and all nine staged Gradle combinations against the
same build. Retain [the previous gates](plan-0.28.0.md#verification-and-delivery)
including the frozen upgrades, both Gradle logging modes, API, metadata,
HTTP, metrics and AOT checks. Use the current snapshot version in those
commands and stage only once. Report skips, blocked checks and retries
separately. No merge on an unexplained difference or incomplete evidence.

## Ownership and boundaries

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator owns
the POM, version, build and workflow changes, shared report contract,
Gradle and Maven runs, and final review of the combined results. Assign
two `gpt-6.2-sol` medium workers disjoint files: Java application and
startup controls; Python graph verification and negative fixtures.
Then use `gpt-6.3-astra` high for independent review of provenance and
false passes. For a later PR use a read-only `gpt-6.2-sol` low monitor.

During implementation set `0.29.0-SNAPSHOT`, update [unreleased notes](unreleased.md)
and include a tested minimal POM in the README. Distinguish local snapshot
setup from published coordinates. Record actual results in the upgrade
guide. If the POM reveals a packaging defect, isolate it and review the
compatibility impact before changing any published dependency contract.

No new published module, Maven release workflow, Maven 4 or broader
Hazelcast compatibility claim. Leave the five Boot 2 IDE metadata gaps
and [native endpoint reliability](plan-0.28.0.md#ownership-and-follow-ups)
for separate work. No registry changes, tags, signing or uploads.
