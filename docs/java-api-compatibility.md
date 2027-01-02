# Java API comparison

Use this review alongside the [consumer matrix](compatibility-matrix.md).
It does not replace tests or claim compatibility for configuration, metrics,
serialized data, behavior or arbitrary consumer source code.

## Run locally

Use a Java 17 JDK, the Gradle wrapper and Python 3.10+ (standard library).
Use `-PapiPython=python3` if needed. Run from a clean snapshot checkout:

```sh
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
version="${version%-SNAPSHOT}-SNAPSHOT"
./gradlew apiCompatibilityFixtures "-PreleaseVersion=$version"
./gradlew clean stageCompatibility "-PreleaseVersion=$version"
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew apiCompatibilityReport "-PreleaseVersion=$version" "-PexpectedManifestDigest=$digest"
sha256sum build/reports/api-compatibility/findings.json > build/findings.sha256
./gradlew apiCompatibilityReview "-PreleaseVersion=$version" "-PexpectedManifestDigest=$digest" --offline --rerun-tasks
sha256sum --check build/findings.sha256
```

The report never builds toolkit binaries. Provide the staging directory
with its sibling `consumer-manifest.json`; do not set `toolkitStagingRepo`,
which redirects the entire toolkit group. A cold offline cache is not
sufficient. [CI](../.github/workflows/hazelcast-compatibility.yml) checks
the digest from the stage job, compares the same inputs twice, verifies
the normalized findings hash and uploads the output even on report errors.
The CI artifact keeps the successful initial comparison in `first/`
before the offline attempt. Check each attempt's own status; a successful
first comparison cannot substitute for a failed review.

Inspect `build/reports/api-compatibility/status.json` first. Only a
successful task with status `complete` is usable. The review files are:

- `summary.md`: per-module counts and changed symbols. Categories overlap:
  an overload can also be a source risk.
- `findings.json`: sorted normalized findings and inventory counts without
  snapshot filenames, absolute paths or run metadata.
- `report.json`: the findings plus Java and comparator versions, manifest
  digest, input hashes, sibling modules and external coordinates per side.
- `review.json`: separate review status, register and findings hashes and
  coverage per module. Only the review task produces it.

## Compatibility policy evidence

The [scanner check](../scripts/ApiScannerRetention.java) reads class
files without loading application classes. Use JDK 17 on PATH for the
source launcher and its `jdk.jdeps` class-file reader. The staged legacy
types must still declare `@Deprecated(since = "0.9.0", forRemoval = false)`.
Absence from the owning JAR fails even if another module has a copy.

