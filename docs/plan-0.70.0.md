# 0.70.0 plan: integrated contract review and candidate readiness

**Stage D, implemented.** Requires the reviewed [Java](plan-0.67.0.md),
[Spring](plan-0.68.0.md) and [operational and data](plan-0.69.0.md)
sections of one proposed contract. Apply the
[common checks](roadmap-to-1.0.md#common-checks-for-the-four-plans).
This is a decision point, not the 1.0.0 candidate itself.

## Decision to prepare

Can the maintainer review a precise set of 1.x promises and reproduce
an upgrade and rollback on the intended artifacts? A collection of
passing milestone runs does not answer this for a single candidate.

1. The coordinator reconciles every ID, owning module, supported stack,
   evidence reference, exclusion and migration. Resolve contradictory
   rows. Report unclassified declarations, absent adverse cases and
   unsupported promises as blockers, not implicit exclusions.
2. An independent API reviewer challenges the proposed protection
   boundary against the [support policy](support-policy.md). Exercise
   a compatible addition, a changed default and a premature removal.
   Preserve scanner retention through 1.x. A future removal needs the
   approved notice and replacement, an intervening published minor and
   six calendar months. A snapshot starts no clock.
3. A migration reviewer starts from published 0.55.0 and rehearses
   unchanged binaries, rebuilt applications, invalid configuration,
   recovery and both cold and retained rollback. Preserve the separate
   historical 0.17.0 upgrade. Record initial and restored client origins,
   data ownership, schema loss and [member boundaries](upgrade-guide.md#member-upgrade-boundary).
4. Prepare an English review packet linked from the
   [Stage D assessment](stage-d-assessment.md). Preserve earlier results.
   Include the cumulative changes since 0.55.0, required versus optional
   consumer actions, an evidence table, exceptions with owners, and
   a recommendation to proceed or hold. Do not write published notes
   or mark the contract as frozen.

## Evidence and stop conditions

First substitute an older successful rehearsal or change one module
hash in a fixture. The assessment must reject mixed revisions, attempts
or payloads. In a clean, disposable checkout with full history use
Java 17, Docker and Bash. Keep secrets out of the unsigned workflow.

```bash
set -euo pipefail
export EXPECTED_SHA=$(git rev-parse HEAD)
export POLICY_RUN="review-070-$(date -u +%Y%m%d%H%M%S)"
python3 -B scripts/api_policy_test.py
python3 -B scripts/api_removal_test.py
python3 -B -m unittest discover -s scripts -p 'test_final_payload.py'
python3 -B -m unittest discover -s scripts -p 'test_stage_d_assessment.py'
python3 -B scripts/final_payload.py rehearsal 0.70.0
python3 -B scripts/stage_d_assessment.py "build/final-payload/$POLICY_RUN" \
  "$EXPECTED_SHA" 0.70.0 "$POLICY_RUN"
git diff --check
```

Record the PR SHA, merge tree, attempts, resolved graphs and separate
manifests for the 0.70.0-SNAPSHOT matrix and unsigned 0.70.0 rehearsal.
Reconcile all ten modules, the nine Gradle cells, three Maven profiles,
three starter upgrade paths per baseline and both rollback modes.
Missing evidence, unexplained differences, ownership or readiness
regressions, stale strict reads or an unverified migration mean **hold**.
A documented no-TTL observation is not a strict-read failure.

**Exit:** submit the proposed contract and explicit questions to the
maintainer. Is the boundary acceptable for freeze? Are the exclusions
and migration costs acceptable? Should a separate internal candidate PR
be prepared? A recommendation or merge answers none of these questions.

## After 0.70.0 only

- On separate approval, prepare a reviewed PR for final `1.0.0`
  coordinates and cumulative notes. CI stages `1.0.0-SNAPSHOT`; review
  that policy candidate against `0.70.0-SNAPSHOT`, including the pinned
  validator and tests. Do not treat 0.x milestones as stable SemVer
  releases or invent an RC suffix. Keep both published baselines.
- Repeat the matrix and unsigned rehearsal for the new version. Check
  the reviewed head and merged tree, and revalidate the exact main
  revision. Never reuse 0.70.0 results as 1.0.0 evidence.
- Signing needs separate authorization for that SHA. Follow the
  [manual dry run](release-confidence-checklist.md#manual-dry-run):
  `dry_run=true`, `USER_MANAGED`, blank `historical_version`. Verify
  the signed ZIP (350 entries, 50 signatures, ten modules), rebuilt
  examples and both rollback modes against those bytes, without upload.
- Contract freeze, Stage D closure and any publication remain separate
  maintainer decisions. No intermediate release, public RC, tag,
  GitHub Release or Central upload is scheduled by this plan.

## Implementation

The [review packet](stage-d-contract-review.md) reconciles J01–J34,
S01–S12, O01–O05 and D01–D06. The public scanner stays retained;
experimental J30 is outside the proposed Spring guarantee. J17 cites
ID resolution rather than claiming HTTP coverage for internal callbacks.

A synthetic history that named the removed symbol as its own successor
returned eligible-for-review before the fix. Both the notice and the
available replacement must now be distinct from that symbol. A valid
different identifier still requires human review of the working migration.
The changed-module, policy, direct API and final-payload fixtures challenge
substitution separately. The automatic PR reports must identify the
actual snapshot and unsigned rehearsal. Do not treat either as 1.0.0.

## Merge and CI

[PR #72](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/72)
merged as `9c7831b1e32140e3b77fb94f32f698f9a1ad3831`. Its Git tree
`9738bdc7c0a88345e80c75df03903712a4165817` matched the checked head
`ef05cd90dd1a3ebe2f0008a1ab6e10cd6525cf09`. Attempt 1 passed
[Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53338943318)
and [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53338943253).
The monitor verified Docker, four tracing reports, 22 JMH smoke cases,
relay controls, nine expiry replays, both upgrade baselines and rollback.

| Input | Manifest SHA-256 |
|---|---|
| 0.70.0-SNAPSHOT | `8b296a87795ac98646cf6e10e3d1a9cd0b1433a8171a2c400a0ca40ce59b1bbd` |
| Unsigned 0.70.0 | `f707298fdcd34725a5ca38bb51bc91373cb5f5d6af28938f923c6b2e037fa4e6` |

On each Boot line, both no-TTL keys remained stale in all 149 observed
reads per key. The independent uncached checks passed. This is a bounded
observation, not a deadline or a result for 1.0.0. See the subsequent
[maintainer decision](roadmap-to-1.0.md#approved-1x-contract-and-internal-candidate).
