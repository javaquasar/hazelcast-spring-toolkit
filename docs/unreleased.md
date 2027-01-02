# Unreleased Changes

These are development milestones, not a list of published artifacts.
When preparing a combined release, include all relevant entries since the
last version verified on Maven Central.

## 1.0.0 internal candidate (not published)

The [approved contract](stable-contract.md) defines the 1.x boundary.
See the [cumulative candidate notes](releases/v1.0.0.md) for all changes
since 0.55.0. The snapshot matrix and unsigned final-coordinate rehearsal
are separate checks. Neither signs or publishes the candidate.

## 0.70.0 milestone (merged, not published)

- Submit the [integrated contract review](stage-d-contract-review.md)
  with cumulative changes since 0.55.0, migration and rollback checks,
  exceptions and open decisions. Stage D remains open.
- Reject evidence that names a removed API as its own replacement.
  No API removal, freeze, signature or publication.

## 0.69.0 milestone (merged, not published)

- Document the [operator and data contract](stable-contract.md#operator-and-data-behavior)
  for HTTP probes, raw meter identities, tenant reads, independent
  reconnect, local expiry, Compact changes and rollback.
- Keep cached observations separate from strict reads. No new freshness,
  persistence, monitoring or server-upgrade guarantee.

## 0.68.0 milestone (merged, not published)

- Extend the [proposed contract](stable-contract.md#spring-activation-and-ownership)
  with effective defaults, optional classpaths, activation and shutdown.
- Test name-based health backoff and coexistence on Boot 2, 3 and 4,
  missing-instance diagnostics and managed client replacement after late
  startup failure. No starter default or lifecycle change.

## 0.67.0 milestone (merged, not published)

[Review the proposed Java contract](stable-contract.md#java-inventory)
for all ten modules. The direct comparison now retains JVM descriptors
and checks every type against a disposition, including unchanged types.
No API freeze or change to published modules.

## 0.66.0 milestone (merged, not published)

Distinguish an additional TCP connection from loss of the original
Near Cache reader in the local expiry sample. Check relay and lifecycle
history for each packaged consumer case and retain the evidence in CI.
Clarify when an uncached IMap client is required and why local TTL is
not a freshness deadline after reconnect. No runtime or API change.

## 0.65.0 milestone (merged, not published)

Reconcile candidate API evidence with final payload hashes, include schema
and member checks in qualification and retain independent reconnect
observations for the Stage D decision. No publication or contract freeze.

## 0.64.0 milestone (merged, not published)

Inject an invalid cache mode during the retained application migration.
Require exact Spring binding rejection and cleanup before restoring the
0.55.0 client. Verify unchanged clients and rebuilt examples separately.

## 0.63.0 milestone (merged, not published)

Verify reconnect observations against a separate uncached reader and
check fresh, stale and unavailable counts independently for each key.

## 0.62.0 milestone (merged, not published)

Verify rejection of adjacent mixed-minor Community members and successful
same-version recovery with data retained. No change to server support.

## 0.61.0 milestone (merged, not published)

Exercise Compact schema evolution, read-only rollback, replacement by an
old writer and incompatible field rejection on a live member. No changes
to application serializers or defaults.

## 0.60.0 milestone (merged, not published)

Compare all ten public Java APIs with published 0.55.0 in addition to
the historical 0.17.0 review. The direct comparison blocks unreviewed
changes in staged and ordinary final candidates.

## 0.59.0 milestone (merged, not published)

Added [retained rollback checks](upgrade-guide.md#rollback-with-retained-cache-data)
for all three Boot starters. A 0.55.0 client must read a candidate's
Compact update from a live JCache through both JCache and Spring Cache,
without loading or recreating data. Snapshot checks, unsigned rehearsals
and ordinary signed qualification now require this evidence in addition
to the historical upgrade and cold rollback. No runtime defaults changed.

## 0.58.0 milestone (merged, not published)

Ordinary release dispatch now requires the reviewed main SHA. Both
ordinary entry points check the merged PR tree and automatic CI results.
An upload no longer announces a release. After manual Portal publication,
run [Finalize release](release-publishing.md#finalize-release) on main
with the upload run ID and attempt. Automatic publication uses the same
public file and isolated consumer checks. No application changes required.

## 0.57.0 milestone (merged, not published)

The [final payload check](release-publishing.md#final-payload-check)
rehearses final coordinates without signing in Compatibility. Ordinary
release builds must run Java and configuration reviews, both binary
upgrade paths and rebuilt examples on the verified ZIP before upload.
Historical releases keep their pinned checks. This changes release
verification, not the library API, supported versions or runtime defaults.

## 0.56.0 milestone (merged, not published)

The [direct rehearsal](upgrade-guide.md#direct-upgrade-and-cold-rollback)
compiles each Boot example against published 0.55.0 and checks the same
application and settings on the snapshot and again on 0.55.0. It uses
disposable data, not a live rolling upgrade. The separate 0.17.0 comparison
remains mandatory. No library API, default or dependency change is required.
