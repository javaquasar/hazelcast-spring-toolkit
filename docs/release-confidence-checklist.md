# Release Confidence Checklist

Use this checklist before creating or pushing a release tag. It is intentionally
shorter than the full publishing guide so it can be followed during an ordinary
patch or minor release.

## Milestone PRs

Follow the [development milestone checks](release-publishing.md#development-milestones)
on snapshots. The signed bundle, final version, tag and publication checks
below apply only to a separately authorized release.

## Ordinary Releases

Use [main plus tags](release-publishing.md#hybrid-release-strategy) by
default. Merge the final version and notes into `main`, check the exact SHA,
and choose one publication trigger. Do not create `milestone/*`, `release/*`
or a maintenance branch as part of this flow.

## Historical Candidates

- Check the [registry](release-registry.md), source SHA, existing tags and
  reviewed notes. Use [Prepare Historical Release](release-publishing.md#historical-releases)
  on `main`, preview first. Creating refs requires separate approval.
- Confirm `milestone/X` matches the source and `release/X` matches the
  calculated candidate. Do not push `vX` for historical preparation.
- Run the current release workflow on `main` with `historical_version=X`.
  Verify the candidate SHA before any real upload. Never retry an earlier
  workflow revision as a shortcut. Check the Portal for pending deployments.

## Before The Tag

1. Confirm the working tree has no tracked changes:

```bash
git status --short
```

Old local drafts and untracked artifacts are acceptable only if they are known
and intentionally excluded from the release commit.

2. With Docker available, run the same root test task used by the Central
   release workflow and the manual `release-confidence` suite. Check the
   task list for shared modules and examples, then review any skipped tests.

```bash
./gradlew test --dry-run
export HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0
marker=$(mktemp)
./gradlew :toolkit-test:clean test --no-build-cache --no-daemon
python3 -B scripts/check_testkit_container.py --since "$marker" --report build/testkit-proof.json
```

The image variable opts into the additional container backend test from
0.17.0. Without it, ordinary local tests skip this case by design.
For current candidates, inspect the `testkit-container-proof` artifact
from the compatibility baseline, manual Docker suites and release tests.
Match both SHAs, attempt and image. Require one fresh passing
`containerUsesMappedAddressAndSingleMemberRouting` case before the signed
build cleans the reports. Missing or skipped XML is not a pass. Historical
dispatches retain their original test command, including for versions
without the module. Published-consumer smoke does not run this check.

3. Run whitespace validation:

```bash
git diff --check
```

4. Build and sign the per-module and aggregate Central bundles together:

```bash
./gradlew clean centralBundleAll collectCentralAggregateBundle "-PreleaseVersion=<releaseVersion>" --stacktrace
```

5. Confirm the bundle exists:

```text
build/central-bundles/hazelcast-toolkit-<releaseVersion>-central-bundle.zip
```

6. Confirm the release notes exist and match the intended version:

```text
docs/releases/v<releaseVersion>.md
```

Run the same documentation gate used by the release workflow:

```bash
node --test scripts/*.test.mjs
python3 -B -m unittest discover -s scripts -p 'test_*.py' -v
node scripts/validate-release-notes.mjs <releaseVersion>
```

The Python tests require Python 3.10+, PyYAML 6.0.3, GnuPG and Java 17. They create
disposable keys and use a temporary Gradle project, never a release key.
Set `BUNDLE_TEST_GRADLE` to an installed matching Gradle executable for
offline use; otherwise the isolated wrapper downloads its distribution.

7. Verify generated publication metadata before uploading:

```bash
./gradlew clean publishMavenJavaPublicationToLocalStagingRepository "-PreleaseVersion=<releaseVersion>" --stacktrace
```

Inspect the staged module directories under:

```text
<module>/build/staging-repo/io/github/javaquasar/<artifact>/<releaseVersion>/
```

Each published module should contain:

- `.pom`
- `.module`
- main JAR
- `-sources.jar`
- `-javadoc.jar`
- `.asc` signatures for published artifacts
- checksum files in the final Central bundle

Spot-check generated POM metadata:

- `groupId` is `io.github.javaquasar`
- artifact ids use the `hazelcast-toolkit-*` public naming scheme
- version equals `<releaseVersion>`
- license, SCM, and developer metadata are present
- optional dependencies such as `hazelcast-spring` are not pulled into default
  starter runtime metadata unless explicitly requested by the consuming service

8. Keep release commands version-neutral in docs and notes. Prefer placeholders
   such as `<releaseVersion>` in reusable guides, and put concrete versions only
   in per-version release notes under `docs/releases/`.

## GitHub Actions Release Flow

The `Release to Maven Central` workflow starts on:

- manual `workflow_dispatch`
- pushed tags matching `v*`

For ordinary manual releases, the workflow derives the release version from the selected
branch's `gradle.properties`. For tag-based releases, it derives the version from
the tag and verifies that it matches `gradle.properties`. For example, pushing
`v0.12.0` requires the project version to be `0.12.0`.

The workflow:

- validates the versioned release notes and required release documentation before
  requesting access to the `maven-central` environment
- validates release secrets
- derives the short Gradle signing key id from the full signing subkey id
- runs the release integration test matrix
- verifies the [ZIP inventory](release-publishing.md#central-zip-inventory),
  including signatures against payload bytes and the configured signer.
  From 0.18.0, require 350 aggregate files (300 versioned), 50 signatures,
  no signature checksums and identical contents in the ten individual ZIPs.
- extracts the bundle and tests the available Boot 2, 3 and 4 examples with
  `-PusePublishedToolkit=true`, `-PtoolkitReleaseVersion=<releaseVersion>`
  and `-PtoolkitStagingRepo=<extracted-directory>`. The toolkit group resolves
  exclusively from this directory so missing artifacts fail the build.
- for ordinary releases, requires three historical upgrades, three cold
  rollbacks and three [retained rollbacks](upgrade-guide.md#rollback-with-retained-cache-data)
  including loss controls on the exact signed payload. Check `retained: 3`
  and the three retained report hashes before handoff. Snapshot and
  unsigned rehearsal reports cannot replace signed evidence.
- for real uploads, requires all public artifact URLs (18 through 0.16.x,
  20 from 0.17.0) to return 404
  before signing and again before upload; skips upload for manual dry runs
- saves only the verified aggregate, rechecks its SHA-256 after download
  and only then creates a durable `central-upload/X.Y.Z`
  reservation immediately before POST. [Investigate existing reservations](release-publishing.md#upload-reservations-and-recovery)
  before retrying. Do not retry an accepted deployment.
- shows the resolved version, tag, title, and notes file in the workflow summary
- for `AUTOMATIC`, invokes the shared finalizer after upload
- for `USER_MANAGED`, stops after recording the receipt. Publish manually
  in the Portal and dispatch the finalizer on main. No announcement yet.

## Manual Dry Run

Before pushing a tag, run the workflow manually with:

| Input | Value |
|---|---|
| `expected_sha` | Full reviewed main SHA for ordinary dispatch only |
| `publishing_type` | `USER_MANAGED` |
| `dry_run` | `true` |

Select the reviewed final `main` commit with `historical_version` blank
for an ordinary release, or use the historical inputs above. A dry run
does not upload to Central.

## Tag Commands

Only after explicit approval, for the ordinary tag-triggered path instead
of a real manual dispatch. Confirm the SHA belongs to the reviewed main history:

```bash
git tag -a "v<releaseVersion>" "<verifiedMainSHA>" -m "Release v<releaseVersion>"
git push origin "refs/tags/v<releaseVersion>"
```

Stop on a conflicting tag. Never move or delete a recorded milestone tag.

## After Publishing

Check [Finalize release](release-publishing.md#finalize-release) using
the original `source_run` and `source_attempt`. Require complete byte,
origin and consumer reports, then confirm the tag, GitHub Release and
reviewed notes match the pinned candidate. If verification fails, retry
finalization only. For additional diagnostics from the release revision
use the commands below. Omit Boot 4 for 0.12.3.

```bash
node scripts/check-central.mjs "<releaseVersion>" --wait
./gradlew :example-spring-boot2:test -PusePublishedToolkit=true "-PtoolkitReleaseVersion=<releaseVersion>"
./gradlew :example-spring-boot3:test -PusePublishedToolkit=true "-PtoolkitReleaseVersion=<releaseVersion>"
./gradlew :example-spring-boot4:test -PusePublishedToolkit=true "-PtoolkitReleaseVersion=<releaseVersion>"
```

Run the Central script from current main when checking older revisions
without that script. Use the `Integration Tests` / `published-consumer-smoke`
suite on the release revision with the explicit version. After verification
record the outcome in the [registry](release-registry.md).

## Related Docs

- [Release publishing guide](release-publishing.md)
- [Maven Central publishing notes](maven-central-publishing.md)
