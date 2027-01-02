# Stage D assessment: 0.65.0 development candidate

For the later decision see the [0.70.0 contract review](stage-d-contract-review.md).
The observations below remain specific to 0.65.0.

**Recommendation after PR #67: proceed to candidate preparation, keep
Stage D open.** The ten development milestones from 0.56.0 through
0.65.0 are merged. The supported JVM matrix, unchanged clients and
rollback passed. Resolve the TTL control ambiguity and qualify a signed
candidate before requesting closure. There is no decision to freeze the
contract, change defaults or publish.

## Evidence after merge

[PR #67](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/67)
passed 34 checks on `bd21676dff32155b0098391d0fa9ea8fd0297be0`.
The [main merge](https://github.com/javaquasar/hazelcast-spring-toolkit/commit/9d79d06d8b27cbcd7136e3c6224799b3a1623b9c)
has the same Git tree, `15d98dc3d869bcde9ddd5ebcee71ce1361feb439`.
[Post-merge CodeQL](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53302262506)
passed all four jobs. Main is still `0.65.0-SNAPSHOT`.

| Evidence | Decision |
|---|---|
| [Compatibility, attempt 3](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53297753824/attempts/3) | 27/27 jobs passed, including three tracing reports (10 tests each), Docker execution and 22 JMH smoke cases. Smoke tests are not a performance guarantee. |
| [Integration Tests, attempt 1](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53297753845/attempts/1) | Automatic `all-tests` on the same PR head. Separate tracing (10/10) and Docker proof confirmed. [Release tooling](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53297753858) also passed. |
| [Snapshot policy](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53297753824/artifacts/18466964880) | `complete`, `no-protected-change`. Nine Gradle cells on Java 17 and three Maven profiles. Three each of historical upgrade, direct upgrade with cold rollback and retained rollback. The protected inventory is not a blanket 1.x promise. |
| [Unsigned final-coordinate rehearsal](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53297753824/artifacts/18466953924) | 161 rebuilt tests (52/60/49), ten modules, zero direct API findings, 79 reviewed historical findings and 37 advisory metadata differences. No signed bundle digest. |

The policy evaluates the staged snapshot; the rehearsal evaluates
unsigned final coordinates. Their manifests are different by design.
The [assessment script](../scripts/stage_d_assessment.py) always returns
`NO-GO for release` after a successful rehearsal. This is a limit of
its remit, not a failed cache assertion. CI confirms the matrix separately.

### Near Cache decision

On Hazelcast 5.7.0 each Boot line observed **149 stale reads of the
updated key and 149 stale reads of the deleted key** in 15 seconds
after reconnect, with zero fresh or unavailable results. The warmed
IMap reader had local TTL and max idle disabled. Independent uncached
controls saw the correct state. This is not a measurement of every
matrix cell, permanent staleness, a JCache claim or a recovery deadline.

Keep Near Cache opt-in. Strict reads use a client with no matching
Near Cache rule from the first request. Do not retry on a cached client
or translate an offline response into absence. For tolerant reads,
consider a positive local TTL and measure refill cost. It starts at
local insertion, not write acknowledgement. Neither readiness nor
reconnection proves freshness. See the [route decision table](../example-spring-boot3/samples/cache-catalog/README.md#choose-a-read-route).

### Failed attempts

- [Attempt 1](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53297753824/job/165056959813#step:5):
  Maven Central HTTP 429 before Boot 3 compilation. That cell passed
  on subsequent attempts.
- [Attempt 2](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53297753824/job/165061324244#step:8):
  the [connected-hot control](../example-spring-boot3/samples/cache-catalog/java/sample/outage/LocalExpiryScenario.java)
  counted two relay openings instead of one. Reads were stable.
  [The relay](../example-spring-boot3/samples/cache-catalog/java/sample/outage/LoopbackRelay.java)
  counts successful TCP openings, not logical disconnects. The lifecycle
  assertion followed the failed assertion. The original socket's fate
  is unknown. All eight local TTL tests passed on repeat, and attempt 3
  passed the Boot 3 task without individual success XML. Neither explains
  the second opening. Both failed attempts also blocked downstream policy.

## Inventory since 0.55.0

The comparison starts at published `e71e176c900306c886a207edc574fecf6f8a42bb`.
Through the assessed main merge `9d79d06d8b27cbcd7136e3c6224799b3a1623b9c`
there are no changes to toolkit module production sources, module build
files, configuration contract or API review register. Root build changes
separate unsigned rehearsals and qualification from publication.
The [unreleased notes](unreleased.md) cover the direct and historical
client paths, distribution and announcement gates, retained rollback
and the [six follow-up milestones](roadmap-to-1.0.md#stage-d-follow-up).

| Question | Evidence and limits |
|---|---|
| Did the public API change? | Direct comparison with 0.55.0: 10 modules, 102 types, zero findings. Historical 0.17.0: 79/79 findings reviewed, not 79 new issues. Keep the [scanner migration window](java-api-compatibility.md). |
| Did configuration change? | Compared with 0.17.0: 32 additions and five known Boot 2 metadata gaps, none blocking. This is not a direct metadata comparison with 0.55.0. CI verified the [configuration contract](configuration-compatibility.md), settings, HTTP, health and meter observations. |
| Can data survive rollback? | Old readers can read the additive fixture. An old replacement write discards the added field. Incompatible field types require an explicit migration. The [migration drill](upgrade-guide.md#application-migration-drill) tests a failed binding, unchanged binaries and rebuilt consumers, not arbitrary schemas. |
| Can servers be mixed? | Community 5.5.0 -> 5.6.0 and 5.6.0 -> 5.7.0 refused a minor join. Same-version recovery preserved the data. No Enterprise or cross-minor rolling guarantee. |
| Can the cached route serve strict reads? | No. [Reconnect observations](upgrade-guide.md#independent-reconnect-control) are bounded samples. A stale hit after reconnect is possible. Use the independent uncached path for strict reads. |

## Local results

Attempt `local-065-a` at `378fa728ed514b08372aeb66b37a5369c15df8ef`,
Java 17, Hazelcast 5.7.0. Unsigned repository
manifest SHA-256:
`1e631007b208db90bde54fbb93f0b8dcbaf4adda03faac75b40b99c91c09669b`.
All 13 upgrade reports passed: historical, direct and retained for
each Boot line, Boot 2 logging with both metadata formats, Compact
evolution and the Community member boundary. The assessment also
rejected a substituted rehearsal from 0.59.0.

The reconnect observation window is 15 seconds. Counts below are
post-reconnect samples, not throughput or a staleness bound. Stale
counts are shown as update / deletion. A completed exercise does not
mean the cached route converged.

| Spring Boot | Rebuilt tests | Samples | Stale | Cached result |
|---|---:|---:|---|---|
| 2.7.18 | 52 | 138 | 138 / 138 | NOT_CONVERGED |
| 3.5.7 | 60 | 137 | 137 / 137 | NOT_CONVERGED |
| 4.0.0 | 49 | 138 | 138 / 138 | NOT_CONVERGED |

All 161 tests passed without skips. All three independent uncached
controls saw the expected update, deletion and unaffected tenant.
There were no unavailable reads in the reconnect observations.
The assessment returned `local: passed` and an empty production
diff inventory. Do not rely on reconnect alone to restore freshness.

## Reproduce

Use a disposable full checkout, Java 17 and Python 3.11+. From the
candidate revision run the following in Bash with a fresh attempt ID.
The local run used `local-065-a`. These commands build only a temporary
unsigned repository. Do not mix reports from different attempts.

```bash
set -euo pipefail
export EXPECTED_SHA=$(git rev-parse HEAD)
export POLICY_RUN="local-065-$(date -u +%Y%m%d%H%M%S)"
python3 -B scripts/final_payload.py rehearsal 0.65.0
python3 -B scripts/stage_d_assessment.py "build/final-payload/$POLICY_RUN" \
  "$EXPECTED_SHA" 0.65.0 "$POLICY_RUN"
```

The assessment script and workflow wiring were added after the tested
payload commit. For a fresh rehearsal run both commands at the new head.
The assessment rechecks the manifest, comparison inputs, client graphs,
configuration rejection and close, retained values, server identities,
schema checkpoints and per-key sample totals. An incomplete report or
a mixed attempt fails the command. The inventory diff is for review;
it cannot infer a compatible behavior change from file names.

## Approved path to 1.0

The maintainer approved the [four completion decisions](roadmap-to-1.0.md#approved-stage-d-completion-path).
The following checks explain how to evaluate them. The internal candidate
path was selected; a public prerelease is not planned.
Apply the [exit criteria](roadmap-to-1.0.md#100--release-criteria) and
[distribution requirements](library-audit.md#distribution).

- **Make TTL evidence conclusive.** Correlate relay socket IDs, open
  and close times, active connections and client lifecycle events on
  success and failure. Inject a real disconnect and an extra socket
  independently. Require the former to fail the connected control and
  distinguish the latter without accepting an unproven connection.
  Repeat on CI with expiry attribution intact. A rerun alone is cheaper
  but leaves a false pass or false alarm possible.
- **Review the stable surface.** List protected Java entry points,
  configuration defaults, bean selection and ownership, health, HTTP,
  metrics, cache semantics and exclusions. Retain the deprecated scanner
  through 1.x. Keep Boot 2 Legacy and Boot 3/4 Primary on the exact
  [matrix](compatibility-matrix.md#hazelcast-version-policy), including
  the conditional Hazelcast Spring 5.6.0 exclusion. Maven covers 5.7.0
  only. Mixed minors, persistence, arbitrary schema migration, automatic
  failover and general native support are outside these claims.
  Require a separate freeze decision under the [support policy](support-policy.md).
- **Use an internal candidate.** No production module change since
  0.55.0 justifies a train of intermediate uploads. Keep the published
  direct baseline and the independent 0.17.0 comparison. Review the
  [policy inputs](../gradle/compatibility-policy.json), baseline check
  and tests for the proposed version. A public prerelease would allow
  external feedback but adds a publication and baseline review. The
  [CI stage](../.github/workflows/hazelcast-compatibility.yml) appends
  `-SNAPSHOT`; the [validator](../scripts/api_inputs.py) accepts only
  numeric triples plus that suffix. A fixture rejected
  `1.0.0-rc.1-SNAPSHOT`. Do not bypass the check to publish an RC.
- **Qualify the reviewed candidate.** With approval, prepare a final
  non-snapshot version and cumulative notes in a PR. Require matching
  head and merge trees and both automatic suites again. Separately
  authorize a [signed dry run](release-confidence-checklist.md#manual-dry-run)
  on that exact main SHA, without a tag or upload. Verify 350 ZIP entries,
  50 signatures, all ten modules, binary comparisons, rebuilt examples
  and both rollback modes on the signed bytes. Stop on any unexplained
  ownership, readiness, strict-read or upgrade failure.
- **Decide closure and publication separately.** After acceptance of
  the evidence, request explicit Stage D closure. Only with release
  approval use one [publication trigger](release-publishing.md#hybrid-release-strategy).
  Requalify the actual upload. With `USER_MANAGED`, confirm in the Portal,
  verify 20 public POMs and main JARs plus the three published consumers
  before announcing and recording the release.
