# 0.18.0 plan: smaller Maven Central releases

**Status:** in development on `0.18.0-SNAPSHOT`, based on `ce68d9a` after
[0.17.0](release-registry.md). P1-P3 cover packaging and verification;
the [C1a decision](compatibility-matrix.md#jcache-instance-binding) is
independent. Signed release and post-publication measurements remain pending.

## Baseline and target

Remove 200 redundant files per ten-module release without removing a module,
changing a dependency, or weakening signature or payload verification.
[Sonatype's requirements](https://central.sonatype.org/publish/requirements/)
do not require checksums for detached signatures. Its
[usage guide](https://central.sonatype.org/publish/reducing-publishing-usage/)
identifies these extra files in Gradle builds.

We counted non-directory entries in the [actual 0.17.0 upload](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51460980158/artifacts/17716594897)
and listed all ten public version directories under
[io.github.javaquasar](https://repo.maven.apache.org/maven2/io/github/javaquasar/).
Filtering the ZIP inventory in memory gave the following result. This was
not a new upload.

| Files across ten modules | 0.17.0 | After filtering |
|---|---:|---:|
| Main, sources and Javadoc JARs, POMs and Gradle module files | 50 | 50 |
| Detached signatures | 50 | 50 |
| Payload checksums (MD5, SHA-1, SHA-256, SHA-512) | 200 | 200 |
| Checksums of signatures | 200 | 0 |
| Versioned files | 500 | 300 |
| Repository-level Maven metadata and checksums | 50 | 50 |
| Total ZIP entries excluding directories | 550 | 350 |

The ZIP shrinks by **36.4% in file count**. The target for public version
directories is **40% fewer files**, from 50 to 30 per module. Neither is
a measured reduction in the Portal's organization-wide usage. At the observed
1,000-file monthly limit, three releases at 300 would use 900 files only
if Central counts them that way and no other publishing consumes the budget.
Do not encode account limits or increase the release cadence on this estimate.

## Delivery order

### P1. Specify the inventory before changing Gradle

**Owner:** test designer. Add a reusable archive check and fixtures under
`scripts/`. Read the ZIP directory before extraction. Count regular files
by module, version and category. Report missing and unexpected paths, not
just totals. Use an explicit expected module list consistent with
[`check-central.mjs`](../scripts/check-central.mjs); keep its public POM/JAR
availability check separate from archive validation.

- Start with a synthetic one-module legacy archive: 55 files, including
  20 signature checksums. The new policy must reject it and accept the
  filtered 35-file equivalent. Repeat for ten modules and the aggregate.
- Require exactly five payloads per module, each with a matching `.asc`
  and four valid payload checksums. Check coordinates, version and nonempty
  contents. Count repository metadata separately. Reject duplicate paths,
  unsafe paths, stale versions, extra classifiers, corrupt payloads, a
  missing signature replaced by an extra file, or a single forbidden suffix.
- Test legacy and current policy selection explicitly. Existing frozen
  candidates retain their original inventory and module counts. Do not
  exempt future historical builds of optimized versions from the new policy.

**Exit:** fixture tests demonstrate both the regression and the expected
inventory without production keys or network access. No upload job changes yet.

### P2. Filter both ZIP paths

**Owner:** coordinator, after P1. In [build.gradle](../build.gradle) share
one ZIP-only rule between `centralBundleZip` and `centralBundleAggregate`.
Exclude only paths ending in `.asc.md5`, `.asc.sha1`, `.asc.sha256` or
`.asc.sha512`. Do not delete staged files, disable checksum generation,
exclude `.asc`, or alter signing, snapshot repositories or publication metadata.

The snapshot build deliberately registers no Central tasks. Test the actual
ZIP tasks in a disposable copy of tracked build inputs with a synthetic
final version in **that copy only**, isolated Gradle home and no credentials.
Seed all ten module staging trees with fixture files. Run
`./gradlew centralBundleAll centralBundleAggregate -x publishMavenJavaPublicationToLocalStagingRepository`
there, without `clean`. Check the task graph excludes publishing and signing
and compare staging hashes before and after. Never change the working
snapshot version or invoke the release workflow for this test.

Compare uncompressed paths and bytes to the same input tree minus the four
suffixes. The union of per-module ZIPs must equal the aggregate. Removing
the filter from either ZIP task must fail its corresponding test. Inspect
the ZIP task outputs directly: the two collection tasks share a destination.
Keep the current ten-module budget of 300 versioned files and 50 repository
files explicit. A new module or Gradle layout requires a reviewed baseline,
not broader exclusions.

**Exit:** all 50 signatures and 200 payload checksums survive unchanged.
Reverting this isolated change restores legacy packaging before upload.

### P3. Enforce the budget and verify consumers

**Owner:** coordinator, after P2. In [the release workflow](../.github/workflows/release-central.yml)
use the reviewed workflow revision for validation tools and the selected
build revision for artifacts. For optimized builds, extend the signed build
step to run `clean centralBundleAll collectCentralAggregateBundle` in one
Gradle invocation on the same SHA. Both ZIP paths then share the same signed
staging trees. Inspect all ten module ZIPs in their respective `build/central`
directories and compare their union with the aggregate before extraction.
Save only the exact validated aggregate, never a wildcard of module ZIPs.
Preserve signer checks and validate
each payload/signature pair against the expected signing key. Exercise
wrong-key and altered-file failures with disposable test keys.

Write the module count, versioned count, metadata count, signature count,
forbidden paths and total to the Actions summary. Fail on missing files
even below budget. Demonstrate that failed checks cannot reach reservation
or upload. Pass the validated ZIP's SHA-256 as a build job output. In the
upload job recompute it after artifact download, before reserving the
version. A missing digest or a different ZIP must stop both reservation
and upload; cover both cases with local fixtures and mocked side effects.
Keep the existing Central absence checks and durable upload lock.
Update the [publishing guide](release-publishing.md) and
[checklist](release-confidence-checklist.md) with the counts and recovery steps.

**Exit:** an independent reviewer verifies the negative cases, both ZIP
paths and historical behavior. If validation fails, stop and correct the
packaging or roll back the filter and its policy together before upload.
Never move a tag, clear a reservation or retry an ambiguous upload.

## C1a. Optional member JCache investigation

**Owner:** compatibility analyst, independent of P1-P3. The shared
`HazelcastJCacheManagerFactory` directly constructs an `impl` provider.
The resolved Hazelcast 5.7.0 JAR exposes `HazelcastMemberCachingProvider`
with a no-argument constructor. Test it with
`HazelcastCachingProvider.propertiesByInstanceItself` before proposing
a replacement. This is a dependency risk, not a reported runtime failure.

Keep the existing client and member identity and cache round-trip cases in
`HazelcastJCacheManagerFactoryTest`. Add two isolated members with the same
cache name, conflicting configured mode and distinct values. Verify the
supplied instance wins, no extra member starts and closing the manager
does not stop caller-owned instances. Use unique cluster names, dynamic
ports, bounded waits and cleanup. Avoid tying acceptance to an internal
provider class. Record a go/no-go decision in the
[compatibility matrix](compatibility-matrix.md); defer migration if behavior
differs. No changes to routing, supported versions, multi-cluster APIs or AOT.

## Verification and release boundary

Use the [multi-agent assignments](multi-agent-plan.md): at most two workers
at a time, one writer per file. The coordinator alone runs Gradle on Java 17.
Use the analysis/test role for P1 and C1a, independent release review for P3,
and one read-only GitHub monitor for subsequent PR and release checks.

1. **Implementation PR:** start `0.18.0-SNAPSHOT` on a new branch and update
   [unreleased notes](unreleased.md). Run `node --test scripts/*.test.mjs`,
   `node scripts/historical-release.mjs check` with committed inputs and
   full history, and `git diff --check`. If C1a proceeds, run
   `./gradlew :toolkit-spring-common:test --tests '*HazelcastJCacheManagerFactoryTest'`.
   Run the [snapshot staging and Boot 2/3/4 tests](release-publishing.md#development-milestones)
   and full Docker suite with `HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0`.
   Snapshot staging is not a signed ZIP test. Report skips separately.
2. **Separately approved final build:** follow the [release checklist](release-confidence-checklist.md).
   Validate both signed ZIP forms in the P3 build job. A manual dry run
   on the reviewed main SHA must test all three consumers against the exact
   aggregate ZIP and skip reservation, upload and release creation.
3. **After authorized publication:** check all 20 POM/main-JAR URLs, compare
   SHA-256 with the uploaded ZIP and run `published-consumer-smoke` on the tag.
   Count all public version-directory files, including signatures. Compare
   dated Usage Center readings for the same namespace and calendar month,
   accounting for other deployments and reporting lag. If the count differs
   from 300, document the discrepancy before claiming savings. Consider an
   [open-source limit review](https://central.sonatype.org/publish/maven-central-publishing-limits/)
   if measured use still exceeds the allowance. Do not republish to measure it.
