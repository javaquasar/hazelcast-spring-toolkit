# 0.50.0 plan: read freshness after missed invalidations

**Status: merged without release. Stage B complete.** The maintainer approved
uncached reads, local TTL and a separate reconciliation experiment within
[Stage B](roadmap-to-1.0.md#approved-stages-to-100), not a new product
direction. Base: main `505d69fb2d6f5b9d9e489f1d23953b66fb4ddc34`,
0.49.0-SNAPSHOT. [Roadmap](roadmap-to-1.0.md#0500--read-freshness-after-missed-invalidations)
| [Previous evidence](plan-0.49.0.md#merge-and-stage-b-review)
| [Runnable baseline](../example-spring-boot3/samples/cache-catalog/README.md)

## Decision to make

A reader lost its connection while another client changed a title and
deleted a book. When may the application safely serve a cached result?
Use the **uncached route from the first request** when serving the old
title or resurrecting the deleted book is unacceptable. Test local TTL
for workloads that can tolerate stale results. Do not select a production
TTL or promise a freshness deadline without an application requirement.

The deliverables are a test-only comparison, a runnable example,
a decision table and verified reports. No new public API, automatic
switching, multi-client auto-configuration, change of defaults, new
dependency, release action or Stage C work. A separate application-owned
client in a fixture is not a new starter support commitment.

## What the evidence says

- Planning rechecked the saved 0.49 consumer XML and logging markers:
  420 passes, all nine Boot/Hazelcast combinations `NOT_CONVERGED`.
  [CI](plan-0.49.0.md#merge-and-stage-b-review) agreed. The member
  stayed online. The uncached writer observed both changes. Stale hits
  continued through 15 seconds after reconnect without TTL or idle expiry.
  This is a lower bound for those runs, not a measured repair time.
- [BoundedTenantScenario](../example-spring-boot3/samples/cache-catalog/java/sample/outage/BoundedTenantScenario.java)
  and [NearCacheScenario](../example-spring-boot3/samples/cache-catalog/java/sample/outage/NearCacheScenario.java)
  used separate fixtures. Reconnection, readiness, local hits and a
  successful read by the writer do not certify another reader's view.
- Hazelcast describes asynchronous invalidation and eventual repair
  in [5.5](https://docs.hazelcast.com/hazelcast/5.5/cluster-performance/near-cache),
  [5.6](https://docs.hazelcast.com/hazelcast/5.6/cluster-performance/near-cache)
  and [5.7](https://docs.hazelcast.com/hazelcast/5.7/cluster-performance/near-cache).
  The documented reconciliation interval is 60 seconds. The documented
  tolerance is 10 missed invalidations, with a **greater than** comparison.
  Two application mutations do not measure the provider's missed sequence
  count. Neither the interval nor the threshold proves why a given entry
  stayed stale. The baseline did not observe a reconciliation cycle.
- The three cached Hazelcast JARs matched the SHA-256 values in Boot 3's
  saved first-start inventories. Static inspection with Java 17
  `javap -p -c` of `com.hazelcast.internal.nearcache.impl.invalidation.RepairingTask`
  found 60 seconds, 10 misses and a default minimum positive interval
  of 30 seconds in 5.5.0, 5.6.0 and 5.7.0. Zero interval disables
  periodic reconciliation; zero miss tolerance means something different.
  These are implementation observations, not an API to import or a
  reason to override internal limits. No new outage trials ran in planning.

## Options

| Route | Best fit | Cost and remaining risk |
|---|---|---|
| **Uncached from the start (recommended for strict reads)** | Exclude the map from every matching Near Cache rule on the selected client. If the same map also needs cached reads, use separately owned clients with explicit wiring. | A remote lookup per read; measure load and tail latency. Reject or surface failures instead of falling back to stale data. Avoids local stale hits, not a general linearizability guarantee. |
| **Positive local TTL plus invalidation (compare for tolerant reads)** | Keep `invalidate-on-change=true` and set a finite per-map `time-to-live-seconds`. | More refills and potentially bursty load. TTL ages the local copy from insertion, not from write acknowledgement or reconnect. Max-idle alone can keep a hot entry alive. Local expiry is not a write-relative SLA. |
| **Tune provider reconciliation (diagnostic option only)** | Investigate missed invalidations separately from local expiry. | More metadata work and possible refetches across the client. No immediate freshness on reconnect. Do not publish tuning advice from a single timing correlation. |
| **Replace an exclusively owned cached client (defer)** | Consider only when a cold restart is operationally acceptable and ownership is explicit. | Connection churn, cold cache, in-flight reads and old proxies. Never restart a shared client, destroy a map, call `clear()` or evict distributed entries to reset one local copy. Requires separate approval. |

Do not treat a grace timer, a successful health poll, a few matching
sentinels or `CLIENT_CONNECTED` as permission to switch back. Do not
change keys, replay mutations, introduce a local flush hook or access
Hazelcast internals in application code.

## Acceptance

### Strict route on the same keys

1. Keep the four 0.49 staged cases and their `CACHE_OBSERVATION`
   contract. First add a negative control where the writer sees fresh
   values but the service is wired to the cached route. Use a deterministic
   stale test double for this fault; a live stale hit is not mandatory.
   A stale title, a deleted title returned as present or a wrong tenant
   must fail regardless of what the writer saw.
2. Reuse the [relay](../example-spring-boot3/samples/cache-catalog/java/sample/outage/LoopbackRelay.java),
   a single live member, an independent writer and the warmed reader.
   Add a third, uncached client with a distinct identity. Verify the
   effective configuration after customizers, absence of Near Cache
   statistics and the exact client used for dispatch. A wildcard can
   accidentally select the map; test that misconfiguration explicitly.
3. On the third client run [TenantRead](../example-spring-boot3/samples/cache-catalog/java/sample/books/TenantRead.java)
   over [BoundedBookRead](../example-spring-boot3/samples/bounded-reads/README.md).
   Use the same IMap, authorized tenant keys and member throughout.
   Compare with member-side state and the writer after acknowledgements,
   while the reader is isolated, at the first reconnect reads and at
   the end. Require `Found(revised)`, `Missing` and an unchanged neighbor.
   Repeat the disconnect with new values and a reinsert to detect stale
   absence. Never change route or replace the original proxies.
4. Isolate the strict client separately while the cached route is warm.
   Prove zero cache fallback, no write replay and the same caller deadline.
   Only completed null means missing. Exercise offline, expiry, saturation,
   interruption, late completion and full permit recovery with existing
   controlled tests. Restore the original client and read a new sentinel.
   Bound waits and clean up only fixture-owned resources on every exit.

### Local expiry comparison

Use fresh isolated fixtures and the existing [declarative settings](../README.md#declarative-client-near-cache).
Keep `book-titles` member TTL and idle expiry off, no loader or
eviction pressure, and Near Cache invalidation on. Disable batching as
in the baseline. Verify effective configuration and record both sides.

| Case | Intervention | Required evidence |
|---|---|---|
| Existing baseline | 0.49 unchanged, including its 15-second window | Preserve direct checks and explicit status; never require a stale hit to pass. |
| Connected control | No relay cutoff, no local TTL | Show asynchronous invalidation can refresh both keys without a disconnect. Fail if the control cannot be established. |
| Matched outage pair | Same outage with local TTL off versus a positive test TTL, for example 5 seconds. Use identical reconciliation settings in both. | Show hot local hits before isolation, then read the updated and deleted keys through both routes. Confirm the positive-TTL reader refetches correct data and the member retains the revised title and neighbor. |

Record monotonic times for fill bounds, disconnect, each acknowledgement,
reconnect, first reads, expiration and first stable agreement. Sample
through the observation end even after three matches to detect regression.
Use a bounded window longer than the test TTL. Capture hit, miss and
expiration deltas, separate offline observations, unavailable reads,
stale values and later divergence. A global expiration count alone cannot
identify a key. Include a connected hot-key TTL control if necessary.
If the entry expired before the first reconnect read, or if an invalidation
could explain the refresh, mark attribution inconclusive. Do not present
a coincidental fresh result as proof of TTL. No exact timing assertions
on shared CI. Repeat on fresh fixtures; retain failed attempts.

### Approved diagnosis outside the merge gate

Run a separate
Boot 3 experiment on each provider. No TTL or idle expiry. Keep the
workload identical and change one variable at a time using a test-only
client configuration. Compare defaults (60 s, 10) with (60 s, 0), then
(30 s, 0). A separate no-periodic-reconciliation control uses interval
0, not a lowered internal minimum. Never try a 5-second reconciliation
interval. The properties are `hazelcast.invalidation.reconciliation.interval.seconds`
and `hazelcast.invalidation.max.tolerated.miss.count`.

Confirm each provider accepts and applies the intended client settings.
Observe for at least two configured periods plus scheduling slack, with
a separate finite watchdog and the same observation horizon for controls.
Record provider evidence of reconciliation if available. Without that
evidence, report observed behavior only. Keep the current 90-second
consumer test timeout and normal CI jobs unchanged. Do not infer a
production setting or freshness budget from this diagnostic.

## Verification and handoff

Extend the [sample](../example-spring-boot3/samples/cache-catalog/README.md)
and [consumer tests](../gradle/consumer-tests/java) without touching
published classes or pinned example inputs. Staged tests:

- `strictTenantReadsStayUncached()`: bounded independent route,
  repeated outage, direct control and explicit failure behavior.
- `localExpiryAfterMissedInvalidations()`: connected control and
  matched expiry comparison. Split fixtures if a case cannot stay
  comfortably within its watchdog; update counts before changing scope.

Add a separate named suite in [qualifyConsumer](../gradle/consumer-compatibility.gradle).
Require exact test names, current run ID, manifest, provider, mode and
one terminal record per case with raw evidence. Reject missing, duplicate,
skipped, mixed or contradictory records. Mutation tests must catch a
wrong route, stale strict response, missing deletion check, failed isolation
and a false TTL claim. Report failed, blocked and inconclusive separately.
A strict-path failure or unproven expiry control blocks sign-off.

| Boot | 5.5.0 | 5.6.0 | 5.7.0 | Total |
|---|---:|---:|---:|---:|
| 2.7.18 | 47 | 47 | 47 | 141 |
| 3.5.7 | 55 | 55 | 55 | 165 |
| 4.0.0 | 44 | 44 | 44 | 132 |
| Total | 146 | 146 | 146 | 438 |

Verified locally: 420 existing cases plus two per cell. Keep the
[5.6.0 exclusion](compatibility-matrix.md#hazelcast-version-policy)
where applicable and the 29 Maven variants on 5.7.0 separate.

Java 17 checks for `0.50.0-SNAPSHOT`, including the `freshness` runner:

```bash
./gradlew :toolkit-spring-boot3:test --rerun --no-build-cache \
  --tests '*NearCacheReconnectIntegrationTest' --tests '*BoundedTenantScenarioTest' \
  --tests '*TenantReadTest' --tests '*BoundedBookReadTest' --tests '*ReadFreshnessTest'
./gradlew :toolkit-spring-boot3:runCacheCatalog -PcatalogMode=freshness
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
git diff --check
```

Archive reports before cleaning. Run the [staging loop](plan-0.40.0.md#4-verification-and-stop-conditions)
with the new version and separate output directories. Verify one frozen
manifest, all cells, Maven launches, API and metadata, unchanged production
classes and 28 pinned inputs. Require automatic Compatibility and Integration
Tests on the same PR head, including tracing, Docker, JMH and native evidence.
No duplicate dispatch or release action.

Planning used `gpt-6.3-astra` high for strict-route review and
`gpt-6.2-sol` medium for controls and test design. The coordinator
checked saved reports, documentation and resolved artifacts. For
implementation assign separate strict-reader and expiry fixtures;
the coordinator owns shared contracts, build, runner and verification.
Use independent review for outage races and one read-only monitor for
a requested PR. Token usage unknown.

**Stage B exit:** [accepted by the maintainer](#merge-and-stage-b-decision).

## Local evidence

These are working-tree checks above the base SHA, not results from
GitHub Actions or a published release. The [runner and decision table](../example-spring-boot3/samples/cache-catalog/README.md#choose-a-read-route)
distinguish the strict service route from the writer control.

- [StrictReadScenario](../example-spring-boot3/samples/cache-catalog/java/sample/outage/StrictReadScenario.java)
  checks the exact dispatch, the two missed mutation sequences and an
  independent outage of the bounded client with a warm alternative.
- [LocalExpiryScenario](../example-spring-boot3/samples/cache-catalog/java/sample/outage/LocalExpiryScenario.java)
  builds the map rule via toolkit properties and the client factory.
  The relay is fixture-only. A synchronous demand expiration can add
  one expiration and one invalidation request during a single refetch
  without adding a miss. Count this only on the first evidenced refetch
  of that key; require all keys and reject any unexplained request.
  Earlier expiration by a background task needs a subsequent miss.
- Two `gpt-6.2-sol` medium workers split the fixtures. Independent review
  prompted negative tests for foreign titles, unexpected absence and
  per-key expiration sequences. The coordinator owns the report gate
  and experiment.

Three preliminary failures changed the checks. The standalone strict
runner initially missed its second warm hit with the reader already
subscribed during seeding. Seed before subscribing; do not retry or
relax the required hit. The first Boot 3 / 5.7.0 staged hot-key control
reported an inconclusive expiration between reads. Java 17 bytecode
inspection of the three provider JARs showed that both heap expiration
paths call `invalidate` before `onExpire`. Require exactly one request
per expiration in this closed fixture, whether it occurred on demand
or in the background. Reject too few or too many, and still require
the correct per-key refetches. These counters are not an attribution
algorithm for a shared production map. A focused rerun also captured
a delayed initial `CLIENT_CONNECTED` before relay cutoff. The new
fixtures register listeners in client configuration and consume the
initial connection before warming. They require a new disconnect and
reconnect in order, not a drained queue or a fixed sleep.

### Packaged checks

The full Java 17 build passed 1,123 tests without skips, including the
Docker mapped-address test with `hazelcast/hazelcast:5.7.0`, 90 HTTP
tests and ten tracing tests. Both HTTP and meter contract validators
passed against the completed reports.

The local 350-file stage manifest SHA-256 was
`a2126194bd3d7fcf2c414b1425a3348f5d99ef65d372f357707dd049a7b16a5d`.
All ten production JARs had the same class entries and bytes as 0.49.
All 28 pinned example inputs were unchanged. API and metadata fixtures
passed; both findings files matched the preceding reports. The separate
Maven suite passed 135 launches (41 / 53 / 41) in 29 variants on 5.7.0.

The standalone `freshness` mode succeeded. The nine staged cells passed
438 tests without skips on the same manifest. A local Boot 3 / 5.7.0
mutation run rejected 23 damaged reports including mixed runs, incorrect
provider or manifest, wrong route, stale answers, missing deletion,
lost isolation and false or incomplete expiry evidence.

| Observation | Result across all nine cells |
|---|---|
| Strict bounded route | 9/9 verified update, missing, reinsert, tenant isolation, separate offline failure with no fallback and sentinel recovery. |
| Connected controls | 9/9 verified both invalidations and 9/9 observed local expiration of a hot key without writes. |
| Matched outages, TTL off | 18/18 returned both stale values throughout the seven-second window. This is not a required outcome. |
| Matched outages, local TTL five seconds | 18/18 initially hit both old entries, then refetched both correct results and kept agreement through the observation end. |
| Original 15-second baseline | 9/9 reported `NOT_CONVERGED`. No post-reconnect read was unavailable. |

The TTL case took 44.78 to 45.04 seconds per cell including controls
and repeats; the strict test took 1.07 to 1.14 seconds. These are test
durations, not request budgets. No application staleness allowance,
remote capacity target or production TTL was selected.

### Provider experiment

Follow the [separate command](../example-spring-boot3/samples/cache-catalog/README.md#investigate-reconciliation-separately).
Each provider rejected a negative value for **each** setting. The first
5.5.0 probe expected a thrown exception and failed before observation:
Hazelcast logged the rejection while the remote get completed. The
final runner requires a property-specific cause from that client or
a propagated exception. The two expected probe diagnostics are not
failures in the subsequent valid trials. A successful get by itself
does not establish that the Near Cache even started.

Each valid trial checked its inputs, logged handler initialization,
proved local hits and isolated the reader. Positive settings were
accepted. There was no independent signal that a particular periodic
scan ran or that the threshold was crossed. The requested intervals
and miss tolerances below describe inputs, not verified schedules.
No change to the default client configuration follows from this test.

Post-reconnect sample pairs in the final Java 17 trials (seconds / misses):

| Provider | 60 / 10 | 60 / 0 | 30 / 0 | 0 / 0 |
|---|---:|---:|---:|---:|
| 5.5.0 | 255 | 254 | 255 | 255 |
| 5.6.0 | 255 | 255 | 255 | 255 |
| 5.7.0 | 255 | 255 | 255 | 255 |

All 3,059 pairs returned the old title **and** the removed title from
local hits. Neither key was unavailable. The direct checks saw the
revised and absent values and the unchanged neighbor. The twelve
windows each covered at least 130 seconds after reconnect, with local
TTL and idle expiry disabled. No first agreement was observed.
This is a lower bound for these runs, not a defect diagnosis, a claim
that repair never occurs or a latency estimate. Do not select provider
tuning as a replacement for the uncached route. One fixture per arm,
one member, two changed keys and no further writes limit generalization.

## Merge and Stage B decision

[PR #55](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/55)
merged to main as `b5d7cc3788258f469143d3c31a10c98d32bbbfcb`, without
publication. Its tree matched checked head
`dbf1c458094213254291c368fabde057cc92e2e2`. All 32 checks passed on
the first attempt, with no skips or cancellations.
[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52790945004)
covered 438 staged tests including 18 new cases, 29 Maven variants,
22 JMH smoke cases, 30 tracing tests and Boot 4 AOT. The
[independent native comparison](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52790945004/job/163407752419)
passed; output hashes differed. Both the baseline and
[Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52790945058)
verified Docker execution. Integration also supplied ten separate
tracing tests. The long reconciliation experiment was local, not CI.

The maintainer approved closing B after reviewing the results. Use the
bounded uncached service for reads that cannot tolerate local stale
hits. Handle its failure instead of switching routes. Keep TTL optional
for explicitly tolerant workloads; neither the example nor a readiness
event defines a freshness budget. Remote read capacity, refill bursts
and concurrent writes still need application-specific assessment.
Do not promote provider tuning or client replacement. Proceed to
[Stage C planning](plan-0.51.0.md), not a release or a contract freeze.
