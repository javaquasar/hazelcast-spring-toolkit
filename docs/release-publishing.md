# Release Publishing Guide

This document explains how to build signed release artifacts for `hazelcast-toolkit`
and how to publish them to Maven Central using the generated Central Portal bundles.

For the shorter pre-tag checklist, see
[release-confidence-checklist.md](release-confidence-checklist.md).

## Hybrid Release Strategy

Keep one development line on `main`. Pick the simplest path that fits:

| Situation | Source and refs | Action |
|---|---|---|
| Current version (default) | Reviewed final commit on `main`, immutable `vX.Y.Z` | Follow the ordinary path below. No milestone tag or release branch. |
| Several milestones shipped together | Same as current version | Include all changes since the last published version. No tags for skipped versions. |
| Older milestone must ship on its own | Registered source, `milestone/X.Y.Z` and frozen `release/X.Y.Z` | Use [historical preparation](#historical-releases) on demand, not on every merge. |
| Fixes for a supported older line | `maintenance/X.Y` from the last published tag of that line | Only with a support decision. Backport reviewed fixes, test the patch independently and keep fixes on main too. Never edit a historical candidate. |

For an ordinary release, merge a short-lived PR that sets the final version
and adds versioned notes. Verify the exact main SHA, checks and documentation.
Run a manual dry run with `expected_sha` set to that full SHA on main
and `historical_version` empty. With explicit
approval **either** push `vX.Y.Z` at that commit (real `USER_MANAGED` upload)
**or** dispatch the workflow on the same main commit and let it create the
tag. Never do both. If main moves, do not release its new tip by mistake.
Confirm the tag, GitHub Release, all public artifacts and consumer tests,
then record the final SHA as published. Resume development with a new snapshot.

The historical workflow is not a backport tool. The registry expects
first-parent main commits; a maintenance patch needs its own release review,
including the workflow revision, credentials policy and latest-release flag.

### Ordinary release provenance

Before signing (also on dry runs), check the exact main first-parent
commit, the merged PR targeting main, equality of the tested head and
merge trees and the successful automatic Integration Tests and Compatibility
attempts. A missing run or a different tested tree blocks the release.
Refresh the PR against main and retest before merging. Do not bypass a
mismatch after merge: prepare a new reviewed candidate. If GitHub omits
the merged PR link from a run, the exact head must identify that single
PR independently. A conflicting link is not eligible for this fallback.

Main may advance without replacing the selected commit. At reservation
the pushed tag must still resolve to it. Manual dispatch does not need
a pre-existing tag. Protect main, release and reservation refs, require
review of workflow changes and restrict the `maven-central` environment
to authorized releases. A merged PR plus passing tests does not establish
human approval. Keep required job names and provenance fixtures in sync
when reviewing CI changes.

## Development Milestones

1. Use short-lived branches from current `main`. Set `version` in
   `gradle.properties` to the target with a `-SNAPSHOT` suffix. Keep changes,
   migration guidance and verification scope in [unreleased notes](unreleased.md).
2. Run focused regression tests, then `./gradlew test` with Docker. Stage
   the snapshot in a clean, isolated filesystem repository and run all
   example consumers against it. These commands do not upload to Central:

```bash
./gradlew clean publishMavenJavaPublicationToDevelopmentRepository
./gradlew :example-spring-boot2:test :example-spring-boot3:test :example-spring-boot4:test -PusePublishedToolkit=true -PtoolkitStagingRepo=build/development-repo --rerun-tasks
```

   Snapshot builds use `build/development-repo`. They do not register the
   Central staging repository or bundle tasks. The examples default to the
   project version and resolve the toolkit group exclusively from this
   repository. Do not pass a final `-PreleaseVersion` to these checks.

3. Open a PR, review the combined diff, resolve findings and check the
   compatibility workflow and automatic `Integration Tests` / `all-tests`
   suite on the same PR head. Check the [required evidence](multi-agent-plan.md#github-monitor).
   Merge when approved. For deferred standalone
   milestones, register the merge SHA and review the versioned notes.
   No signing credentials, release tag or Central deployment are required.
   Do not use the release workflow for snapshots, even for a dry run.
4. On explicit release approval, select a reviewed revision. For an older
   milestone use [historical preparation](#historical-releases), never a
   version change on newer code. For a combined release, include every change since
   the last **published** version, including skipped milestones. Prepare a
   release PR with the final non-snapshot version and cumulative versioned
   notes. Preserve previously published notes and rerun the release checklist.
5. After publication, confirm the tag points at the selected release commit,
   the GitHub Release exists and all Maven Central POMs and JARs resolve.
   Run the published consumer suite with the explicit final version. Only
   then retire the corresponding unreleased entries. A failed upload does
   not block the next development branch. Check Central before any retry.

## Historical Releases

Use this path to ship one milestone after development has continued on
`main`. Process milestones in ascending order. Never merge a historical
release branch back into development.

### Register and preview

1. In a follow-up PR add the version, full first-parent merge SHA and
   publication status to the single JSON block in the [registry](release-registry.md).
   The version must be a stable `X.Y.Z`. Its source must declare that exact
   version or `X.Y.Z-SNAPSHOT`. For snapshots, review and commit
   `docs/releases/vX.Y.Z.md` on main before preparation. Keep the notes
   unchanged after preparation. A historical final version uses its original notes.
2. With the full Git history and all tags available, run
   `node scripts/historical-release.mjs check` after committing the inputs.
   The PR workflow runs the same check and local Git fixture tests.
   Neither writes repository refs. Previewing a snapshot creates only
   unreferenced Git objects and uses a disposable index.
3. In GitHub Actions, choose **Prepare Historical Release** on `main`,
   enter the version without `v` and leave `create_refs=false`. Confirm the
   candidate SHA and source. Published, unknown or conflicting versions
   are rejected. The workflow expects every POM and JAR (nine modules through
   0.16.x, ten from 0.17.0 including `hazelcast-toolkit-test`) to return
   HTTP 404. Any existing file, redirect, timeout or other status blocks it.

### Prepare without publishing

After explicit approval, repeat the same dispatch with `create_refs=true`.
It creates missing refs in one atomic push, without signing, uploading,
creating a GitHub Release or triggering the `v*` workflow:

| Ref | Target |
|---|---|
| `milestone/X.Y.Z` (tag) | Original registered merge SHA |
| `release/X.Y.Z` (branch) | That same SHA for a final version; otherwise a deterministic direct child changing only the project version and release notes |
| `vX.Y.Z` (release tag) | Not created by preparation. An existing tag must match the candidate exactly. |

Matching refs are reused. Do not edit them. A mismatch fails rather than
overwriting an existing branch or tag. Protect `milestone/*` against updates
and deletions in GitHub tag rulesets; the automation itself only creates
missing refs. A milestone tag is not evidence of publication.

### Publish separately

1. Do **not** dispatch from `release/X.Y.Z` or retry an old upload run:
   that revision may lack the current safeguards. Run **Release to Maven
   Central** from `main` with `historical_version=X.Y.Z` and `dry_run=true`.
   Check its summary and signed bundle tests. This uses the current workflow
   and tools, but checks out the validated candidate SHA for Gradle, release
   notes and the GitHub Release. The 0.12.3 baseline has Boot 2 and 3
   examples only. Newer baselines also test Boot 4.
2. Confirm no pending or accepted deployment in the Central Portal. A public
   404 cannot rule one out. With separate publication approval, use the same
   inputs and `dry_run=false`. Start with `USER_MANAGED` after token rotation.
   The workflow preflights Central before signing and again before upload.
   A failed preflight requires investigation, not a version bump or retry.
3. Follow the [post-publication checklist](release-confidence-checklist.md#after-publishing).
   Historical releases are not forced to be Latest. Update registry status
   and unreleased notes by PR. Keep source SHAs and prior release notes intact.

### Final payload check

Ordinary release builds, including signed dry runs, verify the signatures
and ZIP inventory first. The [qualification runner](../scripts/final_payload.py)
checks that ZIP against the digest from the verification step before
extracting it. It verifies all ten JAR/POM/module triples and checks:

- Java API review and Spring configuration metadata against pinned 0.17.0;
- unchanged applications on Boot 2, 3 and 4, including the 0.17.0 upgrade
  and the [0.55.0 cold rollback](upgrade-guide.md#direct-upgrade-and-cold-rollback);
- a separate [retained rollback](upgrade-guide.md#rollback-with-retained-cache-data)
  per starter, including the missing-record control. Require `retained: 3`
  and `upgrade/retained/boot{2,3,4}/report.json` in the evidence inventory;
- Boot 2 logging with Gradle metadata and POMs, then freshly rebuilt
  examples with class origin checks.

The runner checks a private copy of the eleven upgrade and logging
reports. Their hashes must still match after the example tests and at
summary creation. It rechecks the full extracted tree and ZIP after testing.
Inspect the separate `final-payload-<run>-<attempt>` evidence artifact.
Require a complete signed result for the candidate commit, version,
run attempt and ZIP SHA-256. A missing, stale or failed check stops
handoff before reservation. The historical workflow uses the pinned
candidate and its own rebuilt examples, not current binary fixtures.

For a **local unsigned rehearsal** on Java 17, run from the project root
in a dedicated checkout with Python 3 and a fresh run identifier:

```sh
export EXPECTED_SHA=$(git rev-parse HEAD)
export POLICY_RUN=local-$(date +%s)
version=$(sed -n 's/^version=//p' gradle.properties)
python3 -B scripts/final_payload.py rehearsal "${version%-SNAPSHOT}"
```

Compatibility runs the same command on the PR head. Gradle stages
final coordinates in a temporary filesystem repository. This requires
no signing key, Portal token or release dispatch. Dependencies and pinned
baselines must be available. Inspect `build/final-payload/<run>/report.json`
and the adjacent manifest and reports. Do not reuse the run directory.
The rehearsal cannot substitute for signature verification or authorize
an upload, even if its version and all runtime JARs match a later build.

The signed handoff rechecks the digest of the summary and its referenced
evidence before saving the ZIP. A separate attempt check runs before
reservation. If the upload job alone fails **before reservation**, recheck
Central and the reservation first. A new attempt must include validation,
build and qualification; rerunning only the upload cannot reuse a previous
attempt. After reservation follow the recovery rules below instead.

### Upload reservations and recovery

The current workflow saves the verified ZIP before upload. A separate job
downloads that artifact, rechecks public URLs and remote refs and atomically
creates `central-upload/X.Y.Z` at the build commit before the POST. This
non-release tag is a durable reservation, **not** proof of publication.
It blocks another upload even during indexing or manual approval. Neither
preparation nor a dry run creates it. Releases run serially.

- If a reservation exists, inspect the original run and Central Portal first.
  Complete a pending deployment there. Never submit the ZIP a second time.
  For a failed verification or announcement, use [Finalize release](#finalize-release).
- A timeout or crash after reservation is ambiguous. Keep the reservation
  until the owner confirms the upload was never accepted or was conclusively
  dropped, and the public preflight is clear. Only then may an explicitly
  authorized maintainer remove that specific reservation and retry. Never
  remove the milestone tag. Keep reservations for published versions.
- The reservation covers this workflow, not outside uploads or historical
  runs before the guard existed. Always check the Portal separately.

## Release Documentation Gate

Release notes are the source of truth for the corresponding GitHub Release.
Before starting a release, copy [releases/TEMPLATE.md](releases/TEMPLATE.md) to
`docs/releases/v<releaseVersion>.md` and replace every placeholder.

The `Release to Maven Central` workflow validates documentation immediately after
it resolves the project version, before it reads release secrets or starts the
test and publishing work. The gate checks that:

- the version uses semantic versioning;
- `README.md`, the compatibility matrix, the release-confidence checklist, this
  guide, and the versioned release-notes file exist and are committed;
- the first non-empty line is exactly
  `# Release Notes: v<releaseVersion>`;
- `## Compatibility` and `## Verification` exist and contain text;
- the release notes contain no `TODO`, `TBD`, `FIXME`, or `<releaseVersion>`
  placeholders.

Run the same validation locally before pushing the release tag:

```bash
node --test scripts/*.test.mjs
node scripts/validate-release-notes.mjs <releaseVersion>
```

## Published Modules

The current public release set includes:

- `toolkit-core`
- `toolkit-runtime`
- `toolkit-scan-api`
- `toolkit-scan-reflections`
- `toolkit-metrics-spring`
- `toolkit-spring-common`
- `toolkit-spring-boot2`
- `toolkit-spring-boot3`
- `toolkit-spring-boot4`

Published artifact IDs use the `hazelcast-toolkit-*` prefix. Module directory names
in this repository stay unchanged; only the published Maven `artifactId` values differ.

## Prerequisites

Before running a signed release build, make sure you have:

- Java 17 available
- working Gradle execution in this repository
- an ASCII-armored PGP private key for signing, or a configured local GPG installation
- the matching signing password
- the intended release version

This build accepts signing and release settings through Gradle properties:

- `releaseVersion`
- `signingKey`
- `signingPassword`
- `signingKeyId` (optional)
- `useGpgCmd=true` (optional alternative to in-memory keys)

You can pass them on the command line, or place them in a local uncommitted
`gradle-local.properties` file.

Example `gradle-local.properties`:

```properties
releaseVersion=<releaseVersion>
signingKey=-----BEGIN PGP PRIVATE KEY BLOCK-----
...
-----END PGP PRIVATE KEY BLOCK-----
signingPassword=your-passphrase
```

## Step 1: Run The Signed Local Staging Build

This step creates Maven publications for every published module under each module's
local staging repository.

```bash
./gradlew clean publishMavenJavaPublicationToLocalStagingRepository "-PreleaseVersion=<releaseVersion>"
```

What this should produce for each published module:

- main JAR
- `-sources.jar`
- `-javadoc.jar`
- `.pom`
- `.module`
- `.asc` signature files when signing is configured

Artifacts are written under:

```text
<module>/build/staging-repo/io/github/javaquasar/<artifact>/<version>/
```

## Step 2: Verify That Signing Really Happened

If signing is configured correctly, signing tasks should run and `.asc` files should
appear next to the published artifacts.

Things to verify:

- `.asc` files exist for JARs, POMs, and module metadata
- `-sources.jar` exists
- `-javadoc.jar` exists
- generated POM metadata looks correct

If signing tasks are skipped, the build may still succeed locally, but the artifacts
are not ready for Maven Central upload.

## Step 3: Build The Central Portal Bundles

On a reviewed final build, generate the individual ZIPs and the one uploadable
aggregate from the same clean staging trees in one invocation:

```bash
./gradlew clean centralBundleAll collectCentralAggregateBundle "-PreleaseVersion=<releaseVersion>"
```

Collected bundle location:

```text
build/central-bundles/hazelcast-toolkit-<releaseVersion>-central-bundle.zip
```

The diagnostic per-module ZIPs are under:

```text
<module>/build/central/<module>-<version>-central-bundle.zip
```

Each ZIP should contain Maven repository layout entries, including:

- signed JARs
- signed `-sources.jar`
- signed `-javadoc.jar`
- signed `.pom`
- `.module`
- checksums

### Central ZIP inventory

From 0.18.0, count **35 files per module**: five payloads, five detached
signatures, twenty payload checksums and five repository metadata files
(`maven-metadata.xml` and its checksums). The ten-module ZIP therefore has
300 versioned files and 50 metadata files. Directories do not count.
The ZIP tasks omit only `.asc.md5`, `.asc.sha1`, `.asc.sha256` and
`.asc.sha512`. The staging repository retains them. This follows
[Sonatype's checksum policy](https://central.sonatype.org/publish/requirements/).
Older releases retain 55 files per module, with nine modules before 0.17.0.
Selection depends on the built version, not the dispatch mode.

The workflow checks every expected path, checksum, coordinate and detached
signature before extraction. It compares the optimized aggregate to the
individual ZIPs byte for byte by entry and records counts in the job summary.
Only the verified aggregate is saved. The upload job must match its SHA-256
before reserving the version. On failure check the build SHA, inventory,
signing subkey and artifact from that run. Never edit a signed ZIP or
substitute a digest. If a reservation exists, follow
[recovery](#upload-reservations-and-recovery) before any further action.

After publication, compare the public version directories and the Portal
Usage Center delta for the same month and namespace. Record reporting lag
and unrelated uploads. A 350-file ZIP is not a measurement of quota usage.
See the [0.18.0 baseline](plan-0.18.0.md#baseline-and-target).

## Optional Convenience Step: Collect Per-Module Bundles Into One Folder

If you do not want to browse each module directory manually, use the root helper task:

```bash
./gradlew collectCentralBundles "-PreleaseVersion=<releaseVersion>"
```

Collected bundle location:

```text
build/central-bundles/
```

## Step 4: Run A Final Release Verification Pass

Before uploading anything, run the release-confidence matrix:

```bash
./gradlew :toolkit-runtime:test
```
```bash
./gradlew :toolkit-spring-boot2:test
```
```bash
./gradlew :toolkit-spring-boot3:test
```
```bash
./gradlew :toolkit-spring-boot4:test
```
```bash
./gradlew :example-spring-boot2:test
```
```bash
./gradlew :example-spring-boot3:test
./gradlew :example-spring-boot4:test
```

After Maven Central shows the release as available, switch to the post-release
verification branch and run the consumer examples against the published
artifacts instead of the local Gradle projects:

```bash
./gradlew :example-spring-boot2:test -PusePublishedToolkit=true "-PtoolkitReleaseVersion=<releaseVersion>"
```
```bash
./gradlew :example-spring-boot3:test -PusePublishedToolkit=true "-PtoolkitReleaseVersion=<releaseVersion>"
./gradlew :example-spring-boot4:test -PusePublishedToolkit=true "-PtoolkitReleaseVersion=<releaseVersion>"
```

The Boot 2 smoke verifies the published Boot 2 starter in a minimal consumer
application with actuator, toolkit metrics, and diagnostic endpoint properties
enabled. The Boot 3 example verifies the published Boot 3 starter in the demo
application, including default `jcache` Spring Cache mode, explicit `native`
mode, actuator, and metrics wiring. The Boot 4 example runs both a minimal
member and a full member/client test with Hibernate 7, JCache, native Spring
Cache and health checks.

The same check is available from GitHub Actions:

1. Open `Integration Tests`.
2. Select the `published-consumer-smoke` suite.
3. Enter the published toolkit version. Only leave it blank if the selected
   revision has that exact non-snapshot version in `gradle.properties`.

The workflow checks the POM and JAR of each published module before starting
Gradle. Run `node scripts/check-central.mjs <releaseVersion>` to check availability
locally. This diagnostic suite never substitutes for the receipt-bound
[publication checks](#finalize-release).
If verification fails, inspect the Central Portal deployment before retrying
the failed job. Do not upload the same version again.

The `Release to Maven Central` workflow runs this release-confidence matrix before
it builds and uploads the Central Portal bundle. If these checks fail, no upload
is attempted.

The `Integration Tests` workflow selects `all-tests` on pull requests.
New PR revisions cancel superseded automatic runs for that PR. Manual
dispatch remains available for targeted diagnostics and post-publication
checks. A manual run cannot substitute for a missing automatic PR check.
Current release tests retain the 5.7 tracing report before cleaning for
the bundle. Historical candidates do not require the new tracing suite.

Available suites:

- `docker`: runs `:toolkit-spring-boot3:test` and `:toolkit-test:test`, including
  the optional cluster test with `HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0`.
- `release-confidence`: runs the release-confidence matrix listed above.
- `published-consumer-smoke`: runs the Boot 2, 3 and 4 examples against
  published Maven artifacts for the entered toolkit version.
- `all-tests`: runs `./gradlew test` for the whole repository.

You should also verify that release notes and public documentation match the code:

- `README.md`
- `docs/compatibility-matrix.md`
- `docs/observability.md`
- `docs/performance.md`
- `docs/releases/v<releaseVersion>.md`

For every release, also verify that `com.hazelcast:hazelcast-spring`
remains optional for default `jcache` users and is not exposed through starter
runtime metadata:

```bash
./gradlew :toolkit-spring-boot2:dependencyInsight --configuration runtimeClasspath --dependency hazelcast-spring
./gradlew :toolkit-spring-boot3:dependencyInsight --configuration runtimeClasspath --dependency hazelcast-spring
./gradlew :toolkit-spring-boot4:dependencyInsight --configuration runtimeClasspath --dependency hazelcast-spring
```

Each command should report:

```text
No dependencies matching given input were found
```

## Step 5: Upload The Bundle To Maven Central

This repository can upload the aggregate Central Portal bundle from GitHub Actions.
The recommended first-release mode is `USER_MANAGED`: GitHub uploads the bundle,
Central validates it, and you press Publish manually in the portal.

### GitHub Actions Release Flow

Create these repository secrets:

- `SIGNING_KEY`: ASCII-armored private signing key
- `SIGNING_KEY_ID`: signing subkey id, for example `50C2783D878EDB17`
- `SIGNING_PASSWORD`: signing key passphrase
- `CENTRAL_PORTAL_USERNAME`: Central Portal user token username
- `CENTRAL_PORTAL_PASSWORD`: Central Portal user token password

Use the 16-character signing subkey id for `SIGNING_KEY_ID`, not the primary key
id. For the current release key this is `50C2783D878EDB17`; the primary key is
`7DF564CB21D0D295`. The workflow passes Gradle the short 8-character id
`878EDB17` required by the signing plugin, then verifies that generated `.asc`
signatures were made with the full configured signing subkey before upload.

Note: keep the full signing subkey id in GitHub secrets. The workflow derives the
short Gradle-compatible id from it, so Gradle can sign successfully while the
post-build verification still proves that the bundle was signed by the intended
subkey.

Then either:

1. Run `Release to Maven Central` manually from the verified final `main` commit. The workflow
   reads `<releaseVersion>` from `gradle.properties`.
2. Push a release tag such as `v<releaseVersion>`.

Tag-triggered releases use `USER_MANAGED`. Manual releases can use either
`USER_MANAGED` or `AUTOMATIC`. A tag-triggered version must match the version in
`gradle.properties`. An accepted upload saves a receipt, not a GitHub
Release. Only [finalization](#finalize-release) may announce the version.

### Conflicting Tags

Stop if a tag points to another commit. Inspect its source, deployment
history and public artifacts. Never move a milestone or published tag.
Use a new reviewed version for changes to a frozen release.

### Manual GitHub Actions Run

Use a dry run first to verify secrets, Docker/Testcontainers, signing, and bundle
assembly without uploading anything to Central Portal:

1. Open the repository on GitHub.
2. Open `Actions`.
3. Select `Release to Maven Central`.
4. Click `Run workflow`.
5. Select `main` containing the final version in `gradle.properties`. Leave
   `historical_version` blank and enter the full reviewed `expected_sha`
   for an ordinary release. Leave `expected_sha` blank for historical dispatch.
6. Select `publishing_type`: `USER_MANAGED`.
7. Leave `dry_run`: `true`.
8. Click `Run workflow`.
9. Confirm the automatically resolved version, tag, title, and notes file in the
   workflow summary.
10. If the `maven-central` environment requires approval, approve the deployment.

When the dry run is green, confirm the SHA has not changed. For the manual
publication path only, run the workflow again from that same commit with:

```text
expected_sha = <verifiedMainSHA>
publishing_type = USER_MANAGED
dry_run = false
```

This uploads the bundle but still leaves the final publish action manual in the
Central Portal. Use `AUTOMATIC` only after a previous `USER_MANAGED` release has
validated cleanly.

After a `USER_MANAGED` upload succeeds:

1. Open `https://central.sonatype.com/publishing`.
2. Wait for the deployment to reach `VALIDATED`.
3. Publish it manually.
4. Run [Finalize release](#finalize-release) after publication.

### Finalize release

For `USER_MANAGED`, open **Actions > Finalize release > Run workflow**
on `main`. Enter `source_run` and `source_attempt` from the successful
upload summary, not the deployment UUID, a dry run or a later retry.
For `AUTOMATIC` the caller invokes the same verifier after the upload.
Never use an upload rerun to recover a missing announcement.

The verifier checks the source workflow, successful upload job and
the receipt ID and digest recorded by the separate seal job for that
attempt, original artifact IDs and SHA-256, main history, lock, notes,
tag and any frozen historical refs. For ordinary releases it replays the
signed qualification handoff. It downloads all 20 public POMs and main
JARs (18 through 0.16.x) and compares bytes to the ZIP. Missing or
transient responses have bounded retries. The pinned checkout runs fresh
Java 17 consumers with Central as its only dependency repository.
Inspect `published-<run>-<attempt>` for the receipt, inventory, origin
proof, JUnit XML and complete report. A Portal status or HEAD response
alone is insufficient.

Only a successful verifier can request announcement. Dispatch creates
the tag at the candidate SHA as part of release creation if absent.
Matching releases are left untouched. Conflicting notes, targets or
drafts stop the run. Historical, prerelease and delayed older versions
do not replace the latest stable version.

If publication succeeded but indexing, consumers or announcement failed,
fix the cause and dispatch **Finalize release** again with the same original
inputs. This reruns verification, never signing or uploading. A failed
consumer does not withdraw artifacts from Central. Missing, inconsistent
or expired evidence, or an uncertain POST, requires owner investigation;
do not reconstruct proof from a new build or clear the reservation.

Use `AUTOMATIC` only after at least one `USER_MANAGED` release has validated cleanly.

## Ready-To-Copy Upload Set

Use the aggregate file from:

```text
build/central-bundles/hazelcast-toolkit-<releaseVersion>-central-bundle.zip
```

Expected published modules for `<releaseVersion>`:

- `hazelcast-toolkit-core`
- `hazelcast-toolkit-runtime`
- `hazelcast-toolkit-scan-api`
- `hazelcast-toolkit-scan-reflections`
- `hazelcast-toolkit-metrics-spring`
- `hazelcast-toolkit-spring-common`
- `hazelcast-toolkit-spring-boot2`
- `hazelcast-toolkit-spring-boot3`
- `hazelcast-toolkit-spring-boot4`

### Central Portal Upload Table

| Bundle file | Deployment name | ArtifactId | Description |
|---|---|---|---|
| `hazelcast-toolkit-core-<releaseVersion>-central-bundle.zip` | `hazelcast-toolkit-core-<releaseVersion>` | `hazelcast-toolkit-core` | Core annotations for Hazelcast Compact serialization and IMap listener registration. |
| `hazelcast-toolkit-metrics-spring-<releaseVersion>-central-bundle.zip` | `hazelcast-toolkit-metrics-spring-<releaseVersion>` | `hazelcast-toolkit-metrics-spring` | Micrometer binders and diagnostic metrics support for Hazelcast near-cache and Hibernate L2. |
| `hazelcast-toolkit-runtime-<releaseVersion>-central-bundle.zip` | `hazelcast-toolkit-runtime-<releaseVersion>` | `hazelcast-toolkit-runtime` | Shared runtime support for Hazelcast client creation, naming, compact registration, cache mode settings, and config customization. |
| `hazelcast-toolkit-scan-api-<releaseVersion>-central-bundle.zip` | `hazelcast-toolkit-scan-api-<releaseVersion>` | `hazelcast-toolkit-scan-api` | Scanner abstraction used by Hazelcast Toolkit. |
| `hazelcast-toolkit-scan-reflections-<releaseVersion>-central-bundle.zip` | `hazelcast-toolkit-scan-reflections-<releaseVersion>` | `hazelcast-toolkit-scan-reflections` | Reflections-based scanner implementation for annotated Hazelcast types. |
| `hazelcast-toolkit-spring-boot2-<releaseVersion>-central-bundle.zip` | `hazelcast-toolkit-spring-boot2-<releaseVersion>` | `hazelcast-toolkit-spring-boot2` | Spring Boot 2 starter for Hazelcast client integration, compact types, listeners, Hibernate L2, metrics, and configurable Spring Cache mode. |
| `hazelcast-toolkit-spring-boot3-<releaseVersion>-central-bundle.zip` | `hazelcast-toolkit-spring-boot3-<releaseVersion>` | `hazelcast-toolkit-spring-boot3` | Spring Boot 3 starter for Hazelcast client integration, compact types, listeners, Hibernate L2, metrics, near-cache observability, and configurable Spring Cache mode. |
| `hazelcast-toolkit-spring-boot4-<releaseVersion>-central-bundle.zip` | `hazelcast-toolkit-spring-boot4-<releaseVersion>` | `hazelcast-toolkit-spring-boot4` | Spring Boot 4 starter for Hazelcast client integration, compact types, listeners, Hibernate L2, metrics, Actuator support, and configurable Spring Cache mode. |
| `hazelcast-toolkit-spring-common-<releaseVersion>-central-bundle.zip` | `hazelcast-toolkit-spring-common-<releaseVersion>` | `hazelcast-toolkit-spring-common` | Shared Spring integration components, including listener auto-registration. |

## Recommended Release Commands

For a normal signed release build:

```bash
./gradlew clean publishMavenJavaPublicationToLocalStagingRepository "-PreleaseVersion=<releaseVersion>"
./gradlew collectCentralBundles "-PreleaseVersion=<releaseVersion>"
./gradlew :toolkit-runtime:test :toolkit-spring-boot2:test :toolkit-spring-boot3:test :toolkit-spring-boot4:test :example-spring-boot2:test :example-spring-boot3:test :example-spring-boot4:test
```

If you prefer to separate packaging and verification:

```bash
./gradlew clean publishMavenJavaPublicationToLocalStagingRepository "-PreleaseVersion=<releaseVersion>"
./gradlew collectCentralBundles "-PreleaseVersion=<releaseVersion>"
./gradlew :toolkit-spring-boot2:test
./gradlew :toolkit-spring-boot3:test
./gradlew :toolkit-spring-boot4:test
```

## Release Checklist

Before publishing, confirm all of the following:

- signing keys are loaded
- signing tasks are not skipped
- `.asc` files are present
- `sources` and `javadoc` JARs are present
- generated POM metadata is correct
- `collectCentralBundles` succeeds
- Boot 2, Boot 3, Boot 4, and consumer smoke test suites are green
- release notes match the actual module set

## Notes

- `toolkit-test` is a test-scope consumer artifact from 0.17.0 onward.
  Verify it with the Boot 3 example from the same revision. Do not run that
  example from current main against a nine-module historical version.
- `toolkit-testcontainers` is internal test infrastructure and is not published
- `example-spring-boot2` is a minimal consumer smoke app, not a published library
- `example-spring-boot3` is a runnable example application, not a published library
- `example-spring-boot4` is a runnable example application, not a published library
- `SECRETS.md` contains the Windows-oriented operator notes for signing key setup

Only for an approved ordinary tag-triggered release, use the
[verified SHA commands](release-confidence-checklist.md#tag-commands).
