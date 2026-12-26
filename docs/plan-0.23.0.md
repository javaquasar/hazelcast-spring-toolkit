# 0.23.0 plan: compare the public Java API with published binaries

**Status: merged in PR #28, CI passed, not released.** Base: main `62e4ddb` after PR #27.
See the [comparison and operating procedure](java-api-compatibility.md).
This milestone addresses the Java comparison part of the
[1.0 criteria](roadmap-to-1.0.md#100--release-criteria). It does not declare
the API stable or authorize a release.

## Decision and scope

Can a reviewer tell which changes since the last published release could
break an existing Java 17 binary or require consumer source changes?
The [registry](release-registry.md) records 0.17.0 at `b219b94` as the
latest verified publication. The development line combines 0.18.0 through
0.22.0. Comparing only the previous merge would miss most of that gap.

Deliver one opt-in root Gradle task, `apiCompatibilityReport`, a small
fixture suite, CI artifacts and an English review summary. Use the same
ten staged libraries as the JVM consumers. No change to production code,
public dependencies, signatures, deprecations, defaults or publishing.
Keep [C3 experimental](aot-native-decision.md#ci-confirmation-for-0220).
Configuration keys, Actuator and metric schemas, migration policy and
strict enforcement need separate decisions after the first report.

## Inputs and provenance

1. **Published side.** Pin `io.github.javaquasar` version `0.17.0` and the
   registry SHA `b219b94f7eef0e10936c4d662789f221e0342825` in reviewed
   baseline metadata. Verify the ten binary JARs and corresponding POMs
   from Maven Central, collecting SHA-256 values with source coordinates
   and review evidence. Compare against recorded release evidence where
   available. Record how initial pins were obtained; the registry SHA is
   not a JAR checksum. Never bootstrap trust from an unverified local
   cache or silently update pins on a normal comparison. If provenance
   cannot be established, report the gap and stop.
2. **Candidate side.** Use the [staging task](../gradle/consumer-compatibility.gradle)
   and its `build/consumer-manifest.json`. Check the full repository against
   the manifest and verify the upstream manifest digest in CI. Match the
   timestamped snapshot filenames to the expected snapshot directory and
   POM coordinates. Do not compare Gradle class directories, source trees
   or locally rebuilt copies of published tags.
3. **Pair by group and artifact ID**, not by file order or project name.
   Cross-check the [publication mapping](../build.gradle) with the pinned
   set. Require exactly one main JAR per side for core, runtime, scan-api,
   scan-reflections, metrics-spring, spring-common, spring-boot2, spring-boot3,
   spring-boot4 and test. Exclude examples, experiments, test fixtures,
   sources and Javadoc. Reject missing, extra, duplicate, swapped, mixed
   version or tampered inputs. Changing module membership needs review.
4. **Separate resolution.** Resolve the old side from Central separately
   from the staged repository. The root `toolkitStagingRepo` option routes
   the entire toolkit group exclusively to staging; do not use that route
   for 0.17.0. Use a distinct report input for the candidate directory.
   Never fall back to Maven Local, a project substitution or the other
   side's toolkit binaries. No signing material or publishing credentials.

## Comparator and report

Pilot a pinned Java 17-compatible japicmp version in an isolated tooling
configuration. Verify its artifact, licensing, output and fixture behavior
before adoption. Do not add a runtime dependency or implement a custom
bytecode differ. If the pilot cannot distinguish the required findings,
record the limitation and review an alternative before integration.

- Construct separate old/new dependency classpaths **per module**. Include
  the matching sibling JARs and external types needed by public signatures,
  generic bounds and inheritance. Derive published dependencies from POMs;
  document and pin any supplemental compile-only inputs from the matching
  revision. Keep Boot generations apart. Examples on the current line:
  spring-common compiles against Spring 5.3.34; toolkit-test uses Spring Test
  5.3.31 and Testcontainers 1.21.4. Check optional Hibernate, JCache,
  Hazelcast and Spring types explicitly. Never ignore all missing classes.
- Inventory externally visible public and protected types and members,
  including constructors, nested types, inherited contracts, generic
  signatures, checked exceptions, interfaces, enums and annotations.
  Retain deprecated APIs. Review compiler-generated bridges for linkage;
  distinguish them from source declarations. Do not exclude packages by
  naming convention alone. A package-private implementation such as
  `IndexedMapListeners` is not itself a public addition.
- Separate binary findings, tool-reported source findings, confirmed
  consumer compilation results and review-only risks. Report limitations
  rather than claiming source compatibility from an empty binary diff.
  Explicitly inspect `CompactClassesScanner` and `CompactScanResult`
  (deprecated since 0.9.0), scanner interfaces and starter factory methods.
- List every new public or protected overload, including constructors,
  even when the tool reports compatibility. For each, classify source
  ambiguity and changed overload resolution separately. Compile a minimal
  old caller against both sides for plausible risks; retain the outcome
  or mark it unresolved. Record zero overload additions explicitly.
- Produce versioned machine-readable results and a concise Markdown summary
  under `build/reports/api-compatibility/`. Include tool/JDK versions, input
  coordinates, hashes, classpath provenance, compared type counts and
  findings by module, symbol, descriptor, category and severity. Sort by
  stable identifiers. Exclude machine paths, credentials and timestamps
  from normalized findings. Keep run identity and snapshot hashes separate.
- A complete comparison with changes succeeds **as a report**. Write an
  explicit incomplete status and fail on unverified inputs, missing types,
  tool errors, empty inventories or malformed output. Never reuse stale
  success files. The reviewed summary must classify each incompatible or
  uncertain finding with consumer impact, evidence, owner and next action.
  Do not auto-approve exceptions, generate a blanket allowlist or block a
  change solely on severity until a later policy is agreed.

## Regression-first execution

| Slice | Required evidence |
|---|---|
| 1. Prove the detector | Compile tiny Java 17 old/new fixture JARs. Removing a public method must produce a binary finding and a linkage error when running an unchanged old caller against the new JAR. Identical JARs and private-only edits must stay clean. |
| 2. Separate source compatibility | Add `send(Integer)` alongside `send(String)`. The original binary calling `send(null)` must still link but recompilation must fail as ambiguous. Require a source-risk entry even if the comparator misses it. Add a protected removal, a generic change and a deprecated member control. |
| 3. Prove input isolation | Remove a JAR, alter a byte, swap two modules, inject a duplicate, drop a required superclass and try to satisfy it from the opposite classpath. Each must fail with the responsible coordinate or type. Test verified offline reuse and a cold-cache failure. |
| 4. Compare actual modules | Run all ten pairs twice on the same inputs. Require identical normalized findings and review each module, including zero-change rows. Classify every added overload independently of tool severity and review deprecated scanner and starter APIs. Keep generated reports out of Git. |
| 5. Integrate and document | Publish reports as CI artifacts, not Central artifacts. Check that the job fails on incomplete comparisons and preserves diagnostic output. Link the reviewed summary, baseline update procedure and remaining risks from the roadmap. |

Use [the compatibility workflow](../.github/workflows/hazelcast-compatibility.yml)
to consume its existing stage output on the exact PR head. Add trigger
paths for report code, baseline metadata and fixtures. Do not rebuild the
candidate in the comparison job. Upload diagnostics on failure without
exposing local configuration. Record the separate baseline job's merge
ref and the PR head for staged jobs. Keep the nine consumer cells,
`boot4-aot` and manual [integration all-tests](../.github/workflows/integration-tests.yml)
as independent behavioral checks. An API diff does not test routing,
cache ownership, AOT delivery or wire compatibility.

## Verification and ownership

Use Java 17 and Python 3.10+. Run the fixture controls first, then stage
once and run the report in a separate invocation, as CI will:

```sh
./gradlew apiCompatibilityFixtures
./gradlew clean stageCompatibility
./gradlew apiCompatibilityReport -PapiCandidateRepo=build/development-repo
./gradlew apiCompatibilityReport -PapiCandidateRepo=build/development-repo --offline --rerun-tasks
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
git diff --check
```

Run the [nine staged consumer checks](plan-0.19.0.md#execution-and-release-boundary)
and [AOT controls](../experiments/boot4-aot/README.md) against the same
manifest. Verify its digest before and after. Report skips, failures and
blocked checks separately. A tool pilot alone does not complete the milestone.

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator owns
baseline approval, input contracts, Gradle, CI and final verification.
After agreeing the schema, use two disjoint workers (`gpt-6.2-sol`, medium):
one owns Java fixture consumers and expected outcomes, the other owns
report normalization and its tests. Independent review (`gpt-6.3-astra`,
high) checks classpath isolation, omissions and classifications. Use one
read-only GitHub Monitor (`gpt-6.2-sol`, low) for a subsequent PR.

Only at implementation start, set `0.23.0-SNAPSHOT` and extend the
[unreleased notes](unreleased.md). Recheck the latest verified publication
then; a changed baseline requires an explicit reviewed update. Follow the
[hybrid strategy](release-publishing.md#hybrid-release-strategy). No
release registry entry, tag, release branch, signing or upload is part of
this milestone.
