# 0.66.0 plan: reliable Near Cache evidence

**Stage D, merged, not published.** Base: main
`9d79d06d8b27cbcd7136e3c6224799b3a1623b9c` after
[PR #67](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/67).
Implement the first two [approved decisions](roadmap-to-1.0.md#approved-stage-d-completion-path)
together. The working version is `0.66.0-SNAPSHOT`.

## Consumer question

Can a consumer tell whether a hot entry was refreshed by local expiry
on a continuously connected client, rather than by a connection reset?
Can the consumer choose a safe route when missing an update or deletion
is unacceptable? Improve the evidence and guidance, not the runtime.

- [Attempt 2](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53297753824/job/165061324244#step:8)
  failed in `connected-hot`: two accepted relay connections instead of one.
  The reads were stable. The assertion ran before the final lifecycle
  check. Neither the fate of the original connection nor the source of
  the extra connection is known. A local 8/8 repeat and a green third
  attempt do not identify the cause.
- [Attempt 3](stage-d-assessment.md#near-cache-decision) separately saw
  149 stale samples per key on each Boot line with no local TTL. This
  is not the TTL failure. Do not require that count, staleness itself,
  or spontaneous convergence for a pass.
- The saved `local-065-a` retained reports resolved Java 17.0.12, Boot
  2.7.18 / 3.5.7 / 4.0.0 and aligned Hazelcast and Hazelcast Spring
  5.7.0. Recheck actual candidate graphs. These are not 0.66.0 results.

## Regression first

Use dedicated Boot 3 fixture tests alongside
[ExpiryReadFreshnessTest](../example-spring-boot3/samples/cache-catalog/test/sample/outage/ExpiryReadFreshnessTest.java).
Do not add synthetic faults to the normal six consumer cases.

| Control | Stimulus and required result |
|---|---|
| Extra socket | Warm the reader, identify its only active relay pair, open a second loopback socket without authenticating, wait for upstream registration, then close only the extra pair. Demonstrate the old equality check fails. The new control passes only if the original pair survives, the extra pair is accounted for, and both clients remain healthy. |
| Real disconnect | Block the relay, observe original pair closure, reader disconnect, a rejected retry and an offline cold read. Reopen, verify a different pair, reconnect, same client and member IDs, working writer and fresh sentinel. Applying the connected predicate to this history must fail even after recovery. |
| Replacement or ambiguity | Reject replacement at equal active count, reused IDs, missing baseline, multiple possible original pairs, missing close of the injected socket, event gaps, unexpected writer events or an unresolved observation boundary. |
| Lifecycle without matching transport | A disconnect or recovery during a connected window invalidates it even if the relay count is unchanged. Delay a callback across the end check to exercise ordering. No inference from an empty queue alone. |

Use bounded condition waits and deterministic synchronization, not new
sleeps, automatic retries or higher timeouts. Close all test clients,
accepted sockets, worker threads and the isolated member on every path.

## Implementation design

- **Transport.** In [LoopbackRelay](../example-spring-boot3/samples/cache-catalog/java/sample/outage/LoopbackRelay.java)
  assign non-reused pair IDs under the existing lock. Record gate changes,
  acceptance, rejection and one terminal event per accepted pair with
  sequence, monotonic time, loopback endpoints and close reason. Distinguish
  EOF, error, explicit block and teardown. Maintain the active set and
  preserve existing counters for outage callers. Do not log payload bytes.
- **Continuity.** In [LocalExpiryScenario](../example-spring-boot3/samples/cache-catalog/java/sample/outage/LocalExpiryScenario.java)
  bind the original pair after warm-up. Check its uninterrupted presence
  through the final direct reads for both connected cases. Correlate with
  reader and writer lifecycle history, member/client UUIDs and the relay
  gate. Establish a bounded end checkpoint before intentional shutdown;
  retain callback history and emit the timeline even on early failure.
  If ownership, ordering or continuity cannot be proven, fail as
  inconclusive. A counter delta alone, a stable UUID, or simply changing
  equality to a lower bound is not sufficient.
- **Outage and expiry.** Keep both matched outage pairs, blocked retries,
  no bypass, per-key first local hits, exact fresh refetches (including
  deletion), expiration/invalidation accounting, zero evictions and
  sustained agreement. Keep the 5-second local TTL, 7-second expiry
  window, 15-second independent reconnect observation and existing
  watchdogs. Keep no-TTL samples observational. Do not change the
  strict client's offline result, reinsert checks or zero fallback.
- **Packaged evidence.** Extend [verifyFreshness](../gradle/consumer-compatibility.gradle)
  to validate ordered, case-scoped evidence independently of the final
  verdict. Keep the six labels, two consumer methods, invocation,
  provider and manifest checks. Use a distinct trace prefix so existing
  lifecycle records are not double counted. Mutate a good trace: drop
  or duplicate an event, reorder it, substitute another case, swap pair
  IDs or retain only the terminal marker. Each must fail. Preserve a
  minimal case-level result on success and the timeline on failure in
  the existing CI jobs, tied to head and attempt. A green task alone
  did not expose per-test results in the last successful baseline.

## Documentation and scope

Align the [README](../README.md#declarative-client-near-cache),
[route table](../example-spring-boot3/samples/cache-catalog/README.md#choose-a-read-route),
[upgrade guidance](upgrade-guide.md#independent-reconnect-control) and
[matrix](compatibility-matrix.md#hazelcast-version-policy). Invalidation
can be missed during disconnection even when enabled. Explain why a
second TCP opening is not a disconnect verdict.

- Strict IMap reads, including rollback: use an uncached client from
  the first request. Check exact rules, wildcard matches and late
  customizers. Never use cached fallback or turn unavailability into
  absence. Readiness is not a freshness signal.
- Tolerant reads: leave invalidation enabled and evaluate a positive
  local TTL against refill cost. Age starts at local insertion. Max idle
  cannot bound a hot key. No deadline from a write or reconnect, no
  JCache generalization, automatic clearing, failover or new defaults.
- At implementation, set `0.66.0-SNAPSHOT`, review the policy transition
  from `0.65.0-SNAPSHOT` in the policy JSON, validator and tests, and
  update [unreleased notes](unreleased.md). Do not regenerate contract
  fingerprints to hide drift. No public API or dependency change.
  Preparing the 1.x inventory and qualifying the internal candidate are
  later work. No freeze, closure, signing, release tag or upload here.

## Verification

Use a disposable checkout, Java 17, Docker and Bash. Capture the red
control first. After the fix run three independent focused executions,
retaining each outcome. Do not discard a failed attempt.

```bash
set -euo pipefail
export HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0
for pass in 1 2 3; do
  status=0
  ./gradlew :toolkit-spring-boot3:test --tests 'sample.outage.*' --rerun-tasks --no-build-cache || status=$?
  dest="outage-results-$pass"
  mkdir "$dest"
  cp toolkit-spring-boot3/build/test-results/test/TEST-sample.outage.*.xml "$dest/"
  if (( status )); then exit "$status"; fi
  python3 -B scripts/check_expiry_trace.py "$dest/TEST-sample.outage.ExpiryReadFreshnessTest.xml" local \
    "$dest/TEST-sample.outage.RelayContinuityTest.xml"
done
python3 -B scripts/api_policy_test.py
python3 -B scripts/test_expiry_trace.py
./gradlew clean test --no-build-cache
./gradlew clean stageCompatibility
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew :example-spring-boot{2,3,4}:qualifyConsumer -PusePublishedToolkit=true \
  -PtoolkitStagingRepo=build/development-repo -PverifyConsumer=true \
  "-PexpectedManifestDigest=$digest" -PapiPython=python3 --rerun-tasks
git diff --check
```

Review suite XML, timestamps, case counts, origins and failures before
cleaning. Require the complete Java 17 Gradle grid (three Boot lines
against aligned 5.5.0, 5.6.0 and 5.7.0 with the existing 5.6.0 condition),
three Maven profiles on 5.7.0 and the unsigned rehearsal. Require
automatic Integration Tests and Compatibility on the same PR head.
The [GitHub Monitor](multi-agent-plan.md#github-monitor) checks tracing,
Docker, JMH, policy and the new case-level proof for the correct attempt.
Stop on missing, stale, skipped or ambiguous evidence, strict-route
regression, unexplained disconnect or resource leak.

## Review and handoff

The planning reviews were read-only: `gpt-6.2-sol` (medium) proposed
transport and lifecycle controls; `gpt-6.3-astra` (high) reviewed consumer
guidance and freeze boundaries. Token usage is unknown. No candidate
tests ran during planning.

For implementation, keep relay and continuity changes together. Assign
a separate reviewer to challenge races and false passes, and a second
worker to documentation only. The coordinator owns the trace contract,
Gradle, CI and final verification. Report actual resolved versions,
failure timelines, repeat results, elapsed times and remaining limits.

## Local implementation evidence

The extra-socket regression failed with the old predicate (expected one
opening, observed two). The new test waits for the extra pair to register
and close. The member-side reader endpoint must still match the original
pair. This reproduces the assertion problem, not the cause of the earlier
CI opening.

Review found three races: independent loss before blocking, a premature
shutdown marker and a late acceptance after teardown. The relay now
checks the original ID while blocking and emits its final marker after
the workers stop. Both clients require an explicit stop before the
shutdown callback. [Relay controls](../example-spring-boot3/samples/cache-catalog/test/sample/outage/RelayContinuityTest.java)
exercise replacement, extra sockets, ambiguous endpoints and delayed or
unexpected callbacks. [Trace replay](../scripts/check_expiry_trace.py)
checks sequence, gate, lifecycle, endpoint and pair ownership separately
from the expiry counters.

Three uncached Java 17 runs of `sample.outage.*` on Hazelcast 5.7.0
passed 21 tests each with no skips (93, 97 and 126 seconds including
Gradle). All six histories in each run passed replay. These are local
working-tree results, not PR, release or freeze evidence.

The local Java 17.0.12 build staged ten unsigned snapshot JARs. Across
the module runs, including forced reruns of three up-to-date suites,
1,055 tests passed without skips, including tracing and the Docker
test kit case. Each of the three Hazelcast lines (5.5.0, 5.6.0 with
the existing exclusion, 5.7.0) passed the same Gradle consumer checks:
52 on Boot 2.7.18, 60 on 3.5.7 and 49 on 4.0.0. All nine cells used
the same snapshot manifest. Maven 3.9.11 passed all three profiles on
5.7.0. One separate Python classpath test could not create a symlink
on Windows; it was skipped, not counted as passed.

The independent no-TTL observation returned `NOT_CONVERGED` in all nine
cells. Both the updated and deleted keys stayed stale throughout the
observation (134 to 137 samples per key). These counts are not pass
thresholds. No change to caching semantics or freshness guarantees
follows from the successful TTL controls. The unsigned final-coordinate
rehearsal and automatic PR checks remain required on the reviewed head.

## Merge and CI

[PR #68](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/68)
merged as `34da08bb0f71918f44c562277ae63879c9db36db`. On PR head
`0079082097832c2bad2ea49d1d57da7302af35f0`, attempt 1 passed
[Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53326293324)
and [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53326293381)
(27 jobs). The monitor verified Docker, four tracing reports, 22 JMH
smoke cases, the integration relay controls and all nine consumer trace
replays. Policy reported `complete` and `no-protected-change`. The
unsigned rehearsal used 0.66.0, not 1.0.0. No signature, release tag
or Central upload followed.
