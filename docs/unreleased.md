# Unreleased Changes

These are development milestones, not a list of published artifacts.
When preparing a combined release, include all relevant entries since the
last version verified on Maven Central.

## 0.57.0 milestone (in development)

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
