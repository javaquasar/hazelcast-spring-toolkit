# Unreleased Changes

These are development milestones, not a list of published artifacts.
When preparing a combined release, include all relevant entries since the
last version verified on Maven Central.

## 0.56.0 milestone (in development)

The [direct rehearsal](upgrade-guide.md#direct-upgrade-and-cold-rollback)
compiles each Boot example against published 0.55.0 and checks the same
application and settings on the snapshot and again on 0.55.0. It uses
disposable data, not a live rolling upgrade. The separate 0.17.0 comparison
remains mandatory. No library API, default or dependency change is required.
