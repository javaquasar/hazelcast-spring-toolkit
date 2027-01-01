# 0.57.0 plan: verify the exact Central bundle

**Stage D, merged without release.** Base: main
`e582aaeddece8e6cfddd3d42880a1d71045be3fd` after
[PR #63](plan-0.56.0.md#merge-and-ci). The maintainer requested implementation
within the [approved route](roadmap-to-1.0.md#approved-stages-to-100).
This increment addresses the [final payload criterion](library-audit.md#distribution).
It does not select a public version or authorize a release.

## Consumer outcome

Will an application compiled against published 0.55.0 run with the actual
artifacts about to be uploaded, and can it return to 0.55.0 with a cold
cache? Answer with the same application, settings and three JVM launches
as in [0.56.0](upgrade-guide.md#direct-upgrade-and-cold-rollback), but
load the candidate from the exact verified ZIP. Also check the separate
0.17.0 upgrade, Java API and Spring configuration metadata on those bytes.
Do not rebuild the toolkit between verification and upload.

## Evidence and choice

The [release workflow](../.github/workflows/release-central.yml) verifies
the signed ZIP, then recompiles examples from its contents. Keep that
source compatibility check. It cannot catch every linkage failure in an
already compiled client. The [root build](../build.gradle) only registers
API tasks for snapshots. [staged](../scripts/api_inputs.py) checks a
timestamped snapshot inventory. The [review gate](../scripts/api_review_gate.py)
reads it again, as do the [historical](../experiments/upgrade/upgrade.py)
and [direct](../experiments/upgrade/direct_inputs.py) runners.

Planning reproduced the boundary using two locally retained 0.55.0
archives. Both passed [structural validation](../scripts/central_bundle.py)
with 350 files each. The comparison used the 30 hashes in the
[direct baseline](../experiments/upgrade/direct-baseline.json). It did
not perform a new signature or network check.

| 0.55.0 archive | ZIP SHA-256 | Matches to published pins: main JAR / POM / module |
|---|---|---|
| [Dry run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53044825294) | `f3d3a515c2d4ac5750bcd8cc980e1d5a6e43287f6f6fc0fc609b2f91be30f365` | 0 / 10 / 0 |
| [Uploaded build](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53046818905/attempts/2) | `14ae095cfa3e70bcd83ed375eb770c569fc82adeb78241cbb8ce5cd363c50b69` | 10 / 10 / 10 |

All ten main JARs contained identical named file contents across the
two builds. This is not a binary incompatibility finding. It shows why
matching versions or comparing extracted class files cannot identify
the ZIP. With an independently supplied manifest digest, the existing
snapshot validator accepted the ten saved 0.55.0-SNAPSHOT modules and
rejected the extracted uploaded build with `Expected snapshot version`.
The 0.55.0 archive is an input control, not a valid upgrade to itself.

Replaying the checks costs another Java review, metadata comparison and
six consumer runs (three pairs and three sequences) per candidate.
Prefer this to maintaining an equivalence algorithm for timestamped
filenames, ZIP packaging and versioned dependencies. Record elapsed time,
report sizes and the slowest step in CI. Do not copy a snapshot verdict,
normalize away changed metadata or require old CI artifacts for new runs.

## Delivery order

### 1. Separate final coordinates from snapshot staging

**First regression:** give a synthetic ten-module repository with final
filenames, valid POMs, Gradle variants and a matching manifest to
`staged`. Keep its rejection as a permanent control. Make a separate
final-input test fail until the explicit reader accepts that same
inventory when its expected identity matches. Remove one module and
require failure even with a freshly generated manifest.

| Input | Trust boundary | Permitted result |
|---|---|---|
| Development snapshot | Existing timestamped stage and upstream manifest digest | Existing snapshot policy only |
| Rehearsal | Clean, isolated local repository generated at final coordinates without signing or publishing externally | Test the final reader and runners; never authorize handoff |
| Ordinary release, including a signed dry run | [Bundle verification](../scripts/verify_bundle.py) succeeded on this attempt and supplied the ZIP digest | Qualify these bytes only; dry runs still cannot reserve or upload |

- Keep snapshot mode the default. Do not infer the mode from a suffix,
  a repository path or the presence of signing material. Do not relax
  `validate_bundle` or introduce a skip-signature option for releases.
- In the signed path match the ZIP SHA-256 to `steps.verify.outputs.sha256`
  before extraction. Use the validated entries to populate a new empty
  repository and write a deterministic relative-path to SHA-256 manifest
  outside it. Check the full extracted tree, including non-runtime files,
  against the expected manifest. Never refresh the expected hashes from
  consumer output. Keep ZIP and manifest digests separate.
- Select exactly ten main JAR, POM and Gradle module triples by canonical
  path and final version. Validate coordinates, toolkit sibling versions,
  API and runtime variant filenames and binary hashes. Reuse POM graph
  and direct metadata checks. Reject duplicates, links, extra candidate
  payloads, timestamped files, foreign versions and repository fallback.
  Do not count source or Javadoc JARs as runtime inputs.

### 2. Run the existing consumers and reviews on those files

Expose the verification tasks in [Gradle](../gradle/api-compatibility.gradle)
for an explicit final input without registering a publication dependency.
Thread the same input choice through the report generator, independent
review, metadata and [upgrade build](../experiments/upgrade/build.gradle).
Keep the two Gradle invocations separate: API tasks take
`-PapiCandidateRepo`, upgrade tasks take `-PtoolkitStagingRepo`. Both
require the supplied version, manifest digest, expected checkout SHA and
attempt. Do not resolve the candidate from Central, project classes,
Maven Local or the snapshot stage.

| Check | Required evidence on the same candidate |
|---|---|
| `apiCompatibilityReview` | All ten modules from the manifest, pinned 0.17.0 comparison, reviewed findings, retained symbols and scanner checks. No unreviewed drift. |
| `metadataReport` | Matching contract, version, revision and inventory; no blocking configuration findings. Preserve advisory findings. |
| `checkUpgrade` | Three complete 0.17.0 pairs with caller checks and substitution controls. Preserve the independent Boot 2 logging controls. |
| `checkDirectUpgrade` | Three 0.55.0 -> candidate -> 0.55.0 sequences. Unchanged application and resources, fresh launches, expected runtime origins, cold miss and refill, no candidate sentinel after rollback. |
| Rebuilt examples | Boot 2, 3 and 4 tests executed from the same extracted bundle, with no silent skip or project substitution. |

Use Java 17 and Boot 2.7.18, 3.5.7 and 4.0.0. Local direct reports for
the 0.56.0 development work resolved Hazelcast and Hazelcast Spring
5.7.0 on all three lines. Check the resolved versions and hashes again,
including the eight toolkit JARs expected per starter. The rebuilt
5.5/5.6/5.7 snapshot matrix does not extend unchanged-binary coverage.

### 3. Require a complete result before handoff

1. Start with an incomplete result in a fresh directory. Record input
   kind, candidate SHA and version, run ID and attempt, manifest digest,
   verified ZIP digest for signed runs, per-module hashes and report
   references. Keep the candidate checkout distinct from workflow tools.
2. Verify each report against the same identity and actual loaded hashes.
   Reuse [direct validation](../experiments/upgrade/direct.py) and the
   historical verifier. Require exactly one result per check and Boot
   line, fresh launch IDs and correct phase order. Reject missing,
   skipped, duplicate, stale and mixed-attempt results. Never accept a
   snapshot policy report in place of final evidence.
3. Recheck the extracted inventory and original ZIP after all consumers.
   Only then mark the result complete. Retain reports and failure reasons
   separately from the upload ZIP, without credentials or signing data.
4. In ordinary tag and dispatch runs, including dry runs, require the
   signed result before saving the bundle for handoff. A failed or skipped
   qualification must block reservation and upload. Preserve the original
   digest through download and [reservation](../scripts/reserve-upload.mjs).
   Never retry an ambiguous upload. Keep the existing pinned historical
   branch of the workflow and legacy inventories unchanged; test that
   an ordinary request cannot take that exception.

## Verification before merge

- Extend [input tests](../scripts/api_inputs_test.py), review gate tests,
  [upgrade fixtures](../experiments/upgrade/test_direct_inputs.py) and
  [workflow tests](../scripts/test_release_workflow.py). Include a swapped
  JAR with regenerated checksums, wrong sibling or variant, baseline
  substitution, rewritten manifest, post-test mutation and missing Boot
  report. A valid rehearsal report must fail the signed handoff check.
- Exercise the actual workflow commands against local fixtures, including
  the ordinary tag, dispatch, dry-run and historical cases. Use fake
  repositories and existing [isolated ZIP tests](../scripts/test_bundle_gradle.py);
  no real refs, signing keys, Central upload, release dispatch or secrets.
- Add a credential-free rehearsal to automatic Compatibility on the PR
  head. Generate real final-coordinate publications in a disposable local
  directory, isolated from the snapshot stage and signed output. Run
  the checks above. Test the signed workflow boundary with fixtures;
  neither a fixture nor a successful PR is a verified signed release.
- At implementation time only, set `0.57.0-SNAPSHOT`, review the
  previous development baseline `0.56.0-SNAPSHOT` in the
  [policy](../gradle/compatibility-policy.json) and
  [verifier](../scripts/api_policy.py), and update unreleased notes and
  the [publishing guide](release-publishing.md). Keep both published
  baselines pinned and review any policy change independently.
- Require the existing automatic Integration Tests and Compatibility on
  one head: four tracing reports, two Docker proofs, 22 JMH smoke cases,
  nine Gradle cells, three Maven profiles, both upgrade paths and all
  named policy observations. Require release tooling and the new rehearsal.
  An authorized future signed run must produce its own evidence.

Focused commands for implementation (Java 17, full Git history, Python
with the dependencies in [release tooling](../.github/workflows/release-tooling.yml)):

```sh
python3 -B scripts/api_inputs_test.py
python3 -B scripts/api_review_gate_test.py
python3 -B scripts/api_policy_test.py
python3 -B -m unittest discover -s experiments/upgrade -p 'test*.py'
python3 -B experiments/upgrade/callers_test.py
python3 -B -m unittest discover -s scripts -p 'test_*.py'
node --test scripts/*.test.mjs
node scripts/historical-release.mjs check
git diff --check
```

## Ownership and limits

Planning used two read-only reviews of `e582aae`: `gpt-6.2-sol` (medium)
mapped input and binary checks; `gpt-6.3-astra` (high) reviewed workflow
ordering, historical isolation and rehearsal limits. The coordinator
compared the archives and reproduced the input failure. Token usage unknown.

For implementation the coordinator owns the input contract, Gradle,
workflow integration and combined verification. Assign one worker to
final repository validation and fixtures and another to upgrade evidence
and its negative tests, with disjoint files. Request independent review
of the upload boundary before merge.

## Implementation and review

The [runner](../scripts/final_payload.py) uses a temporary repository in
both modes. [Ordinary release builds](../.github/workflows/release-central.yml)
pass the digest from the existing signature verifier. The new
[Compatibility job](../.github/workflows/hazelcast-compatibility.yml)
only stages an unsigned rehearsal. See the [operator instructions](release-publishing.md#final-payload-check).
Snapshot tasks retain their timestamped input rules.

Two implementation workers (`gpt-6.2-sol`, medium) handled the shared
repository reader and the two upgrade reports respectively. The
coordinator integrated Gradle and the workflows. Independent review
(`gpt-6.3-astra`, high) identified four gaps. Require the existing named
consumer suites as well as origins, bind the summary and every retained
report to the handoff, reject a different upload attempt before
reservation, and retain comparison findings and sanitized failure details
even when the comparison cannot finish.

### Local verification

These are working-tree results based on `e582aae`, not evidence for a
committed PR head. The first workflow regression found no qualification
step; the snapshot review still named the previous milestone. Both
controls passed after integration.

- Java 17 module and example reports recorded 1,072 tests, no failures
  or skips. Gradle reused some unchanged tasks. The fresh test-kit run
  included the Docker mapped-address case with Hazelcast 5.7.0.
- The final unsigned run `local-057-b` completed in 742.69 seconds.
  Staging produced 300 files. All 30 runtime inputs matched the API
  and metadata reports. All 79 Java findings were reviewed and none
  of the 37 metadata findings blocked the comparison. Both upgrade
  paths passed on every Boot line; both Boot 2 logging controls passed.
  The slowest step was the rebuilt examples (402.60 seconds): Boot
  2/3/4 passed 52/60/49 tests with no skips. The summary and 21
  supporting files totalled 780,359 bytes. These are not Portal counts.
- All 132 release tooling Python tests and 29 Node tests passed.
  The historical registry check passed. The focused suites passed:
  23 input, 9 review, 13 policy, 33 upgrade and 18 caller tests.
  These checks overlap; do not sum them as unique tests.
- The saved 0.55.0 uploaded ZIP matched its known digest and all 30
  pinned payloads. This was an offline input check, not new signature
  verification. Revalidating saved snapshot reports required the
  original LF descriptor bytes from Git; a CRLF copy was rejected.

The full snapshot grid and Maven consumers ran separately on the PR.
No current signed candidate was built or uploaded.

No runtime, public API, dependency, support tier or packaging policy
change. Retained-data migration, rolling upgrades, reviewed main and tag
provenance, GitHub announcement timing, cumulative release review and
the 1.0 decision remain open. No tag, release or publication is planned.

## Merge and CI

[PR #64](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/64)
merged into main as `0dda217e868a3a0088cc2be98a3be8ad5754a2d6`.
Its tree matched the tested head `12cdfc216826ba6bf52c7eb65559475a8c7ec342`.
The read-only GitHub monitor (`gpt-6.2-sol`, low) reported 34 successful
checks on that head, attempt 1.

- [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53198257999):
  `all-tests` passed in 10m 01s, including Docker and ten tracing tests.
- [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53198258134):
  passed in 13m 16s. Three tracing reports passed ten tests each, with
  separate Docker proof and 22 JMH smoke cases. Policy was `complete`,
  `no-protected-change`. Nine Gradle cells, three Maven profiles, three
  historical pairs, three direct sequences and 25 observations passed.
- [Final bundle rehearsal](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53198258134/job/164739200361):
  11m 14s, unsigned `rehearsal` at final coordinates `0.57.0`. All ten
  payload triples, the 52/60/49 example tests, both Boot 2 logging
  controls and all 21 supporting hashes passed.

This was not a signed release. The [next plan](plan-0.58.0.md) covers
provenance and the boundary between upload and announcement.
