# 0.59.0 plan: rollback with retained cache data

**Stage D, merged without release.** Base: main
`98b7e3bc45f09b6cf9f6c9787016828f52055259` after
[PR #65](plan-0.58.0.md#merge-and-ci). The maintainer requested this
milestone under the [second approved priority](roadmap-to-1.0.md#approved-stage-d-priorities).
The implementation target is `0.59.0-SNAPSHOT`. This is not a release
candidate, a compatibility verdict or approval to publish.

## Consumer question

An application deploys a new toolkit client, updates a cached record and
rolls back its dependencies. Can the old binary read the **new** record
without clearing, recreating or repopulating the cache? Can the new
client first read what the old client wrote? Test both directions for
each starter with one continuously running data member per sequence.

Keep the application, serializer, settings and non-toolkit dependencies
fixed within a sequence. Only the toolkit graph changes. A pass covers
these client versions and this value contract. It does not cover schema
evolution, rolling member upgrades, member restarts, persistence, split
brain, Near Cache freshness or Hibernate data migration. Do not change
public API, dependencies, defaults, data formats or support tiers.

## Evidence and design choice

- [Cold rollback](upgrade-guide.md#direct-upgrade-and-cold-rollback)
  remains mandatory. [Direct validation](../experiments/upgrade/direct.py)
  requires three different cluster identities. The [fixture](../experiments/upgrade/common/java/upgrade/ProbeSupport.java)
  expects a miss, refill and read, and a missing candidate sentinel on
  rollback. Its success is deliberately not retained-data evidence.
- Planning checked all three saved `local-057-b` direct reports against
  their summary hashes and the published source pin. Each passed with
  three clusters and sentinel states `absent -> written -> absent`.
  The resolved graphs used Java 17, Boot 2.7.18 / 3.5.7 / 4.0.0,
  Hazelcast and Hazelcast Spring 5.7.0, and JCache 1.1.1. These are
  historical observations, not results for this milestone. Resolve and
  verify the graphs again at implementation time.
- [Boot 2](../experiments/upgrade/boot2/java/upgrade/Probe.java) tests
  native Spring Cache on an IMap. [Boot 3](../experiments/upgrade/boot3/java/upgrade/Probe.java)
  inspects a Compact map record. [Boot 4](../experiments/upgrade/boot4/java/upgrade/Probe.java)
  owns a member that stops with its context. Reusing these profiles as
  they stand would test different stores or lose the member.
- Use a separate **client-mode** fixture on all three lines with Spring
  Cache backed by the starter's JCache manager. One Compact value crosses
  both APIs in the same distributed cache. Three independent round trips
  could pass even if the managers point to different stores. Keep native
  Boot 2 and member-owned Boot 4 in their existing cold tests. Do not edit
  the pinned examples or describe the new fixture as those applications.

## State contract

Use the [direct baseline](../experiments/upgrade/direct-baseline.json):
published `0.55.0` at `e71e176c900306c886a207edc574fecf6f8a42bb`.
Use one random sequence ID for a pair of cache keys and the cache name;
never include a phase in a key. Give each writing JVM an independent
nonce. Keep the original value A, candidate value B and an untouched
control C distinguishable even when two runs use the same versions.

| Fresh client JVM | Required observations, in order | Independent check after client exit |
|---|---|---|
| Published baseline | Create the named cache exactly once, verify initial misses, write A and C via raw JCache, read both via Spring. | Same member holds A and C with the expected Compact fields. |
| Candidate | Open the existing cache. Read A and C through both APIs **before any write**. Replace A with B via Spring Cache on the same key. Verify B via raw JCache. | Same member holds B and C; A has not survived under the updated key. |
| Restored baseline | Restore the original graph and launch a third JVM. Read B and C via raw JCache and Spring Cache. Never write, load, evict or create a cache. | Same member still holds B and C. No client remains connected. |

Use direct non-loading lookups, not `get(key, loader)`, a database,
an annotation-driven fallback or a local cache. Disable Near Cache,
read-through, write-through and expiry for this fixture. Fail on any
unexpected miss, stale A, changed C, extra entry, manager replacement,
cache recreation or unplanned mutation. Track the write path and
member-side observations independently. Expected values are assertions,
never a source for an automatic repair.

### Ownership and serialization

- Start the real starter in a minimal context with
  `hazelcast.toolkit.instance.mode=client` and
  `hazelcast.toolkit.spring-cache.mode=jcache`. Verify effective mode,
  one client and one manager of each kind. Follow the
  [ownership assertions](../example-spring-boot3/samples/cache-annotations/test/sample/catalog/SpringCacheAnnotationTest.java):
  the Hazelcast JCache manager is bound to the exact starter client;
  Spring's `JCacheCacheManager` delegates to that same raw manager.
  Bind and check the same named native cache. Do not inject a substitute.
- Register a small, baseline-compiled `@HzCompact` type and explicit
  serializer through toolkit scanning. Model the
  [explicit serializer](../example-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/example/boot3/model/ExampleBookCacheEntryCompactSerializer.java).
  Check type, writer nonce, revision, text and array contents, including
  serializer-specific field names. Assert actual serializer use in each
  direction, not just Java equality or a reflective round trip.
- Keep the client model and serializer off the member classpath. Inspect
  the existing cache on the member as Compact `GenericRecord` values
  without creating missing caches. Start with a Boot 3 feasibility test
  of member inspection, remote cache lookup after manager close and
  typed decoding. Avoid configuration that requires the member to load
  the application class. If this contract fails, retain the first error
  and review the ownership or migration requirement; do not silently
  substitute an IMap or weaken the assertion.

## Implementation order

1. **Start with a failing proof.** Under `experiments/upgrade`, feed a
   valid cold report into the proposed retained validator. It must fail
   for the absent retained evidence while the existing cold validator
   still accepts it. Add synthetic passing reports and mutate one field
   at a time: wrong member, client reuse, changed cache/key, missed or
   reordered reads, stale value, refill, wrong provider, serializer
   fallback, invalid graph, mismatched digest, timeout and missing close.
2. **Verify inputs and compile once.** Add `checkRetainedRollback` in
   [the isolated build](../experiments/upgrade/build.gradle), using
   [verified direct inputs](../experiments/upgrade/direct_inputs.py) and
   the direct runtime configurations, including Boot 2 logging alignment.
   Reuse [graph and launch checks](../experiments/upgrade/upgrade.py)
   without changing the historical or cold result schemas. Use a
   separate fixture source/resource inventory and launcher. Compile
   against published dependencies only, once per Boot line. Check JAR
   and resource hashes on every launch, actual class origins for all
   eight expected toolkit modules, and equal external coordinates and
   hashes. Reject mixed versions, project classes and other starters.
3. **Own the member outside Spring.** The [supervisor](../experiments/upgrade/retained.py)
   launches a dedicated member JVM on the verified Hazelcast runtime.
   Bind IPv4 loopback, use an OS-assigned port, disable port increment
   and discovery, and pass the reported endpoint and unique cluster name
   to all three clients. Require a live, non-lite singleton with unchanged
   UUID, address and process identity before and after each phase. Verify
   distinct client UUIDs, JVM nonces and clean manager/client shutdown
   before launching the next JVM. Bound readiness, operations, process
   exits and teardown; stop only owned processes in a finally block.
   Reject early exit, reconnect to a replacement member and leaked
   processes. Do not use sleeps as proof of readiness or continuity.
4. **Prove failure detection.** In an independent disposable control
   sequence remove only B after verifying the candidate write. Require
   the restored client to report the specific missing-B condition with
   C present, no refill and the same member. A crash, wrong cluster,
   missing cache or unrelated exception cannot satisfy this control.
   Never mutate the positive sequence to simulate loss. Demonstrate
   the control first on Boot 3, then on every supported Boot line.
5. **Make the results required.** Extend the existing checks below.
   At implementation time update `gradle.properties`, review the
   `0.58.0-SNAPSHOT` to `0.59.0-SNAPSHOT` policy transition and tests,
   and update the upgrade guide, compatibility matrix, release checklist
   and unreleased notes. Keep the published 0.55.0 and historical 0.17.0
   pins separate. A missing proof blocks qualification; it does not
   justify rotating a baseline or granting an exception.

## CI and release evidence

| Boundary | Required change |
|---|---|
| [Compatibility](../.github/workflows/hazelcast-compatibility.yml) | Extend the existing three upgrade jobs, preserving names checked by [release provenance](../scripts/release-provenance.mjs). Reuse the stage and independent digest. Initialize blocked reports, upload only `retained-boot-B-RUN-ATTEMPT/report.json` even on failure, and download the exact attempt in policy. Add this plan to path filters. |
| [Snapshot policy](../scripts/api_policy.py) | Require three retained sequences and their negative controls independently of the three historical and three cold reports. Reject missing, duplicate, stale and cross-line evidence. Compare observed candidate hashes with independent API inputs. |
| [Final payload](../scripts/final_payload.py) | Run the same task on unsigned rehearsal and the exact ordinary signed ZIP before reservation. Revalidate each report against the independently checked payloads. Add three paths under `upgrade/retained/bootB/report.json`, require `retained: 3` and bind all evidence hashes at handoff. Test tampering and missing reports. |
| [Receipt replay](../scripts/release_receipt.py) | Check replay of the extended handoff; reject a missing retained report for newly qualified uploads. Explicitly review any pre-existing receipt format before changing shared validation. Never rebuild a past upload to supply evidence. Leave frozen historical publication and post-publication consumers unchanged. |

Write `experiments/upgrade/build/retained/bootB/report.json` atomically,
starting incomplete. Bind the input kind, candidate SHA/version, stage
manifest, signed bundle digest when applicable, baseline descriptor and
source, Boot and runtime versions, CI run/attempt, fixture hashes and
loaded graph. Record ordered reads and writes, expected and actual
field digests, member checkpoints, client identities, shutdown, negative
control and durations. Derive expected observations independently from
the recorded challenge and phase. A verifier must reject a replayed
sequence or a report copied between snapshot, rehearsal and signed runs.
Preserve the failing phase and sanitized reason, never local paths, raw
application values, JVM arguments or credentials.

Measure the extra member and client launches on Boot 3 before expanding.
Report per-line and overall elapsed time against the current 20-minute
upgrade and 35-minute rehearsal jobs. Investigate timeouts rather than
skipping a line or increasing limits by default. Keep the existing
snapshot grid, Maven, logging, tracing, Docker, JMH and consumer gates.

## Verification at implementation time

Use the following commands in a clean
disposable checkout, Java 17, Python 3 and a fresh run identifier:

```bash
set -euo pipefail
export VERSION=0.59.0-SNAPSHOT EXPECTED_SHA=$(git rev-parse HEAD)
export POLICY_RUN="retained-$(date -u +%Y%m%d%H%M%S)"
python3 -B -m unittest discover -s experiments/upgrade -p 'test_retained*.py'
./gradlew clean stageCompatibility "-PreleaseVersion=$VERSION"
export DIGEST=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew -p experiments/upgrade checkUpgrade checkDirectUpgrade checkRetainedRollback \
  "-PtoolkitStagingRepo=$PWD/build/development-repo" "-PexpectedManifestDigest=$DIGEST" \
  "-PreleaseVersion=$VERSION" -PapiPython=python3
python3 -B scripts/api_policy_test.py
python3 -B -m unittest discover -s scripts -p 'test_*.py'
node --test scripts/*.test.mjs
node scripts/historical-release.mjs check
git diff --check
```

Use `-Pboot=3` for diagnosis only. Repeat with warm dependencies offline
and run the [unsigned final rehearsal](release-publishing.md#final-payload-check)
with a new run ID. Require root tests, staged examples, both automatic
workflows and release tooling on the same PR head. Review any failure
by direction and route: distinguish missing data, decoding failure,
incorrect owner and infrastructure failure. Document the required
migration or explicitly mark compatibility unproven. No automatic
fallback, Stage D closure, tag or publication follows from this work.

## Planning review

Two independent read-only reviews used the base above. `gpt-6.2-sol`
(medium) examined member supervision and CI; `gpt-6.3-astra` (high)
examined cache ownership, serialization and false positives. The
coordinator chose one JCache-backed route for all three lines over
using a native map for Boot 2, and owns the shared evidence contract
and final verification. Token totals are unknown. No retained sequence
or new release workflow ran during planning.

## Implementation and review

The [client](../experiments/upgrade/retained/client/upgrade/RetainedClient.java)
starts the selected starter and binds the raw and Spring cache managers
to the same client. Its configuration is compiled into the fixture; no
application resources are loaded. The [member](../experiments/upgrade/retained/member/upgrade/RetainedMember.java)
uses only Hazelcast, JCache and its own classes. Each new member starts
with no cache. Each client exit must leave no connected clients before
the member inspects the cache.

Two implementation workers (GPT-6.2-sol, high) owned the Java fixtures
and release tooling respectively. Independent review (GPT-6.3-astra,
high) identified four gaps. The coordinator and a follow-up tooling
worker (GPT-6.2-sol, high) addressed them:

- Final values alone could hide a refill. Member statistics now require
  exactly two puts for A and C, one further put for B, and no removal
  except for the loss control. A disposable Boot 3 client modified to
  rewrite C unchanged during rollback failed with four puts.
- Qualification now binds the eleven validated report hashes before
  examples. Replacement during verification, during examples or during
  final collection cannot produce a complete signed summary.
- Contradictory failure data in the negative sequence or missing timing
  invalidates the report. Supervisor tests cover readiness timeout,
  premature exit, client timeout and interruption.

The exact provider returned by the JCache manager is the Hazelcast
implementation, not its public facade. Recheck that type, client proxy
and Compact schema inspection when changing Hazelcast. These checks are
isolated to the 5.7.0 fixture; they introduce no library dependency.
Do not treat signed-path fixture tests as a signed qualification.

## Local verification

Java 17 on Windows, working tree based on `98b7e3b`. The ten-module
development stage, historical upgrade and cold rollback passed offline.
The retained snapshot rerun used one attempt for all three lines and
rechecked the staged hashes. Both sequences passed on Boot 2, 3 and 4
in 24.6, 30.1 and 27.1 seconds respectively (per line, not CI timings).
The 152 Python tooling tests, 14 snapshot policy tests, 47 Node tests
and historical registry check passed. The first unsigned rehearsal
started before the report format included mutation counts. Its old
verifier rejected the new reports; that incomplete attempt does not count.


A fresh unsigned rehearsal (`local-059-b`) completed in 691 seconds,
including 309 seconds for upgrades and module logging. All three
historical upgrades, three direct cold rollbacks, three retained
rollbacks with their controls, and both logging modes passed. Retained
checks took 17.5, 19.8 and 18.1 seconds per line. All 161 example tests
passed (52/60/49); all 24 evidence hashes matched on recheck. The
separate Boot 4 IMap Near Cache observation was `NOT_CONVERGED` with
correct direct reads. This is [not a freshness guarantee](compatibility-matrix.md);
the JCache rollback fixture uses no Near Cache.


The offline root test build passed in 8m 7s (27 tasks executed, 41
up-to-date). Fresh XML reported 942 tests with no errors, failures or
skips, including ten tracing and three reconnect cases. The container
proof verified all five test kit cases, including mapped-address routing
against `hazelcast/hazelcast:5.7.0`. These local results do not replace
PR checks on a committed head. No signing, upload or publication ran.

## Merge and CI

[PR #66](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/66)
merged as `90cef88bcd4d603e2f40d2b7da70fb0cff0f1469` with the tested
tree of `82936ab8b9de3d8de9893165a0709fc25be62d7e`. Maven Central HTTP
429 during dependency resolution blocked the Boot 4 / 5.7.0 consumer
and downstream policy on the first attempt. The [full second attempt](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53288661584/attempts/2)
passed 27/27, including all retained controls, the unsigned rehearsal,
policy, three tracing reports, Docker and 22 JMH smoke cases.
[Integration](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53288661702)
passed on attempt 1 with separate Docker and tracing evidence.
