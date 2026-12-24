# Unreleased Changes

These are development milestones, not a list of published artifacts.
When preparing a combined release, include all relevant entries since the
last version verified on Maven Central.

## 0.18.0 milestone (in development)

Central ZIPs omit checksums of detached signatures, retaining the signatures
and all payload checksums. Release checks cover the aggregate and individual
module archives and bind the upload to the verified ZIP digest.

The shared JCache factory uses the public Hazelcast member provider. It
continues to bind to the supplied instance even when the configured mode
differs. Applications need no configuration changes.
