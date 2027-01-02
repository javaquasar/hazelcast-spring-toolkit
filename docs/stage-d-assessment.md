# Stage D assessment: 0.65.0 development candidate

**Recommendation: proceed to PR review, not a 1.0 freeze or release.**
This is a local development assessment, not a published support
statement. [PR #66](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/66)
verified 0.59.0 on GitHub. Its CI does not qualify subsequent commits.

## Inventory since 0.55.0

The comparison starts at published `e71e176c900306c886a207edc574fecf6f8a42bb`.
Through the locally rehearsed commit `378fa728ed514b08372aeb66b37a5369c15df8ef`
there are no changes to toolkit module production sources, module build
files, configuration contract or API review register. Root build changes
separate unsigned rehearsals and qualification from publication.
The [unreleased notes](unreleased.md) cover the direct and historical
client paths, distribution and announcement gates, retained rollback
and the [six follow-up milestones](roadmap-to-1.0.md#stage-d-follow-up).

| Question | Evidence and limits |
|---|---|
| Did the public API change? | Direct comparison with 0.55.0: 10 modules, 102 types, zero findings. Historical 0.17.0: 79/79 findings reviewed, not 79 new issues. Keep the [scanner migration window](java-api-compatibility.md). |
| Did configuration change? | Compared with 0.17.0: 32 additions and five known Boot 2 metadata gaps, none blocking. This is not a direct metadata comparison with 0.55.0. Preserve the [configuration contract](configuration-compatibility.md) and rerun settings, HTTP, health and meter observations in CI. |
| Can data survive rollback? | Old readers can read the additive fixture. An old replacement write discards the added field. Incompatible field types require an explicit migration. The [migration drill](upgrade-guide.md#application-migration-drill) tests a failed binding, unchanged binaries and rebuilt consumers, not arbitrary schemas. |
| Can servers be mixed? | Community 5.5.0 -> 5.6.0 and 5.6.0 -> 5.7.0 refused a minor join. Same-version recovery preserved the data. No Enterprise or cross-minor rolling guarantee. |
| Can the cached route serve strict reads? | No. [Reconnect observations](upgrade-guide.md#independent-reconnect-control) are bounded samples. A stale hit after reconnect is possible. Use the independent uncached path for strict reads. |

## Local results

Attempt `local-065-a`, Java 17, Hazelcast 5.7.0. Unsigned repository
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

## Remaining decisions

- **Blocked pending PR evidence:** run Integration Tests and Compatibility
  at the same final head. Review all nine Boot/Hazelcast cells, Maven
  starters, HTTP and metrics, tracing, Docker, JMH and the policy result.
  Investigate any actual strict-route, ownership, readiness or rollback
  failure. A stale tolerant read does not qualify as a strict read.
- **Not tested here:** signed Central ZIP, public repository downloads,
  Enterprise rolling updates, persistence and actual application data
  conversions. Multi-cluster and starter-wide native support remain
  experimental under the [support policy](support-policy.md).
- **Separate decisions:** review the [1.0 criteria](roadmap-to-1.0.md#100--release-criteria)
  and [distribution requirements](library-audit.md#distribution). Stage D
  closure, a stable contract freeze and publication each require explicit
  approval. No tag or version reservation is implied.
