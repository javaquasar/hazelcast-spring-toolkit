# 0.52.0 plan: configuration metadata and effective settings

**Status: merged without release. Stage C remains open.** This milestone continues
[Stage C](roadmap-to-1.0.md#approved-stages-to-100). Base: main
`7857403a4539b4a575f0289bd44981ac04d744fb`, after [PR #56](plan-0.51.0.md#merge-and-ci).
The development version is `0.52.0-SNAPSHOT`. This is not a
release, a support decision or the end of Stage C.

## Consumer question

When an IDE suggests a setting, will the selected starter accept it?
When shared and legacy client settings disagree, which cluster will
receive the read? An IDE entry, a bound Java property and a configuration
passed to Hazelcast are different observations. Verify them separately.

The [audit](library-audit.md) identified this gap. The
[existing comparison](configuration-compatibility.md) checks two sets
of JARs, not an upgrade of a running cluster. The [Java review](java-api-compatibility.md#0510-review)
cannot detect a misleading description or an incorrect advertised default.

## Planning evidence

The coordinator rechecked the pinned 0.17.0 inputs, ten staged 0.51.0
pairs, POM closures and contract hash with [the existing verifier](../scripts/api_inputs.py).
Recomputing the findings reproduced the [saved local stage](plan-0.51.0.md#local-verification)
with manifest SHA-256 `5ea857381745ffb03a78e87604aa134dcad49573d95a54a171c59273aa666d43`.
This is pre-merge evidence, not an attestation of the current checkout.
The ordinary build directory is not the source of these inputs. Do not
reuse any saved repository as the next candidate.

| Starter | Final keys, previous to candidate | Added to the consumer view |
|---|---:|---|
| Boot 2 | 40 to 46 | Five legacy client properties and member maps |
| Boot 3 | 52 to 54 | Member maps and the experimental multi-client switch |
| Boot 4 | 50 to 51 | Member maps |

The 38 nonblocking observations are **not 38 new settings**. There are
16 per-JAR and 16 starter-closure additions, each split into nine final
and seven additional-resource records. The remaining six are five known
Boot 2 omissions on the old side and one Boot 3 candidate key outside
the inventory. There are nine starter/key additions but seven distinct
keys. No final key disappeared. Counts describe the input, not a pass rule.

### What escaped detection

The coordinator mutated copies of the parsed inventories in memory and
reran [compare](../scripts/metadata_compare.py) and [reviewed](../scripts/metadata_report.py).
All 26 existing metadata tests passed on the unmodified checkout.

| Single change | Observed on 0.51 | Required result |
|---|---|---|
| Change the final Boot 3 `hazelcast.toolkit.multi-client.enabled` from Boolean to String, or from false to true | Both mutations produced the same 38 findings as the control | Identify the wrong type or default on the owning starter |
| Drop its final definition but retain the additional resource | 35 observations, no blocker | Reject missing final definition |
| Move it from Boot 3 to Boot 4 | 38 observations, no blocker | Reject wrong owner and unintended exposure even with equal counts |
| Add an unreviewed toolkit property | Advisory only | Require an explicit inventory decision before sign-off |
| Remove runtime `hazelcast.toolkit.member.maps` | Already blocked as missing | Keep the existing check |

These are detector failures, not evidence that shipped Boot 3 has an
incorrect default. Both current resources say Boolean false.
[SingleClient](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/SingleClient.java)
matches omission or false; [MultiClientAutoConfiguration](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/multiclient/MultiClientAutoConfiguration.java)
checks explicit opt-in and bindings.

The 0.51.0 baseline for planning also had a consumer-facing error in the
[member map description](../toolkit-runtime/src/main/resources/META-INF/spring-configuration-metadata.json).
It listed PER_NODE with LRU and LFU. [MemberMapSettings](../toolkit-runtime/src/main/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/internal/MemberMapSettings.java)
accepts only LRU and LFU for the policy and sets the size unit itself.

## Implementation scope

### 1. Review the packaged keys

Extend the [existing contract](../gradle/configuration-contract.json)
and metadata fixtures. Do not introduce a second scanner, a golden
file of the 38 findings or a generated approval list. Record the owner,
resource, applicable Boot line, default presence, expected type, status,
named behavioral check and migration decision for each group below.

- **Legacy client:** `hazelcast.client.` plus `cluster-name`,
  `enterprise-license-key`, `instance-name`, `network.cluster-members`
  and `network.smart-routing`. All five have final definitions on each
  current starter without explicit metadata defaults. Boot 2 gained
  discoverability, not five new runtime features. Preserve the five
  omissions only on the pinned old Boot 2 side. Boot 3/4 supplementary
  entries for cluster, members and smart routing do not add final keys.
  Retain the existing Java default and ownership checks. No YAML rename.
- **Member maps:** require the typed list on runtime and verify its
  visibility on every starter. Account for generated definitions on
  Boot 3/4 without treating agreeing origins as extra settings. Distinguish
  the list from dynamic Near Cache map entries. Do not invent indexed IDE
  properties or require additional processor inputs on every starter.
- **Boot 3 opt-in:** give the switch a starter-specific experimental
  entry, not a shared runtime default. Require final Boolean false on
  Boot 3 only, matching supplementary input when present. Reject an
  omitted default, JSON null, numeric zero or string `"false"`. Check
  missing/false, true without bindings and true with valid bindings using
  the existing Boot 3 validation, single-client and paired-client tests.
  No opt-in for existing consumers and no promotion to supported API.

Show resource and kind in the summary so two lines for the same key can
be distinguished. Keep framework-owned keys, generated parents, deprecated
keys and known historical gaps separate. Preserve the raw findings on
failure. Make unknown candidate toolkit/client keys require review,
without relaxing current removal, ownership, type, hint or conflict checks.
Include a same-count substitution, a wrong dependency origin, supplementary
input without final output and a clean old-side control. Assert the exact
reason, not just a failed process. Do not print setting values.

### 2. Check guidance against effective defaults

Correct the member map description only: eviction requires a positive
size and LRU or LFU, with fixed PER_NODE sizing. Preserve the existing
meaning of TTL and idle time. Add a metadata regression for the misleading
choice and a winning YAML case with `eviction: {size: 1, policy: PER_NODE}`
in [the shared fixture](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/MemberMapBindingTestSupport.java).
Expect the indexed policy error before a member starts. Retain the LRU/LFU
positive controls, actual PER_NODE assertion and [live map tests](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/MemberMapCompatibilityTest.java).
Do not expand the accepted enum or narrow the different Near Cache policy set.

Saved minimal classpaths confirm Boot 2.7.18, 3.5.7 and 4.0.0 against
Hazelcast 5.5.0, 5.6.0 and 5.7.0. A Java 17 probe using hash-matched
provider and runtime JARs observed the same initial values on all three
providers. These are configuration objects, not a Spring startup test:

| Object | Observed values | Required cross-check |
|---|---|---|
| Fresh ClientConfig connection strategy | ON; timeout -1 ms; initial/max backoff 1000/30000 ms; multiplier 1.05; jitter 0.0 | Compare advertised defaults with the provider and starter output when omitted. Set one override and ensure unrelated values survive. |
| Toolkit Near Cache map entry | TTL/idle 0 seconds, invalidate on change true, size 10000, LRU | Check opt-in separately from entry defaults. Confirm no automatic Near Cache on omission, then check an enabled entry with omitted fields and one override. |

Reuse [retry](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/ClientRetryBindingTestSupport.java)
and [Near Cache](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/NearCacheBindingTestSupport.java)
tests. In each packaged cell compare the fresh objects and the starter's
pre-connect configuration without opening a socket. Check the six retry
and reconnect values against the reviewed runtime property defaults;
for map entries use the documented field semantics, not an invented
per-map IDE default. Distinguish a missing metadata field from a Java default,
an inherited provider setting and a later customizer override. A mismatch
requires review and version-specific guidance, never forcing the advertised
number into production. Avoid pinning entire English descriptions.

### 3. Verify client selection on packaged starters

[The shared YAML fixture](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/ConfigurationCompatibilityBindingTestSupport.java)
already captures the configuration before connection. Keep its checks
for member mode, NONE, license precedence, customization and redaction.
Add three named client cases to the [packaged tests](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/)
using the existing YAML loader and isolated loopback pattern. Only the
first two cases need live reads. Reuse the same tests on all nine cells.
No new sample application is necessary.

1. With conflicting legacy and shared settings, nonblank shared cluster
   and nonempty shared seeds win. Check the effective name and addresses,
   not only a successful connection. Read a unique marker written by the
   intended member with a bounded wait.
2. Overlay blank shared strings and an empty shared list over previously
   populated settings. Verify the list is cleared, legacy cluster and
   members are selected, and the marker is read. Omission alone is not
   the same input. Keep the two cases isolated.
3. With a valid fallback and invalid winning shared seed, require the
   indexed property path and expected cause, no connection or fallback
   and no raw synthetic value in the error chain or captured diagnostics.
   Use an existing rejected port case, not new address parsing rules.

Use unique names and ports, explicit deadlines and cleanup on failure.
Do not start a second destination solely to test failure; inspect selected
configuration and the member identity. Never send a real license or include
addresses, secrets, application YAML or full classpaths in evidence.
This verifies staged behavior, not old-starter runtime equivalence.

## Verification and handoff

The coordinator owns the contract schema, shared Gradle and CI wiring,
documentation and final verification. Use the existing
[metadata job](../.github/workflows/hazelcast-compatibility.yml) and
[qualifyConsumer](../gradle/consumer-compatibility.gradle). Keep metadata
and runtime evidence separate but tied to the same SHA, version and stage
digest. Preserve the first comparison before the offline repeat. Record
baseline revision separately from candidate HEAD and check the latter
against the workflow input. Keep invocation-specific data out of normalized
findings. Check exact suite and method names, fresh run marker, actual
Boot/Hazelcast versions and stage identity. Reject missing, skipped,
duplicate, stale or mixed evidence. Use the current report upload paths.

Start with failing controls, then run on Java 17 in a disposable
checkout with an empty stage. Preserve earlier evidence before cleaning.

```bash
set -euo pipefail
./gradlew metadataFixtures :toolkit-runtime:test --tests '*SpringConfigurationMetadataTest'
for b in 2 3 4; do
  ./gradlew ":toolkit-spring-boot$b:test" --tests '*BindingTest' --tests '*AutoConfigurationConditionTest'
done
./gradlew :toolkit-spring-boot3:test --tests '*MultiClusterValidationTest' --tests '*SingleClientConditionTest' --tests '*MultiClusterBindingsTest'
./gradlew clean stageCompatibility
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew metadataReport "-PexpectedManifestDigest=$digest"
cp -R build/reports/configuration-metadata build/reports/metadata-first
sha256sum build/reports/configuration-metadata/findings.json > build/metadata.sha256
./gradlew metadataReport --offline --rerun-tasks "-PexpectedManifestDigest=$digest"
sha256sum --check build/metadata.sha256
./gradlew apiCompatibilityFixtures apiCompatibilityReview "-PexpectedManifestDigest=$digest"
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
git diff --check
```

Use the existing staged consumer command in the compatibility workflow,
including the [5.6.0 condition](compatibility-matrix.md#hazelcast-version-policy).
Start with Boot 3 / 5.7.0, then all nine combinations. Preserve the 438
existing cases and require the three additional named selection cases
per cell (27 more) plus two default checks per cell (18 more). Do not
accept a matching total as evidence of the required methods.
Retain Maven's 29 variants, frozen upgrade pairs and caller checks,
logging, Docker, HTTP, tracing, JMH, AOT and native checks on the same
candidate where applicable. Inspect automatic Compatibility and
Integration Tests at the reviewed PR head. Do not dispatch duplicates.

Update [configuration compatibility](configuration-compatibility.md)
and [the upgrade guide](upgrade-guide.md) with the reviewed table, a
minimal correct eviction example, precedence and a no-migration decision
where verified. Require a release-specific decision for a real behavior
change. Compare packaged resources and production class entries with
0.51.0; only intentional metadata text changes are expected in production.
Do not change the baseline or approve a new default to clear a test.

**Delegation.** Planning used an independent contract reviewer
(`gpt-6.3-astra`, high) and test designer (`gpt-6.2-sol`, medium).
The coordinator verified saved inputs, ran the 26 metadata tests, probed
defaults and reproduced the detector gaps. No fresh Gradle build, cluster
test, CI or release ran for planning. During implementation two writers
(`gpt-6.2-sol`, high) handled metadata checks and client selection.
The coordinator owned the contract, default probes, guidance, shared
fixtures, Gradle and workflow checks. Independent review (`gpt-6.3-astra`,
high) identified three issues and accepted the code corrections on
follow-up. Token usage unknown.

## Local verification

These are working-tree results based on `7857403`, not PR or release
evidence. The fresh `0.52.0-SNAPSHOT` stage contained 350 files. Manifest
SHA-256: `d41cf783fd9e0403c359945b6a43229020075736104782d73039eb245f84cfbc`.
All ten production JARs had identical class entries to the 0.51.0
stage. The only changed resource was the runtime metadata description.
The new guidance test failed on the old text. The winning-profile
`PER_NODE` rejection already worked on all three starters.

The [reviewed additions](configuration-compatibility.md#0520-configuration-review)
must be non-deprecated. Eight mutations of these definitions previously
passed unnoticed. All 38 metadata tests now pass. Six in-memory mutations
of the packaged inventory reproduced the expected blockers, including a
same-count move from Boot 3 to Boot 4.

The report rejected an incorrect candidate HEAD. Both metadata and
consumer tasks rejected an incorrect upstream manifest digest. Two
offline comparisons with different run IDs produced the same normalized
findings on these Windows inputs:

- Configuration: `c7bd4881318182dfce97c4cb99b7f536221295ae75050d740c553d4299921b13`.
  The 32 additions and five historical Boot 2 gaps remain advisory.
  The opt-in is now reviewed instead of outside the inventory.
- Java API: `6bc34a24833165e59862933dd907ae41981f89bc554b819806692e7d07219f7e`.
  Unchanged from 0.51.0. All 77 findings against 0.17.0 passed review.

The initial probe on Boot 4 exposed a parser that returned strings
instead of nested objects. The tests now read the verified JAR with
the existing SnakeYAML safe constructor. On Boot 2, the framework
logged entire documents before binding. Scope INFO to that loader only
and restore its previous level even on failure. This does not protect
an application that explicitly enables framework DEBUG dumps.
The first 5.6.0 run lost the matrix exclusion in the isolated context;
all nine selection cases failed. Preserve that one system setting,
without importing application properties or changing starter behavior.

All nine final Gradle cells passed (52, 60 and 49 cases per provider
on Boot 2, 3 and 4). The 483 cases included 18 default and override
checks and 27 selection checks. No failures or skips. The two new
suites had fresh invocation markers matching each cell's logging
report. No YAML document dumps or invalid synthetic host appeared
in those XML files. The earlier unbounded Near Cache probe recorded
`NOT_CONVERGED` in all nine cells; the independent strict and TTL
controls passed. Nothing here changes the [freshness guidance](upgrade-guide.md#0500-read-freshness).

Maven passed all 29 variants (41, 53 and 41 launches by Boot line).
The separate harness suite passed 53 tests and skipped one Windows
symbolic-link control. No consumer launch was skipped.

All three frozen upgrade pairs passed, including unchanged and rebuilt
callers, negative compilation controls and the Boot 3 scanner check.
Logging passed with Gradle metadata and with POM-only resolution.

**Local Java 17 build passed after Docker recovery.** The first run
failed Docker discovery and skipped 19 Boot 3 tests. The Linux engine
returned HTTP 500 despite Docker Desktop reporting that it was running.
The meter verifier rejected the incomplete suite.

After restarting Docker Desktop, the full build passed with forced
reruns of `:toolkit-test:test` and `:toolkit-spring-boot3:test`. The
container verifier confirmed mapped-address routing on
`hazelcast/hazelcast:5.7.0`. All 19 previously skipped cases ran in
the eight Docker-dependent Boot 3 suites. Meter and HTTP report
checks passed, including all 90 HTTP cases. A separate forced rerun
refreshed the three Boot 4 example tests. Across both successful
invocations, fresh XML reports showed 1,139 tests, no failures or skips.

## Merge and CI

[PR #57](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/57)
merged as `abddf01c913dbce3d2791a8ff6b2c90eaaca01bd` with the same tree
as reviewed head `0dff88b4297eabad13310608f1ebf6e687077f59`. All 32
checks passed on attempt 1, including
[CodeQL](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52876121396)
and [Release tooling](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52876125826).
[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52876125860)
verified the configuration and Java reports, three upgrade pairs,
nine consumer cells, Maven, 22 JMH smoke cases, AOT and both native
catalog builds including their comparison. Compatibility supplied
three tracing reports and [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52876125820)
supplied a separate fourth, each with ten tests. Both workflows
confirmed Docker execution. No release or baseline change followed.

**Stage C remains open.** The [next plan](plan-0.53.0.md) covers
operational contracts. Optional dependencies, adapter duplication,
support tiers, deprecations and migration windows remain open.
No new support line, provider tuning,
bracketed-address changes, public abstraction, multi-client expansion,
publication work or Stage D activity is part of this plan.
