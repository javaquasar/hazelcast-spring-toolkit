# 0.56.0 plan: direct upgrade and cold rollback

**Stage D, merged without release.** The maintainer requested implementation under the
[approved route](roadmap-to-1.0.md#approved-stages-to-100). Base: main
`e57ac9d7facb82124fd0898a0b396ca60e6ae6a2` after
[PR #62](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/62).
Implementation target: `0.56.0-SNAPSHOT`. This is not a release candidate.

## Consumer outcome

Can an application built against the latest published toolkit start on
the next build without recompilation, then return to its original
dependencies and settings? Make the answer reproducible for each starter.
Use three fresh JVMs in order: **published 0.55.0 -> staged candidate ->
published 0.55.0**. Keep the application JAR and configuration unchanged.
A return to service with a fresh disposable cache is the recovery model
here. It is not a recovery procedure for authoritative data.

## Why this comes first

- The [registry](release-registry.md) identifies `e71e176` as the released
  revision. [Published smoke](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53065299285/attempts/2)
  rebuilt examples against that release. It did not swap dependencies
  under an unchanged application or attempt a subsequent rollback.
- [checkUpgrade](../experiments/upgrade/build.gradle) resolves the old
  version from [API pins](../gradle/api-baseline.json).
  [compare_graphs](../experiments/upgrade/upgrade.py), the
  [caller checks](../experiments/upgrade/callers.py) and the
  [policy check](../scripts/api_policy.py) rely on 0.17.0. The successful
  second baseline launch **before** the candidate is a substitution test,
  not a rollback. Changing the shared version would invalidate evidence
  for the long jump and the Boot 2 logging migration.
- Planning inspection found 28 main source and resource blobs at
  `e71e176` matching [examples.json](../experiments/upgrade/examples.json).
  Reuse them without copying or silently regenerating them. Three saved
  reports from `55c80c5` used 0.17.0 and 0.55.0-SNAPSHOT, eight toolkit
  JARs per line, Hazelcast and Hazelcast Spring 5.7.0. These are historical
  observations, not results for the released baseline or the next build.
- A Boot 3-only exercise with a surviving member would test a different
  question: whether the old reader can consume a value written by the new
  client. It cannot cover the Boot 4 member lifecycle. Prefer three cold
  restarts per line with the existing probes first. Keep retained-data
  compatibility open for the [Stage D decision](library-audit.md#distribution).

## Delivery order

### 1. Separate the two baselines

**First regression:** feed a valid synthetic 0.55.0 graph and an unchanged
external graph to the current comparison. Demonstrate rejection solely
because the old version is not 0.17.0. Separately show that an existing
successful pair with no post-candidate launch cannot satisfy the new
contract. Preserve passing controls for the historical comparison.

- Leave `gradle/api-baseline.json`, its classpath locks, Java findings,
  scanner and caller controls, and both Boot 2 logging modes on 0.17.0.
  Keep `checkUpgrade`, its outputs and the existing policy requirement.
- Add a dedicated reviewed direct-upgrade descriptor under
  `experiments/upgrade/`. Pin 0.55.0, its full release SHA, the application
  and resource inventory identity, and SHA-256 for each of ten POMs and
  ten main JARs. Compare Central bytes to the independently verified
  [signed archive](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53046818905/attempts/2)
  (ZIP SHA-256 `14ae095cfa3e70bcd83ed375eb770c569fc82adeb78241cbb8ce5cd363c50b69`).
  Cross-check the version and revision against a published registry entry.
  Do not depend on continued availability of a CI artifact at test time.
  Pin and validate any Gradle module metadata used to resolve the baseline.
  Never derive trusted pins from the candidate or select a moving `latest`.
- Reuse the hash, POM graph and manifest checks in
  [api_inputs.py](../scripts/api_inputs.py) with explicit inputs. Preserve
  the default API comparison and snapshot-only validation. Resolve the
  baseline from Central and the candidate exclusively from the supplied
  stage. Require matching coordinates, sibling versions and the same ten
  module identities; reject duplicates, missing payloads and mixed sources.
  Test a synthetic baseline rotation without editing any historical pins.
- Keep the policy's **previous development snapshot** distinct from both
  published baselines. When implementation starts, review
  [compatibility-policy.json](../gradle/compatibility-policy.json) for
  0.55.0-SNAPSHOT -> 0.56.0-SNAPSHOT and update the matching explicit
  predecessor check and tests. Do not copy a no-change verdict or relax
  fingerprint checks to make the new version pass.

### 2. Run the unchanged application

Add `checkDirectUpgrade` to the existing isolated Gradle build. Start
with Boot 3, then require all three lines. Share the verified launcher,
graph comparison and profile checks, not the historical caller expectations.
Use Java 17, Hazelcast and Hazelcast Spring 5.7.0 for each sequence.
Resolve the two runtime graphs independently, compare the non-toolkit
coordinates and hashes, and compile once per Boot line using only the
published baseline. Record the eight expected toolkit modules for that
starter, not the two other starters.

| Boot | Required observations on each launch |
|---|---|
| 2.7.18 | Packaged legacy native profile wins, Spring Cache writes reach the member map, JCache belongs to the client and owned resources close. |
| 3.5.7 | Packaged JCache profile, single-member routing, shared Spring/Hibernate cache, Compact round trip, listener delivery and shutdown. |
| 4.0.0 | Packaged member configuration, strict health with a data member, correct JCache owner, Hibernate L2 hit, listener removal and shutdown. |

1. **Control:** verify the packaged resources and property sources. Start
   the released runtime, make fresh observations and close the context.
2. **Candidate:** launch the same application JAR with only toolkit
   dependencies replaced. Check observations independently against the
   probe contract and against the control. Require clean shutdown.
3. **Rollback:** after the candidate exits, restore the original graph
   and settings. Start a third JVM with a new invocation ID. Verify the
   original class origins, hashes, effective settings and behavior. Never
   count the earlier negative replay as this step.

Use a unique cluster name, loopback and an isolated port per launch.
Exercise a disposable cache miss, repopulation from a deterministic
fixture and read-back on rollback. Prove a candidate-only sentinel is
absent in the fresh fixture. Do not flush a shared cache, replay writes
or expect an old value to reappear. If the candidate fails, retain the
first failure; a diagnostic recovery cannot turn that run green.

### 3. Make the evidence mandatory

Extend the three existing [Compatibility jobs](../.github/workflows/hazelcast-compatibility.yml)
using the same staged repository, independently supplied manifest digest
and PR head. No second stage or release workflow. Budget the additional
JVM launches against the existing job timeout and record elapsed time.
Keep the historical report paths unchanged. Use separate direct artifacts,
for example `direct-boot-B-RUN-ATTEMPT/report.json`, and add the plan and
new inputs to the path filters.

Each report must start incomplete and bind the baseline descriptor digest,
source SHA, candidate SHA/version, stage digest, Boot line, resolved Java
and Hazelcast versions, CI run and attempt, and unique per-launch IDs.
Include ordered phases, consumer and resource hashes, resolved graphs,
loaded origins by verified artifact identity, observations and first failure.
Publish sanitized reports even on failure, never machine-specific inputs.
Check actual code-source paths locally before stripping paths. Equal JAR
bytes alone neither prove nor disprove the runtime's origin.

Extend the final policy check to require exactly three direct reports
**in addition to** the three historical pairs. Fail on missing, stale,
duplicate, skipped, wrong-line or cross-attempt evidence. Reject swapped
origins even with equal bytes, a second baseline presented as candidate,
candidate libraries left in rollback, changed profile or application bytes,
dependency drift, repeated launch IDs and copied or out-of-order results.
Test each rejection alongside a valid fixture. Unavailable baseline or
stage means blocked, not a toolkit regression or a pass. Stop on unresolved
ownership, readiness, shutdown, linkage, configuration or recovery failures.

## Verification and handoff

The coordinator ran the existing tests below during planning: 8 upgrade,
18 caller and 13 policy tests passed. No new Gradle or integration results
are claimed. During implementation add the new regression cases to these
suites. Set the snapshot version and update [unreleased notes](unreleased.md)
only when implementation starts. Update the [upgrade guide](upgrade-guide.md)
with the direct procedure, restore checklist, observed dependency versions
and rollback limits. Preserve the separate long-jump instructions.

Reproduction from a disposable checkout with Bash, Java 17, Docker and
Python 3.11 or newer:

```bash
set -euo pipefail
python3 -B -m unittest discover -s experiments/upgrade -p 'test*.py'
python3 -B experiments/upgrade/callers_test.py
python3 -B scripts/api_policy_test.py
export VERSION=0.56.0-SNAPSHOT EXPECTED_SHA=$(git rev-parse HEAD)
export POLICY_RUN="local-$(date -u +%Y%m%d%H%M%S)"
export HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0
marker=$(mktemp)
./gradlew clean build --no-build-cache
python3 -B scripts/check_testkit_container.py --since "$marker"
./gradlew stageCompatibility "-PreleaseVersion=$VERSION"
export DIGEST=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew -p experiments/upgrade checkUpgrade checkDirectUpgrade \
  "-PtoolkitStagingRepo=$PWD/build/development-repo" \
  "-PexpectedManifestDigest=$DIGEST" "-PreleaseVersion=$VERSION" -PapiPython=python3
git diff --check
```

Repeat from a warmed cache offline, comparing normalized results rather
than run IDs. Run all three staged examples, the unchanged caller, logging,
API and metadata checks, and the [policy verification](plan-0.55.0.md#delivery-and-verification)
with the new direct reports. Copy only the three
`experiments/upgrade/build/direct/bootB/report.json` files into
`build/reports/direct-boot-B-$POLICY_RUN/report.json` (B = 2, 3, 4)
before the final check. Use a fresh report directory for each run.
On a requested PR require automatic Integration
Tests and Compatibility on the same head, including the nine Gradle cells,
Maven profiles, four tracing reports, both Docker proofs and 22 JMH cases.
The direct rehearsal does not extend the Hazelcast 5.5 or 5.6 matrix.

## Local implementation evidence

The working tree based on `e57ac9d` produced one unsigned snapshot.
Manifest SHA-256:
`7dfcd45df1d449170a2c56be92a7bf00bfa13beacfd17cb4eff0f5d979b5e69b`.
This identifies a local run, not the SHA of a future PR or signed build.

- The original graph check rejected the 0.55.0 control. The direct
  runner now uses [independent release pins](../experiments/upgrade/direct-baseline.json).
  The historical graph check still defaults to 0.17.0. All 29 upgrade
  and direct controls, 18 caller tests and 13 policy tests passed.
- [Direct rehearsal](../experiments/upgrade/direct.py): Boot 2.7.18,
  3.5.7 and 4.0.0 each completed baseline, candidate and rollback on
  Java 17 and Hazelcast 5.7.0. Each sequence used one consumer digest,
  three distinct JVM results and three isolated clusters. The sentinel
  observations were absent, written, absent. The warmed offline run
  also completed all three historical pairs and caller checks.
- The first direct Boot 2 run exposed an ignored binding when the
  scanner was requested separately. Applying the documented exclusion
  to that extra path in both direct graphs restored SLF4J 1.7.36 with
  Logback 1.2.12. The unaligned logging control still reproduced the
  failure in both Gradle metadata and POM mode.
- The source suites recorded 1,072 tests with no failures or skips after
  rerunning the test kit with the Docker image set. The container proof,
  123 separate HTTP cases, 25 named policy observations, 79 reviewed
  Java findings and 37 non-blocking metadata findings passed their checks.
  The Maven 5.7.0 consumer run covered 29 variants and 135 launches.
  These counts describe overlapping checks, not a total of unique tests.
- All nine rebuilt Gradle cells passed: 52, 60 and 49 tests on Boot
  2, 3 and 4 respectively for each of Hazelcast 5.5.0, 5.6.0 and 5.7.0
  (483 executions, zero skips). Only 5.7.0 ran the unchanged binaries.
  The local policy verifier accepted nine Gradle cells, three Maven
  profiles, three historical pairs and three direct sequences. The
  decision was `no-protected-change` against 0.55.0-SNAPSHOT. Automatic
  GitHub checks on the future PR head are still required.

## Ownership and limits

Planning used two independent read-only reviews: `gpt-6.2-sol` (medium)
mapped test gaps and the surviving-member alternative; `gpt-6.3-astra`
(high) assessed baseline isolation and release evidence. The coordinator
checked fixture hashes, resolved reports and control tests. Token usage
unknown. Implementation used `gpt-6.2-sol` (high) for release input
verification and `gpt-6.2-sol` (medium) for JVM probes. The coordinator
integrated the runner, Gradle, CI and policy checks. Independent review
by `gpt-6.3-astra` (high) led to a post-close listener check, explicit
client ownership checks, a per-attempt JVM challenge, historical report
validation and blocked-job diagnostics.

Exit this increment only with both comparisons green on every Boot line
and a reproducible recovery guide. Leave retained-data migration, exact
final payload qualification, release provenance and announcement safeguards,
cumulative review and the 1.0 decision open under the existing
[distribution criteria](library-audit.md#distribution). No runtime change,
new support claim, rolling cluster upgrade, contract freeze, tag, upload
or publication is part of this plan.

## Merge and CI

[PR #63](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/63)
merged into main as `e582aaeddece8e6cfddd3d42880a1d71045be3fd`.
Its tree matched the tested head `68f975f80e039d5c34cb249837c25bccdb899668`.
All 33 checks passed. The read-only GitHub monitor (`gpt-6.2-sol`, low)
verified the reports against that head.

- [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53150839798):
  `all-tests` passed in 11m 19s, including Docker and ten tracing tests.
- [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53150839869):
  passed in 11m 11s, including three tracing reports with ten tests each,
  a separate Docker proof and 22 JMH smoke cases.
- [Policy](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53150839869/artifacts/18406558709):
  `complete`, `no-protected-change` for `0.56.0-SNAPSHOT`. Nine Gradle
  cells, three Maven profiles, three historical pairs, three direct
  sequences and 25 unique named observations passed.

This confirms the snapshot rehearsal only. No release was made.
The [next plan](plan-0.57.0.md) addresses final bundle evidence.