The [snapshot review](../gradle/compatibility-policy.json) is separate
from the published Java baseline. It pins the reviewed JSON values of
the findings, register, configuration inventory and named test identities.
The [validator](../scripts/api_policy.py) hashes compact, key-sorted
ASCII JSON with SHA-256, preserving array order and ignoring checkout
line endings. A mismatch requires review of the affected promise and
migration cost. Do not refresh hashes automatically. A new candidate
needs its own decision; a protected change cannot reuse this no-change
record. See [reproduction and results](plan-0.55.0.md#delivery-and-verification).

## Reviewing changes

`apiCompatibilityReport` is advisory. `apiCompatibilityReview` runs it
again, requires the stage digest and checks the raw files against the
stage, pins and current invocation. The published baseline is `revision`;
`candidateRevision` is the checkout HEAD, also checked against
`EXPECTED_SHA` in CI. A local dirty checkout can share HEAD with another
build; identify the tested binaries by manifest and hashes, not HEAD alone.
Review failure leaves the comparison available for diagnosis.

Read [the register](../gradle/api-review.json) alongside `findings.json`.
Each entry lists a symbol, category, JVM descriptor and fingerprint of the
full normalized finding. A shared decision applies only to the listed
entries. Changes to values of changed annotation elements, including the
classes required by Spring conditions, require another review even when
the method descriptor and change status stay the same. Compare old and
new details before using [fingerprint](../scripts/api_review.py) for a
reviewed entry. Never regenerate decisions to clear a failing check.

The [0.51.0 review](plan-0.51.0.md) distinguishes compatibility candidates,
Spring wiring, exposed implementation details and experimental APIs.
Use documented map configuration and factory entry points instead of
depending on internal settings records. The Boot 3 multi-client experiment
is not promoted. Retained deprecated scanner types are notes, not changes.
The register records decisions, not proof of test execution: inspect
the [caller results](upgrade-guide.md#java-callers-in-0510), Spring tests
and any evidence gaps separately. A fixture demonstrates why: adding
`send(String)` beside `send(Object)` is compatible, but the same source
can silently select the new overload when rebuilt.

Missing, duplicate, malformed or unverifiable inputs are errors. Changes
themselves do not fail the raw report. The review rejects unmatched
findings, orphaned decisions and binary or source breaks. For each binary, source
or review risk, record the affected call, evidence, owner and migration
or follow-up decision. Inspect all additions for overload ambiguity and
changed target selection, including compatible additions. Recompile a
minimal caller for credible risks; label anything unverified explicitly.
No blanket allowlist or automatic acceptance of breaking changes.

## Baseline and maintenance

The [registry](release-registry.md) identifies 0.17.0, main `b219b94`,
not the historical candidate. The original publication check verified the
ten POMs and ten binaries against the uploaded bundle. For this comparison
the same coordinates were fetched directly from
[Maven Central](https://repo.maven.apache.org/maven2/io/github/javaquasar/)
and their SHA-256 values compared with the existing Gradle cache before
recording [the pins](../gradle/api-baseline.json). This second check was
not a new signature verification. The tool is the Apache-2.0
[japicmp 0.23.1](https://repo.maven.apache.org/maven2/com/github/siom79/japicmp/japicmp/0.23.1/)
standalone JAR, hash checked before use, not a toolkit dependency.

Resolve the pins without project substitution, verify both POM coordinates
and binary hashes, and use each side's POM graph for toolkit siblings.
The metrics module additionally compiles against runtime. External
[baseline classpaths](../gradle/api-baseline-classpaths.json) include
compile-only dependencies. They were captured from the Java 17 compile
configurations after checking module build files and dependency versions
against `b219b94` (unchanged for this baseline). Resolve each pinned JAR
independently, not transitively against the candidate. The new side uses
its own resolved external compile artifacts. Do not mix Boot generations.

On the next **verified publication**, update the baseline only by review.
Check the registry and upload evidence, fetch every published main JAR and
POM directly, recompute SHA-256 and compare with trusted release evidence.
Generate a fresh external compile inventory from the matching revision
(not the new development branch), including any compile-only toolkit edges.
Reconcile additions and removals with the root publication mapping, review
the pin diff, rerun controls and repeat the report offline. Do not update
pins just because a snapshot merged or a digest mismatched.

## Direct published comparison

From 0.60.0, also run `./gradlew directApiReview "-PexpectedManifestDigest=$DIGEST"`
on the same staged input. Inspect `build/reports/direct-api/report.json`.
This gate uses the [0.55.0 publication pins](../experiments/upgrade/direct-baseline.json)
and a separate [external compile inventory](../gradle/direct-api-classpaths.json).
The module builds and dependency versions match the 0.55.0 source at
`e71e176`. The external compile configurations resolved for the unchanged
build differ from the 0.17.0 inventory in Boot 2 logging and spring-common.
Do not substitute the historical classpaths or update the historical register.

Expect no changes. On any finding, review the actual API diff, consumer
impact and migration before changing the contract. Rebuilding an application
or accepting an unrelated 0.17.0 decision is not evidence for this gate.

## Interpretation

Java 17 `jdeps --api-only --missing-deps` checks each side independently.
japicmp compares protected and public declarations, including synthetic
methods. The normalizer retains generic and annotation changes and flags
added overloads for review, including inherited methods. A Java helper
reads ancestor signatures on the candidate classpath without initializing
the classes. Neither tool proves compatibility for every source call,
reflection, constants inlined by a compiler, or external implementations.
The fixture suite runs unchanged consumer bytecode, recompiles the same
source, and separates a missing method from an ambiguous overload.

## 0.54.0 review

The two additional findings against 0.17.0 concern the public
`hzToolkitMetricsController` factories in Boot 2 and 3. Their Java
descriptors are unchanged. The methods no longer carry `@Bean` or
registration conditions. Boot discovery now registers the controller
after JCache configuration, but importing just the original class
does not. See [manual diagnostics migration](upgrade-guide.md#manual-diagnostics-in-0540)
and the [local evidence](plan-0.54.0.md#local-verification).

## 0.51.0 review

The staged 0.51.0 snapshot compared with 0.17.0 has 77 findings in ten
module pairs, with no reported binary or source breaks. This is not a
fixed count for future reviews. The 21 decisions cover 25 findings on
compatibility candidates, 13 on Spring wiring, 15 on exposed implementation
details and 24 on experimental APIs. Four pairs have no changes. The
review checks the retained scanner types in both sets of JARs.

| Consumer question | Decision |
|---|---|
| Can I keep the old Near Cache binder call? | Yes for the two tested arities and their typed references. The extra alias argument opts into tagging. See [the upgrade guide](upgrade-guide.md#java-callers-in-0510). |
| Can I call the public member map types? | Prefer `MemberMapProperties` and `HazelcastMemberFactory.withMaps`. Do not couple application code to `MemberMapSettings` or Spring post-processors. |
| Will Hibernate L2 still activate? | On all three lines the public configuration now also requires MeterRegistry, EntityManagerFactory and JCache CacheManager. With JCache present, hiding only MeterRegistry keeps the customizer but not the metrics binder. Hiding persistence instead, while retaining Micrometer, selects neither bean in the tested context. Check [the separate no-JCache paths](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/HibernateL2OptionalJCacheTestSupport.java). |
| Will the Boot 3 single-client health and endpoint beans pick an alias? | No. Paired mode rejects their explicit opt-ins. The [isolated conditions](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/Boot3SingleClientConditionTest.java) also suppress the beans without relying on startup rejection. |

Spring class filters test selection, not physical absence of dependencies
from the JVM. The [Maven variants](../experiments/maven-consumer/verify.py)
`l2-with-core` and `l2-no-core` check packaged Micrometer graphs, not
the absence of the persistence API. See [local verification](plan-0.51.0.md#local-verification).

## 0.23.0 review

Local candidate `0.23.0-SNAPSHOT` based on `62e4ddb`, compared with 0.17.0.
The manifest digest for this staged build was
`5799318664ee29b9493d807f04876bdbb621f3fe951e33b8d3b5fd97cf9326a3`.
A fresh snapshot build can change that digest.

The initial and repeated offline comparisons produced identical
`findings.json` (SHA-256
`c90c8773d04317ab3ae5f17498636d9c8abe954543618f411a65878f53ec5719`).
The root suite with Docker passed 429 tests without skips. The consumer
grid passed 138 tests without skips on those staged inputs.
The isolated Boot 4 run passed ten tests, JVM and AOT JVM exchange and
four negative controls. These are local results, not native or CI evidence.

| Module suffix | Visible types | Findings | New overloads |
|---|---:|---:|---:|
| core | 5 | 0 | 0 |
| metrics-spring | 3 | 0 | 0 |
| runtime | 40 | 0 | 0 |
| scan-api | 1 | 0 | 0 |
| scan-reflections | 3 | 0 | 0 |
| spring-boot2 | 10 | 0 | 0 |
| spring-boot3 | 10 | 0 | 0 |
| spring-boot4 | 11 | 0 | 0 |
| spring-common | 10 | 0 | 0 |
| test | 1 | 0 | 0 |

All ten pairs were compared. No binary or source incompatibilities, added
overloads or unresolved findings were reported across 94 visible types.
The scanner interface and starter factory signatures remain unchanged.
`CompactClassesScanner` and `CompactScanResult` remain deprecated since
0.9.0, not scheduled for removal. Prefer `ClassScanner` and
`CompactClientConfigSupport` for new callers. The package-private routing
and listener helpers are not new public contracts. Keep behavioral checks
for routing, JCache ownership and [experimental AOT](aot-native-decision.md).

### CI confirmation for 0.23.0

[PR #28](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/28)
merged as `c38c801e2517b609cb11b07c387736017da0c7cf`. All 19 PR checks
passed on the first attempt for head `7cc5d6bb76c0507643701cd5cbcce6f20c47ffa6`.
The [compatibility run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51876168081)
included [the API comparison and offline repeat](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51876168081/job/160384955006),
all nine consumer jobs and [native AOT](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51876168081/job/160384955037).
Staged jobs used the PR head, while the baseline job used the PR merge ref.
The [separate all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51876187360)
passed at the same head. This did not publish a release or change the
0.17.0 baseline. See the [configuration follow-up](plan-0.24.0.md) for
contracts a Java signature comparison cannot verify.
