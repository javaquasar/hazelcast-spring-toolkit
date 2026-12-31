# 0.55.0 plan: compatibility policy verification

**Stage C, merged without release.** The maintainer
approved the [full policy](support-policy.md). See the
[local verification](#local-verification) and [merge evidence](#merge-and-ci).
See the [roadmap decision](roadmap-to-1.0.md#approved-compatibility-policy).
Base: main `55c80c5f0a4ffb9c9bb4c6ace83f13c3ab3e65a6` after
[PR #59](plan-0.54.0.md#merge-and-ci). The branch targets
`0.55.0-SNAPSHOT`; this is not a release or a frozen 1.0 API.

## Consumer outcome

A maintainer upgrading an application should be able to answer three
questions: Is my stack covered? Does the change require application
work? Could an API I still use disappear? The milestone should make an
incorrect answer detectable in review, even when Java callers still link.

No new runtime feature, default, dependency, supported combination,
retirement, public API removal or experimental promotion is in scope.
Do not change a publication workflow, the release registry or published
notes. Do not start a removal clock or schedule Stage D.

## Evidence on the planning base

- The coordinator rechecked nine saved `0.54.0-SNAPSHOT` first-start
  runtime inventories. They selected Boot 2.7.18, 3.5.7 and 4.0.0 against
  Hazelcast 5.5.0, 5.6.0 and 5.7.0. None included Hazelcast Spring.
  Only Boot 3 included `javax.cache:cache-api:1.1.1`. Minimal startup
  cannot demonstrate the Spring-specific exclusion.
- The [previous review](java-api-compatibility.md#0540-review) found
  two Spring registration changes despite preserved factory descriptors.
  The 79 reviewed Java findings against published 0.17.0 are not a list
  of stable APIs. The 37 metadata observations are not 37 runtime breaks.
- The [scanner notice analysis](support-policy.md#can-the-scanner-notice-date-be-recovered)
  found no qualifying removal notice. The registry tracks status, SHA
  and version, not notice contents or publication dates.
- Planning checks on the existing scripts: 19 API review tests, six
  review-gate tests and 13 metadata comparison tests passed. These are
  baseline controls, not evidence that the planned checks exist.

## Protected behavior and SemVer

**First regression:** exercise a synthetic stable minor upgrade that
keeps a method descriptor but changes an omitted setting from disabled
to enabled. Establish that Java linkage alone cannot detect this. The
new policy check must reject the minor classification. Keep a passing
control for a separate, opt-in metric that leaves all existing readings
and default exposure unchanged.

Use the existing [Java register](../gradle/api-review.json),
[configuration inventory](../gradle/configuration-contract.json),
[HTTP cases](../scripts/check_http_tests.py) and
[meter checks](../scripts/check_meter_tests.py) as evidence, not as
automatic proof of stability. For each changed contract record its owner,
stable identifier, scope, old and new behavior, change kind, applicable
version pair, evidence and migration guidance. Distinguish documented
entry points from framework wiring, exposed implementation details and
experiments. An unresolved boundary needs review, not a silent exemption.

Add a small standard-library validator with fixtures alongside
[API review](../scripts/api_review.py). Check reviewed change records
against the relevant inventories and test results. Reject missing,
duplicate, conflicting, stale and orphaned records. Do not attempt to
infer behavior from a diff or a Markdown description. Require a reviewed
no-change result when there is no protected delta. Report evidence gaps
separately from confirmed changes.

| Stable-contract fixture | Required outcome |
|---|---|
| Compatible fix without a new obligation | Patch is sufficient. |
| Separate opt-in addition or deprecation with no loss of behavior | Require at least minor. Reject patch. |
| Changed documented default or lost protected bean with unchanged Java descriptor | Require major and migration guidance. Reject minor. |
| Renamed protected meter or tag at equal count, removed HTTP field or changed readiness status | Reject a compatible classification. Compare identities and behavior, not totals. |
| Fix plus addition plus incompatible behavior | Require the strongest change regardless of record order. |
| Incompatible Java finding labelled experimental or assigned a major bump | Existing Java gate still fails. No policy waiver. |

Use numeric version components, not string ordering. Separate synthetic
stable-version cases from the real 0.x snapshot. For the latter, verify
the decision inventory and expected absence of runtime changes. Report
the stable-version assessment as a rehearsal, never as approval to release.
Do not derive a required bump for all cumulative 0.x work from the
0.17.0 comparison. Keep the published baseline and fingerprints intact.

## Scanner retention and removal

Check both legacy classes in the correct staged artifact as well as the
published baseline. Extend [retention checks](../scripts/api_review_gate.py)
to verify the candidate's actual `@Deprecated(since = "0.9.0", forRemoval = false)`
on both types. Reject a missing class, a class found only in another JAR,
missing annotation or premature removal marker. Preserve old caller
linkage and the [Boot 3 example](../experiments/upgrade/scanner/java/upgrade/scanner/ScannerExample.java)
for the legacy split, explicit serializers and registration. A replacement
that only discovers classes is insufficient.

Test removal eligibility with synthetic, reviewed histories and an explicit
evaluation date. No live Portal request or new registry fields. Require
the affected symbol, dated notice, available replacement and publication
evidence for the same version. Count from the first publication containing
both notice and replacement. Require a strictly later published minor
that still carries the replacement **before** the proposed major change.
Neither endpoint counts as the intervening minor.

| Evidence or date | Required outcome |
|---|---|
| Current scanner history, only an old deprecation, missing evidence or conflicting dates | Retain. No established clock. |
| Tag, snapshot, merge, patch or unpublished minor only | Retain even after six months. |
| Notice and replacement on 15 January, intervening minor in May, evaluation on 14 July | Retain. |
| Same history on 15 July at a later major boundary | Eligible for separate review only. Still reject any scanner removal in 1.x. |
| Replacement arrives after notice, or is missing in the intervening minor | Start later only with both present; do not count a minor without the replacement. |

Test month-end and leap-year arithmetic explicitly, not a fixed 180-day
interval. Proposed implementation convention: use calendar dates in UTC
and the final day of the target month if there is no matching day.
Review that convention before relying on an actual deadline. Eligibility
never authorizes removal, bypasses the Java gate or triggers publishing.

## JVM and experimental boundaries

Keep the [matrix](compatibility-matrix.md#starter-lines) and
[upgrade guide](upgrade-guide.md) consistent. Legacy does not mean
skipped; Primary does not qualify every patch or optional integration.

- Use the same unsigned stage for all nine Java 17 Gradle cells and the
  Maven 5.7.0 profiles. Verify resolved dependencies and staged origins.
  Reject an injected toolkit JAR, wrong Hazelcast runtime or missing cell.
  Preserve the 5.7.0 default and same-version client/member scope.
- Check the exclusion only for the affected `hazelcast-spring:5.6.0`
  classpath. Test its absence on minimal profiles and other versions.
  Record the loss of automatic object export; do not inject the workaround.
- Reuse binding, startup, passive HTTP, diagnostics and meter tests.
  Distinguish source-level HTTP tests on 5.7.0 from staged consumer
  evidence. Check the existing [manual import behavior](upgrade-guide.md#manual-diagnostics-in-0540)
  as the current expectation, not as a new compatibility break.
- Keep [Multi-client](multi-cluster-decision.md#0350-experiment) isolated
  to its tested Boot 3 scenario, including rejection and rollback cases.
  Retain Boot 4 [AOT and native](aot-native-decision.md#0420-evidence-and-0430-scope)
  controls and independent builds. These do not imply failover, general
  native support or support for mixed-version clusters.

## Delivery and verification

1. **Reviewed contract inputs.** Reconcile the policy, matrix and upgrade
   examples. Establish failing and passing controls before adding checks.
2. **Eligibility and compatibility checks.** Implement the independent
   rules above. Keep the existing API review mandatory. Add fixture
   execution to [Gradle verification](../gradle/api-compatibility.gradle)
   and use the same staged candidate for retention and evidence checks.
3. **CI and evidence.** Extend [Compatibility](../.github/workflows/hazelcast-compatibility.yml)
   path filters for the policy, associated docs and new scripts. Reuse
   the existing stage and jobs. Include candidate SHA, version, manifest
   digest, run and attempt in the result. Reject missing, stale, skipped
   or substituted evidence. Retain a diagnostic on failure. Do not
   duplicate consumer builds or create a release workflow.

To reproduce the source and comparison checks, use Bash, JDK 17,
Docker and a disposable checkout. Keep the freshness marker outside
the build directory. Use a new run identity each time:

```bash
set -euo pipefail
python3 -B -m unittest discover -s scripts -p 'test_*_checks.py'
export HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0
export VERSION=0.55.0-SNAPSHOT
export EXPECTED_SHA=$(git rev-parse HEAD)
export POLICY_RUN=local-$(date +%s)-$$
marker=$(mktemp)
trap 'rm -f "$marker"' EXIT
./gradlew clean build --no-build-cache
python3 -B scripts/check_http_tests.py
python3 -B scripts/check_meter_tests.py
python3 -B scripts/check_operational_tests.py
./gradlew stageCompatibility "-PreleaseVersion=$VERSION"
export DIGEST=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
python3 -B scripts/api_policy.py build/reports/observations.json collect "$marker"
./gradlew apiCompatibilityFixtures metadataFixtures apiCompatibilityReview metadataReport \
  "-PreleaseVersion=$VERSION" "-PexpectedManifestDigest=$DIGEST" -PapiPython=python3
./gradlew -p experiments/upgrade checkUpgrade "-PtoolkitStagingRepo=$PWD/build/development-repo" \
  "-PexpectedManifestDigest=$DIGEST" "-PreleaseVersion=$VERSION" -PapiPython=python3
git diff --check
```

Repeat API and metadata comparisons offline and compare normalized
findings. Run the nine `qualifyConsumer` cells, Maven variants, both
logging modes and [direct binder checks](../experiments/direct-binders/README.md)
on this stage. On a requested PR, a separate read-only monitor verifies
automatic Integration Tests and Compatibility on the same head, including
four tracing reports, both Docker proofs, 22 JMH smoke cases, AOT and the
native comparison. Never dispatch a duplicate run.

To reproduce the final check, keep the comparison directories under
`build/reports` and collect these files from that same run there. Replace
`B` with 2, 3 or 4 and `HZ` with each of 5.5.0, 5.6.0 and 5.7.0:

- `boot-B-hazelcast-HZ-$POLICY_RUN/example-spring-bootB/build/logging/report.json`
  from each Gradle cell, before running another cell in that checkout.
- `maven-consumers-$POLICY_RUN/bootB.json` from the Maven verifier.
- `upgrade-boot-B-$POLICY_RUN/report.json` from each upgrade rehearsal.

Run `python3 -B scripts/api_policy.py build/policy.json verify build/reports`.
CI uses the run ID and attempt for `POLICY_RUN` and also requires successful
upstream jobs, including the experimental AOT and native catalog checks.
Do not mix attempts. A partial rerun without matching evidence cannot pass.

## Local verification

The [reviewed decision](../gradle/compatibility-policy.json) is
`no-protected-change` relative to the 0.54.0 development inventory.
The Java and metadata comparisons still use published 0.17.0. Stable
version and publication-history fixtures are rehearsals only. Neither
the snapshot nor a successful run starts a scanner removal clock.

| Check | Local result on the working tree |
|---|---|
| Java 17 build | 1,195 tests passed, none skipped, including 123 HTTP and 10 tracing cases. Docker executed 19 Boot 3 cases and five test-kit cases. |
| Staged consumers | All ten rebuilt JARs matched the staged entries. Nine Gradle cells passed 483 cases. Maven passed 29 variants (135 launches) on 5.7.0. An injected global exclusion failed the minimal Boot 3 / Hazelcast 5.6.0 control. |
| Upgrade and logging | All three starters passed against 0.17.0 and the candidate, including the Boot 3 scanner example. Boot 2 logging and direct binders passed with Gradle metadata and POMs. |
| API and configuration | The existing review accepted 79 cumulative Java findings. All 37 metadata observations were advisory. Offline repeats preserved both findings files. |
| Aggregate | Verified 25 named source-test observations and all consumer reports. Substituting the observation run, metadata run, API status, upgrade version, Maven profile or Gradle stage independently failed and left an incomplete result. |

These results predate the implementation commit. They are not the
evidence for the PR head or for final release coordinates.

## Merge and CI

[PR #60](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/60)
merged into main as `60c43761ad5a627f7a50edf5d0ab97bc66d1013b`.
Its tree matched the tested head `6eafd0f16566ad489cf2ba9ee0ff2842d20a5952`.
All 33 checks passed. The read-only GitHub monitor (`gpt-6.2-sol`, low)
verified both automatic workflows on their first attempts.

- [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53015620097):
  `all-tests` passed in 11m 21s, including Docker routing and 10 tracing tests.
- [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53015620049):
  three tracing reports each recorded ten passes without skips. The separate
  Docker proof, 22 JMH smoke cases, Boot 4 AOT/native checks and independent
  catalog comparison passed.
- [Policy report](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53015620049/artifacts/18350762516):
  `53015620049-1` matched the head. It recorded `complete` and
  `no-protected-change` against the previous development snapshot,
  with 25 named observations (12 diagnostics, six health, two meter,
  three settings and two wiring cases), nine Gradle cells, three Maven
  profiles and three upgrade pairs. This does not classify the cumulative
  upgrade from 0.17.0 as behaviorally identical.

See the [Stage C assessment](roadmap-to-1.0.md#stage-c-exit-assessment).
No tag, upload or publication followed the merge.

## Ownership and exit

Two agents reviewed the planning base independently, read-only:
`gpt-6.3-astra` (high) reviewed Java API and removal risks;
`gpt-6.2-sol` (medium) mapped JVM coverage and test gaps. The coordinator
checked prior runtime inventories, baseline tests and the combined scope.
Two implementation workers handled removal histories and staged
scanner checks separately. The coordinator integrated the policy,
consumer matrix, build and workflow. Independent review identified
missing matrix evidence, stale decisions, ambiguous HTTP ownership,
failure diagnostics and a duplicate download path. The fixes were
checked locally. Token usage unknown.

The maintainer accepted [Stage C](roadmap-to-1.0.md#stage-c-exit-assessment)
after reviewing the controls, manual decisions and migration risks.
The [combined release](releases/v0.55.0.md) is a separate preparation
step. This decision does not freeze contracts or authorize publication.
