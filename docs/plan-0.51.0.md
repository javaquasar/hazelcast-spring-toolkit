# 0.51.0 plan: Java API upgrade review

**Status: merged without release. Stage C remains open.** The maintainer accepted [Stage B](plan-0.50.0.md#merge-and-stage-b-decision)
and approved this first implementation under [Stage C](roadmap-to-1.0.md#approved-stages-to-100).
Base: main `b5d7cc3788258f469143d3c31a10c98d32bbbfcb`, 0.50.0-SNAPSHOT.
This plan does not freeze the API or authorize publication.

## Consumer question

Can an application compiled against the published 0.17.0 toolkit keep
running when only toolkit JARs change? If it rebuilds the same source,
does it still call the same constructor? Which of the new public types
are intended for direct use?

Start here because the [last documented Java review](java-api-compatibility.md#0230-review)
reported no differences, while the current report lists 77. A green
signature comparison cannot answer the second question. A fresh
example build cannot answer the first. Cover the specific calls at
risk and document what remains untested. Do not promise compatibility
for every application.

## Evidence at planning

The coordinator checked the [registry](release-registry.md), [baseline pins](../gradle/api-baseline.json),
the 0.50 local stage and saved comparison outputs. Java 17 and
japicmp 0.23.1 compared ten artifact pairs with 102 visible types
counted across both sides. The previous revision is `b219b94` (0.17.0),
not an unpublished milestone or the historical preparation ref.

| Module suffix | Findings | Requiring review | First question |
|---|---:|---:|---|
| metrics-spring | 6 | 3 | Can old calls change target? Which constructors require a client alias? |
| runtime | 32 | 0 | Separate member map configuration from the internal representation. |
| spring-boot2 | 3 | 3 | What changed in superclass, JCache and Hibernate conditions? |
| spring-boot3 | 32 | 8 | Which single-client conditions changed? Which public declarations belong only to the multi-client experiment? |
| spring-boot4 | 2 | 1 | Check the Hibernate condition and classify the new method. |
| spring-common | 2 | 0 | Which member map helper is shared wiring? |
| core, scan-api, scan-reflections, test | 0 | 0 | Keep these four modules in the inventory, including retained deprecated types. |
| Total | 77 | 15 | 62 informational additions, three constructor reviews and twelve other reviews. |

All 77 findings were reported binary and source compatible. Ten of
the twelve non-constructor reviews have declaration status `UNCHANGED`
despite annotation changes; two have `MODIFIED` with superclass changes.
These are review inputs, not failures or a permanent expected count.
The [0.50 stage](plan-0.50.0.md#packaged-checks) digest matched the
saved API report. Normalized findings SHA-256:
`f02ee379bf0409b81068c5038b0d441d5aa64af34d3100a12b030149f1289e12`.
The report's `revision` identifies the baseline. This is not independent
proof of candidate HEAD. Require fresh evidence for implementation.

Saved first-start inventories show Boot 2.7.18, 3.5.7 and 4.0.0 each
with Hazelcast 5.5.0, 5.6.0 and 5.7.0. Keep this rebuilt matrix separate
from the [unchanged application rehearsal](upgrade-guide.md#stage-and-inspect),
which uses Hazelcast 5.7.0, explicit integration dependencies and
independent classpaths. Neither proves rolling upgrades or mixed
client/server compatibility.

## Implementation scope

### 1. Review the actual differences

Extend the [Java comparison](java-api-compatibility.md) with a small
reviewed register and a validator alongside [the existing scripts](../scripts/api_compatibility.py).
Reuse normalized findings, not a second API scanner.

- Key each decision by artifact, fully qualified symbol, category and
  JVM descriptor. Bind it to the normalized change details, including
  annotations, compatibility flags and old/new state. Allow a common
  rationale for an explicitly enumerated group, never a package wildcard.
- Require a consumer-facing classification, reason, evidence reference,
  responsible module and migration or explicit no-action decision.
  Show all ten modules including zero-difference pairs. Keep the
  deprecated scanner notes separate from the changed-symbol inventory.
- Require one decision per finding. Reject missing, duplicate, orphaned
  or changed entries even when counts match. A known signature with new
  annotation details must require fresh review. Do not auto-approve a
  generated list or accept an incompatible change by editing a digest.
- Preserve the raw report and its existing advisory behavior. Add a
  distinct review check after successful comparison in the existing
  [Java API job](../.github/workflows/hazelcast-compatibility.yml).
  Validate status, pinned baseline, candidate version, expected head
  and stage digest together. Preserve baseline `revision`; record the
  independently verified candidate SHA separately. Keep run-specific
  data out of normalized findings. Retain the report on failure.

Classifications for review, **not** a 1.0 support declaration:

| Surface | Treatment and evidence |
|---|---|
| Existing combined binder constructors, scanner SPI, supported member map entry points | Compatibility candidates. Record old calls, new alternatives and verification; preserve existing signatures. |
| Boot 2/3/4 conditions, bean factories and superclass changes | Framework wiring. Identify affected bean, optional class and back-off or selection test for each change. Include JCache, Hibernate L2 and Boot 3 single-client guards. Link existing tests, add a focused missing case or mark it unresolved. Java linkage is not Spring behavior. |
| `MemberMapSettings` under `internal` and cross-module helpers | Review exposure versus supported entry points. Do not remove a public descriptor because its package looks internal. |
| Boot 3 `MultiClientBindings`, nested `Binding`, `HazelcastClientRegistry` and alias-specific integration | Keep the [experiment](multi-cluster-decision.md) explicit; no failover promise, promotion or record constructor change. |
| `CompactClassesScanner` and `CompactScanResult` | Retained, deprecated since 0.9.0, no removal date. Link [migration semantics](upgrade-guide.md#optional-scanner-migration); discovery and registration are not interchangeable. |

### 2. Exercise real callers

Java 17 `javap -public -s` on hash-verified metrics JARs confirmed the
following shapes. C = `javax.cache.CacheManager`, H = `HazelcastInstance`,
L = `List<String>`, S = `String`. Different arities are not by themselves
evidence of ambiguity.

| Binder | Present in 0.17.0 and 0.50 | Added since 0.17.0 |
|---|---|---|
| [HazelcastNearCacheMetricsBinder](../toolkit-metrics-spring/src/main/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/HazelcastNearCacheMetricsBinder.java) | (C,H), (C,H,L,L) | (C,H,L,L,S) |
| [HazelcastIMapNearCacheMetricsBinder](../toolkit-metrics-spring/src/main/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/HazelcastIMapNearCacheMetricsBinder.java) | Class absent | (H,L,L), (H,L,L,S) |

Add small isolated Java callers under [experiments/upgrade](../experiments/upgrade/).
Reuse the [runner](../experiments/upgrade/upgrade.py) and verified graphs.
Do not modify the [28 frozen inputs](../experiments/upgrade/examples.json),
recompile the frozen application for the unchanged lane or add candidate
symbols to old sources.

| Source and compilation | Run against | Required result per Boot line |
|---|---|---|
| Legacy calls compiled on 0.17.0 | 0.17.0 | Establish expected calls, origins and behavior. |
| Same legacy class files, no compiler | Candidate | Identical caller hash; both old signatures link and behave as in the control. |
| Identical source recompiled in a fresh directory on candidate | Candidate | Same source hash, expected target descriptors and behavior. Record compiler inputs; identical output bytes are allowed. |
| Separate candidate-only calls | Candidate | All three new signatures link and behave as documented. Reject each corresponding source on 0.17.0 for the intended missing type or signature. |

1. Exercise direct calls and typed constructor references. Inspect the
   actual invocation targets, including method handles for references
   (for example `javap -c -s -v`). Compile null literals and typed nulls
   as selection probes. Do not infer valid runtime arguments from
   compilation. Run valid filters and aliases separately; reject null
   or malformed aliases. Do not define a new contract for null lists.
2. Check an observable effect, not just class loading. Use a controlled
   map and separate registries. Verify the legacy untagged result, the
   requested alias on tagged calls, filter selection and cleanup of
   owned resources. Use the existing [meter contracts](micrometer-compatibility.md)
   for the broader lifecycle suite. Do not claim JCache absence from
   a graph that explicitly supplies it.
3. Preserve the three old application pairs and their negative controls.
   On Boot 3 also rebuild the existing [scanner example](../experiments/upgrade/scanner/java/upgrade/scanner/ScannerExample.java)
   with its two value types and run its split and registration assertions.
   Keep the known Boot 2 [logging migration](upgrade-guide.md#boot-2-logging)
   and its expected negative results separate.
4. Extend [checkUpgrade](../experiments/upgrade/build.gradle) in the
   existing three jobs. Require the exact case set per line, fresh JVMs,
   bounded execution, verified toolkit origins and matching external
   inputs. Report source and caller hashes, compilation lane, linkage,
   targets, observations and expected negatives in the uploaded report.
   Reject missing, skipped, duplicate, replayed or mixed evidence. Never
   upload local input paths or full machine classpaths.

### 3. Prove the checks detect a regression

Start with failing controls in [api_fixtures.py](../scripts/api_fixtures.py)
and the review validator. Keep removal, generic, inherited ambiguity,
missing dependency and baseline-substitution controls.

- Add a compatible overload that silently retargets a recompiled call:
  start with `send(Object)`, then add `send(String)` and pass a String.
  Both compilations succeed. Old bytecode must still invoke the Object
  descriptor; rebuilding must select String. Require detection of the
  difference, plus a no-change case that succeeds in both lanes.
- Mutate one review at a time: drop, duplicate, swap equal-count symbols,
  alter an annotation or descriptor, use a stale stage or candidate SHA.
  Check the intended diagnostic, not just a nonzero exit.
- Replay a baseline launch as the candidate, substitute an old caller for
  the rebuild, or change its source. Verify the report cannot pass on
  behavior alone. Distinguish missing dependencies from expected compiler
  diagnostics and runtime assertions.

## Verification and handoff

Use Java 17 and a clean disposable checkout. Save previous
reports before cleaning. Run the existing tasks below plus the new
review check; do not generate the reviewed register during verification.

```bash
./gradlew apiCompatibilityFixtures metadataFixtures
./gradlew clean stageCompatibility
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
stage="$PWD/build/development-repo"
./gradlew apiCompatibilityReport metadataReport "-PapiCandidateRepo=$stage" "-PexpectedManifestDigest=$digest"
sha256sum build/reports/api-compatibility/findings.json > build/findings.sha256
./gradlew apiCompatibilityReview "-PapiCandidateRepo=$stage" "-PexpectedManifestDigest=$digest" --offline --rerun-tasks
sha256sum --check build/findings.sha256
args=("-PtoolkitStagingRepo=$stage" "-PexpectedManifestDigest=$digest" "-PreleaseVersion=0.51.0-SNAPSHOT")
./gradlew -p experiments/upgrade checkUpgrade "${args[@]}"
for pom in false true; do
  ./gradlew -p experiments/upgrade checkLoggingCompatibility "${args[@]}" "-PloggingPomOnly=$pom"
done
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
git diff --check
```

Use the stage job's independent digest in CI. Verify one immutable
stage across Java, metadata, upgrade, Maven and the nine rebuilt JVM
cells. Retain all existing coverage (0.50 reference: 438 staged cases,
29 Maven variants) and the [5.6.0 condition](compatibility-matrix.md#hazelcast-version-policy).
Check both automatic workflows at the reviewed head, including separate
Docker and tracing evidence, JMH, AOT and native comparisons. A stale
report, mismatched provenance, unresolved compatibility risk or
unexpected caller selection blocks sign-off. Do not change production
code, rebaseline or waive a failure to make the comparison pass.
Escalate a required migration or scope change to the maintainer.

**Delegation.** Planning used an independent public API reviewer
(`gpt-6.3-astra`, high) and test designer (`gpt-6.2-sol`, medium).
The coordinator checked saved inventories, report classifications
and JAR descriptors. No new builds or runtime tests ran during planning.
Implementation used separate register and caller writers, then focused
Spring test assignments (`gpt-6.2-sol`, high) and independent review
(`gpt-6.3-astra`, high). The coordinator owned shared formats, Gradle,
workflow integration, documentation and verification. Use one read-only
monitor for a requested PR. Token usage unknown.

## Local verification

These are local results from the working tree based on `b5d7cc3`, not
committed-head CI evidence or release approval. A fresh isolated stage
of `0.51.0-SNAPSHOT` contained 350 files. Manifest SHA-256:
`5ea857381745ffb03a78e87604aa134dcad49573d95a54a171c59273aa666d43`.
All class entries matched the 0.50 stage across ten production JARs.
All 28 frozen inputs matched their pinned bytes.

- [API review](java-api-compatibility.md#0510-review): 77 decisions at
  symbol level in 21 groups across ten modules. Seven changed Spring
  conditions now record the old and new class lists. A regression test
  initially could not distinguish two different annotation values.
  The remaining 70 findings were unchanged. The offline review checked
  both sets of scanner types and matched the initial findings SHA-256
  `6bc34a24833165e59862933dd907ae41981f89bc554b819806692e7d07219f7e`
  under a different invocation ID. Metadata findings matched
  the prior comparison. The overload fixture selected Object with old
  bytes and String after rebuilding; the unmodified control kept Object.
- [Upgrade](upgrade-guide.md#java-callers-in-0510): all three frozen
  application pairs passed. Both old callers retained their targets,
  observations and class bytes after recompilation on each line. All
  three new signatures worked on the candidate and were rejected by
  javac on the baseline for the expected reasons. Boot 3 also passed
  the scanner rebuild. Both logging metadata modes passed, including
  the separately expected Boot 2 linkage failure.
- The staged Boot 2/3/4 matrix passed 438 cases without skips across
  Hazelcast 5.5.0, 5.6.0 and 5.7.0. Maven passed 29 variants (135 JVM
  launches). The caller and frozen application probes used 5.7.0 only.
- Independent review separated startup diagnostics from configuration
  selection. All three isolated Boot 3 controls failed on the exact
  unexpected beans when the guards were removed in a disposable copy
  and passed on normal sources. Both JCache-present L2 condition tests
  passed on each Boot line. A forced second comparison with a wrong
  digest left the first four files intact and the retry incomplete.
  Wrong HEAD, invocation and stage inputs also failed review on a copy
  of the original report.

- The Java 17 build passed with 1,135 tests in the XML reports, no
  skips or failures. The container proof confirmed the mapped-address
  test on `hazelcast/hazelcast:5.7.0`. Meter and HTTP report checks
  passed. The independent follow-up accepted all three review fixes.

## Merge and CI

[PR #56](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/56)
merged as `7857403a4539b4a575f0289bd44981ac04d744fb` with the same tree
as reviewed head `40f98035df853820a64d06c36ba42333fc233981`. All 32
checks passed on attempt 1, including
[Release tooling](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52849571003)
and [CodeQL](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52849565840).
[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52849570840)
passed all 25 jobs: the first and offline API findings matched, all 77
findings were reviewed, all three upgrade reports and nine consumer cells
passed, and the monitor verified 22 JMH cases, ten AOT tests and eleven
launch cases per native build. Compatibility supplied three tracing reports
and [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52849571025)
supplied a separate fourth, each with ten tests. Both workflows verified
Docker execution. No release or baseline change followed.

**Stage C stays open.** The [next plan](plan-0.52.0.md) covers
configuration metadata versus effective binding. Operational contracts,
diagnostics, optional dependencies, adapter duplication, support tiers,
exclusions and migration windows still need review. This plan does not
schedule scanner removal, experimental promotion, new dependencies,
support changes, release automation or Stage D work.
