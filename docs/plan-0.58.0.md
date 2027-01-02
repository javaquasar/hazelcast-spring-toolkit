# 0.58.0 plan: verify release origin and announce only after Central

**Stage D, merged without release.** Base: main
`0dda217e868a3a0088cc2be98a3be8ad5754a2d6` after
[PR #64](plan-0.57.0.md#merge-and-ci). The maintainer approved
[two priorities](roadmap-to-1.0.md#approved-stage-d-priorities).
This milestone addresses the first. The [retained-data rollback exercise](plan-0.59.0.md)
is separate. No release is authorized.

## Consumer outcome

A GitHub Release should identify the revision tested before upload and
a version applications can actually use from Maven Central. A pushed
tag, an upload reservation, a validated deployment and an unsigned PR
rehearsal are not announcements or evidence of public availability.

At the base revision:

- [Release validation](../.github/workflows/release-central.yml) checks
  main for historical dispatch only. A local call to
  `resolveReleaseVersion('workflow_dispatch', 'feature/wrong', '0.55.0')`
  returned `0.55.0`. That proves a version check, not authorization.
  [Reservation](../scripts/reserve-upload.mjs) rejects a conflicting
  remote tag but accepts a missing one even after a tag push.
- The GitHub Release job accepts a successful `USER_MANAGED` upload
  before Portal publication. Only `AUTOMATIC` waits for
  [Central HEAD checks](../scripts/check-central.mjs). Neither mode
  requires [published consumers](../.github/workflows/integration-tests.yml).
  The [final ZIP checks](plan-0.57.0.md) cover the input, not distribution.

Use one finalization procedure for both modes. Prefer a pending run
summary over a draft release or a runner waiting for a human. This costs
one deliberate resume for manual publication, public downloads and fresh
consumer builds. It avoids two announcement policies and a second upload.

## Release identity before signing

Keep version parsing reusable by the standalone consumer suite. Add a
separate provenance check to release validation, including signed dry
runs. Use full history and read-only contents, pull request and Actions
access. Reject an unknown event, ref, version or missing evidence.

| Entry | Required identity |
|---|---|
| Ordinary dispatch | Full ref `refs/heads/main`, empty historical version, explicit expected full commit SHA equal to event SHA and checkout. |
| Ordinary push | Full ref `refs/tags/vX.Y.Z` matching the final project version. Require a live remote tag. Peel lightweight and annotated tags to the commit and match event, checkout and candidate. |
| Historical dispatch | Current main workflow only. Preserve [historical verification](../scripts/historical-release.mjs), registered first-parent source, frozen milestone tag and deterministic release branch candidate. Never apply the ordinary merge test to its generated child. |

For ordinary candidates, require all of the following:

- The commit is on the first-parent chain of freshly fetched remote main.
  A feature commit reachable only through a second parent is insufficient.
  Pin the selected commit; a later main tip must never replace it.
- Identify one merged PR to this repository's main with this exact merge
  SHA. Compare its final head tree with the candidate tree. A mismatch
  means the tested contents differ. Refresh and retest before merging;
  for an already merged mismatch require a new reviewed candidate.
- Match successful automatic PR runs of `integration-tests.yml`
  (`all-tests`) and `hazelcast-compatibility.yml` to that PR and final
  head, including the required jobs. Record run IDs and attempts. Reject
  skipped, superseded, cancelled, ambiguous or manual substitutes.

Before reserving, recheck remote ancestry, tag identity and frozen refs
as applicable. A pushed tag must still exist; dispatch may lack a tag.
Never move a tag. Preserve direct-404 preflight, exact ZIP qualification,
same-run/attempt transfer and the durable `central-upload/X` lock.
Dry runs stop before reservation, upload and announcement.

Merged PRs and green runs do not establish human approval. Document
required branch review, protected tags, trusted workflow revisions and
environment authorization separately. A check inside a modified workflow
cannot enforce those repository settings. Do not grant signing credentials
to provenance checks or treat this plan as proof of those settings.

## From upload to announcement

1. **Record the upload.** Bind the original repository, workflow path
   and revision, event/ref, run ID and attempt, mode, version, candidate,
   provenance records, historical source if applicable, tag, reviewed
   notes digest, signed ZIP artifact ID and SHA-256 to the returned
   deployment ID. Retain the receipt with the exact bundle and its
   qualification evidence. Exclude secrets. A missing receipt after
   a POST is an investigation, not permission to POST again.
2. **Choose the entry point.** For `USER_MANAGED`, end the upload run
   with the deployment ID and instructions. The maintainer publishes in
   the Portal, then invokes a main-only finalizer with the original run
   ID and attempt. For `AUTOMATIC`, call the same checks after upload.
   Allow a verification-only resume for either mode. Serialize with
   publication without acquiring the same concurrency group twice.
3. **Authenticate the evidence.** Look up the original run and successful
   upload job, not just its overall conclusion. Check the trusted
   workflow, repository, original attempt, artifact identities, receipt,
   digest, lock target, pinned refs and notes. Reject dry runs, PR
   rehearsals, unrelated artifacts and caller-supplied replacement SHAs.
   Never rebuild an expired artifact as evidence of what was uploaded.
4. **Verify public bytes.** Fetch every expected versioned POM and main
   JAR directly from `repo.maven.apache.org`. Require HTTP 200 without
   redirects and SHA-256 equality to the corresponding signed ZIP entries.
   Require 20 distinct paths for ten modules including `test` from 0.17.0,
   18 for earlier supported releases. Bound retries for indexing and
   transient failures. Report missing paths and mismatches separately.
   Do not weaken the pre-upload `--require-absent` check.
5. **Run real consumers.** Check out the pinned candidate, not today's
   main. Use Java 17, an isolated Gradle home, fresh test outputs,
   `-PusePublishedToolkit=true` and explicit `-PtoolkitReleaseVersion=X`.
   Run the candidate's Boot 2/3/4 example tests (2/3 only for 0.12.3).
   Verify resolved Toolkit versions and origins against Central, without
   local staging, project substitution, Maven local or cached candidates.
   Require fresh nonempty passing JUnit reports per expected line, no
   skips. Record counts and hashes against the same receipt. A standalone
   smoke run or a successful command with missing reports is insufficient.
6. **Announce once.** Only a separate, narrowly scoped contents-write job
   may create the GitHub Release after both checks succeed. Recheck the
   tag, target and reviewed notes immediately before creation. For a
   dispatch without a tag, target the pinned SHA during release creation;
   never push a second trigger. Preserve an existing matching release as
   a no-op. Stop on conflicts or an unexpected draft; do not edit it.
   Never promote historical, prerelease or delayed older versions over
   the latest verified stable release. Retain the release URL and proof
   for the [registry procedure](release-registry.md).

Before reservation, restart with fresh validation and qualification.
After reservation, never clear the lock or retry an uncertain upload.
Investigate Portal state first. Missing or expired proof requires manual
review. If Central is public but a consumer fails, report **published,
announcement blocked**; there is no automatic rollback. Resuming must
not sign, reserve, upload, publish in the Portal or change frozen refs.

## Implementation and verification

Start with failing regression cases using local Git fixtures, mocked
GitHub responses, a synthetic bundle and recorded request counts. Then
implement provenance, receipt transfer, public verification and the
announcement dependency in that order. Exercise these boundaries:

| Case | Expected result |
|---|---|
| Feature dispatch, branch named like a tag, wrong SHA, second-parent commit, stale CI or changed merge tree | Reject before signing, including dry runs. |
| Advancing main, valid annotated or lightweight tag, valid frozen historical child | Keep the exact candidate. Deleted pushed tag, rewritten history or changed frozen refs block reservation. |
| Validated manual deployment, partial indexing, redirect, wrong public bytes or empty example report | No GitHub Release or Latest change. Never POST on resume. |
| Forged receipt, wrong repository, mixed attempts, altered notes, missing lock or expired artifact | Stop before accepting public proof. No fallback to current main. |
| Manual resume and automatic success, duplicate completion, older version finishing late | Same checks and ordering, one announcement per candidate, no duplicate upload or Latest regression. |

Extend resolver, reservation and Central Node tests, add provenance and
receipt fixtures, and cover permissions, job conditions and failure paths
in `scripts/test_release_workflow.py` and `scripts/test_tracing_workflows.py`.
Include new workflow paths in release-tooling CI. Test ref creation only
in local fixtures. With full history and reviewed inputs committed, run:

```sh
node --test scripts/*.test.mjs
node scripts/historical-release.mjs check
python3 -B -m unittest discover -s scripts -p 'test_*.py'
git diff --check
```

At implementation time only, set `0.58.0-SNAPSHOT`, review the policy
inputs, update unreleased notes, [publishing instructions](release-publishing.md)
and [checklist](release-confidence-checklist.md). Run affected suites and
three staged examples. Require automatic Integration Tests, Compatibility
and release-tooling checks on the same PR head. Inspect all four tracing
reports, Docker proof, JMH smoke and unsigned bundle rehearsal. Fixtures
do not establish live publication; that requires separate authorization.

## Planning review

Two independent read-only reviews used the same base. `gpt-6.3-astra`
(high) examined source identity and reservation. `gpt-6.2-sol` (medium)
examined public consumers, announcement timing and recovery. The
coordinator reconciled the workflow contract and owns final verification.
Token totals are unknown. No runtime, public API, dependency, packaging,
support policy, Stage D closure or 1.0 decision is included.

## Implementation evidence

The two implementation workers (`gpt-6.2-sol`, high) split provenance
and reservation from public byte and consumer verification. The
coordinator implemented workflow wiring, receipt handling, announcement
and policy updates. The independent reviewer (`gpt-6.3-astra`, high)
rechecked the fixes for receipt preparation before reservation, the
validation attempt guard, annotated tag identity and the independent
receipt artifact ID and digest recorded by the seal job.

The read-only monitor (`gpt-6.2-sol`, medium) found empty run-to-PR links
after [PR #64](plan-0.57.0.md#merge-and-ci) merged. The regression failed
before the fix. The fallback now requires exactly one association from
the tested head commit, never a conflicting run link. A second check
used GitHub GET responses for that PR and its 28 required jobs with a
simulated final version, dispatch and local ref inputs. This was not a CI
run for the new branch.

Local checks on Java 17:

- The Gradle root test and development repository tasks passed. The
  optional mapped-address test was skipped without an image, then all
  five test kit cases passed with `hazelcast/hazelcast:5.7.0` and the
  container proof script. Rebuilt examples against the staged snapshot
  passed 6/14/3 tests across Boot 2/3/4, including minimal suites.
- The new Gradle init script and JUnit verifier ran against clean source
  exports with cached dependencies. The 0.55.0 check compared resolved
  Toolkit JARs with the retained upload ZIP (23 tests); 0.12.3 used cached
  JARs for a two-line layout check (12 tests), not a signed ZIP comparison.
- All 46 Node and 148 Python tooling tests passed. On Windows the GPG
  fixture required Gpg4win with `TMPDIR` set to the absolute local build
  directory. The historical registry check, 13 policy tests and actionlint
  on the changed workflows passed.

Neither offline exercise authenticates a GitHub upload or proves live
Central availability. Automatic PR checks, artifact transfer and a real
publication remain separate. No signed release candidate was created.

## Merge and CI

[PR #65](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/65)
merged into main as `98b7e3bc45f09b6cf9f6c9787016828f52055259`.
Its tree matched the tested head `d6b9dd8d517165471fd2db68db369769699c89ee`.
The read-only GitHub monitor (`gpt-6.2-sol`, low) confirmed 34/34 checks
passed on that head, including [release tooling](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53217218472).

- [Integration attempt 1](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53217218436/attempts/1)
  failed in `NearCacheReconnectIntegrationTest`: the reader observed
  connected before the expected disconnect. The container report was
  missing. All three focused tests passed locally. The cause was not
  established; no assertion or source changed.
- [Integration attempt 2](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53217218436/attempts/2)
  passed `all-tests` in 10m 26s. Fresh reports showed ten tracing and
  five test kit cases, including Docker routing. Attempt 1 did not count.
- [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53217218471)
  passed 27/27 on attempt 1, including three tracing reports (ten tests
  each), Docker proof and 22 JMH smoke cases. Policy was complete with
  `no-protected-change`, nine Gradle cells, three Maven profiles, three
  historical upgrades and three direct cold rollbacks.
- [Unsigned rehearsal](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53217218471/artifacts/18432512452)
  passed at final coordinates with 161 example tests and all 21 evidence
  hashes verified. This did not test a live upload or announcement.
