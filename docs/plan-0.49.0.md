# 0.49.0 plan: predictable cache reads

**Status: [merged in PR #54](#merge-and-stage-b-review), Stage B still open, not released.** The maintainer requested
implementation of [Stage B](roadmap-to-1.0.md#approved-stages-to-100) after
[Stage A passed review](plan-0.48.0.md#merge-and-stage-a-review).
Base: main `327241338cedd3495794290a37f6c1fd7fad7ed3`, 0.48.0-SNAPSHOT.
[Roadmap](roadmap-to-1.0.md#0490--predictable-cache-reads) |
[Audit](library-audit.md#product-options) |
[Compatibility](compatibility-matrix.md#hazelcast-version-policy)

## What a consumer should be able to do

Run a local book catalog, give two tenants the same book ID, rename
one title and remove it without changing the other tenant's results.
Then disconnect a reader while a writer remains online. Show the caller
what happened to each read, and which route to use if an old title or
a deleted title is unacceptable.

Deliver one documented Java 17 application example with two exercises:

1. Spring Cache annotations on native IMap **or** JCache, backed by an
   independent in-memory store.
2. A plain IMap read model with a bounded caller and a Near Cache
   comparison. Share the key format and fixtures, not the physical cache.
   This does not put a deadline on a Spring interceptor or assume JCache
   and IMap entries with the same name are interchangeable.

Keep it under [samples](../example-spring-boot3/samples), outside
`src/main` and published artifacts. Provide a small executable entry
point on the Boot 3 test runtime, a dedicated Gradle run task and
copyable commands for both modes and the outage exercise. Require no
external cluster. Print synthetic input, route, outcome and expected
result; exit nonzero on a broken invariant. Tests must call the same
scenario code as the entry point, not a second implementation.

**Out of scope:** production changes, a public key type, a new starter
option, dependency or support change, general retry middleware, writing
through Near Cache during an outage, multi-client auto-configuration,
MapStore, benchmarking and Stage C. If a toolkit defect is reproduced,
record a minimal failing case and review any scope change separately.

## Starting evidence

Planning checked all 350 files against the saved 0.48 stage manifest
`88400b2f671f65f9379f079c7f7392b9a8365496aad919da01eb758bba3677ea`.
Nine matching reports contained 384 passing cases and current recovery
markers. Their first-start inventories resolve Boot 2.7.18 / 3.5.7 /
4.0.0 with Spring 5.3.31 / 6.2.12 / 7.0.1 and Hazelcast 5.5.0, 5.6.0
and 5.7.0. Those minimal inventories are not evidence of both cache
adapters. These are previous results, not a new build.

| Existing proof | Gap to reproduce before adding the recipe |
|---|---|
| [Scalar catalog](../example-spring-boot3/samples/cache-annotations/README.md) uses `#p0`. | With tenant first, that key aliases different books. With ID alone it aliases tenants. Default Spring keys for two read arguments and three rename arguments differ. Show the wrong warm value or stale entry through a proxy, not just unequal key objects. |
| [BoundedBookRead](../example-spring-boot3/samples/bounded-reads/java/sample/books/BoundedBookRead.java) controls a plain map, permits and a monotonic deadline. | A service that maps every exception to an empty result hides unavailability. Reproduce this with a controlled offline failure; retain a real completed miss as the control. |
| [Near Cache selection](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/NearCacheCompatibilityTest.java) compares different maps. [Existing outage tests](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/OperationBudgetIntegrationTest.java) replace the member. | Neither proves freshness for the same entries after missed invalidations. First prove that the reader alone can be isolated without replacing the member. A stale hit is a possible observation, not a required failure. |

## B1. Tenant catalog

Extend the annotation sample without changing its scalar example.
Reuse the [starter-selected manager fixtures](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/SpringCacheAnnotationCompatibilityTest.java).
Call Spring proxies from another bean. Pass the authorized tenant
explicitly from a trusted request boundary; encoding a key is not
authorization. Use a single application function for the store and all
read, put and eviction keys. Validate before invoking the proxy.

Proposed encoding: `v2:<tenant length>:<tenant>:<id length>:<id>`
using decimal Java String lengths, exact case and no trimming. Reject
null or blank components. Exclude the title. Test Unicode, same ID in
two tenants, two IDs in one tenant and the pair `("a:b","c")` versus
`("a","b:c")`. Use new `titles-v2` and `summaries-v2` names. Preseed a
legacy entry and prove cold refill from the correct store, no fallback
or mutation of the old namespace. Document draining old writers and
invalidating stale caches before rollback, not automatic key migration.

| Through each adapter | Assertions at the store and member |
|---|---|
| First lookup, hit, absent then inserted | Check title and derived summary, exact load deltas, physical keys and values. Do not retain null misses. |
| Rename | One source mutation; put the new title under the read key, evict only that summary. Next title is a hit, summary reloads once. |
| Failed then successful delete | A failure before mutation leaves both views warm. Success removes only the target entries. Verify every neighbor and its load count. Cache work after a write is not atomic; do not replay writes. |
| Wrong key type | Use a separate negative fixture. Verify configured String/String JCache types and rejection of an incompatible key at the appropriate typed boundary. Probe the actual provider operation before pinning an exception. Native IMap must not alias a numeric key to its String spelling; Java generics alone do not validate it. |

Check native storage through member IMaps and JCache through provisioned
raw caches, with no silent manager fallback. Preserve precedence,
self-invocation, missing cache and no-JCache classpath controls.

## B2. Bounded service reads

Compose the [bounded example](../example-spring-boot3/samples/bounded-reads/README.md)
with the encoded key and a borrowed **uncached** client on `book-titles`.
Use the default single application attempt. Pass remaining request time,
not a new budget after queueing. Keep the existing opt-in retry example
separate. No write, eviction or refresh is retried.

| Observation | Required response and evidence |
|---|---|
| Completed value or null | Return the title or absence respectively. No other outcome is a miss. |
| ASYNC, disconnected, completed offline failure | Surface offline and preserve cause; no fallback to another route. |
| ON, provider work still pending at caller expiry | Report timeout, never a later success. Keep its permit until provider completion. A timeout does not confirm cancellation. |
| Full admission limit or queue | Reject promptly, no caller-runs execution or new provider call. Withdraw expired queued tasks before dispatch. |
| Interruption or other failure | Restore interruption and stop, or propagate the original cause. No synthetic empty title. |

Use controlled stages, a fake clock and admission barriers for exact
deadline edges, dispatch counts and slot recovery. Separately run live
uncached lookups after a disconnect event with finite provider limits.
Recover on the original client with a new sentinel. Never require a warm
Near Cache hit to behave like a remote call. Close owned executors, then
prove the borrowed client still works. Retain the late-increment control
in [OperationBudgetCompatibilityTest](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/OperationBudgetCompatibilityTest.java).

## B3. Near Cache during a reader outage

**Example policy:** bypass Near Cache for strict reads and report
observations only for tolerant reads. No numeric SLA was agreed.
Review the observations before closing B or adopting a cached route.
If a numeric limit is required, agree the duration, whether it starts at
write acknowledgement or reconnect, and how to count offline time and
unavailable reads. No number follows from a TTL, caller deadline or CI
watchdog. Bypass avoids local stale hits, not all consistency risks.

1. Run one continuous loopback member with a unique cluster, dynamic
   ports and discovery off. Connect a direct writer without Near Cache.
   Connect a separate reader through a test-only loopback relay with
   single-member routing and no alternative addresses. Keep the fixture
   in test sources. First prove on each provider that closing existing
   relay connections and blocking new ones prevents direct reconnect
   through the advertised member address. Require evidence of a new
   relay connection when reopening. If routing bypasses the relay, stop
   and review the fixture; a member restart is not a substitute.
2. Seed two target keys and an untouched tenant neighbor **before**
   subscribing the reader. Use the same `book-titles` IMap on both
   clients, invalidation enabled, no TTL, idle expiry, loader or eviction
   pressure. Verify effective configuration. Prove a hit delta per warm
   key and absent Near Cache statistics on the writer, following the
   [existing control](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/Boot3DeclarativeNearCacheIntegrationTest.java).
3. Register lifecycle listeners before closing the relay. Wait for
   `CLIENT_DISCONNECTED`, then update one key and remove the other on
   the writer. Record each acknowledgement and read back both keys and
   the neighbor over the direct route. Require the same member identity,
   no reader reconnect during this interval and no writer interruption.
   Log bounded offline probes separately from the uncached B2 tests.
4. Reopen the relay, await `CLIENT_CONNECTED` on the same reader and
   retain the original map proxy. Capture **first** reads before any
   polling. Compare both keys with the direct route until stable
   agreement over consecutive samples or a finite observation cutoff.
   Check the neighbor throughout. No manual clear, re-creation, local
   rewrite, forced expiry or hidden warm-up. Remove listeners and close
   all fixture-owned sockets, threads, clients and member even on failure.
5. Record run ID, versions, routing proof, lifecycle order, monotonic
   offsets from both origins, observed values or failures, hit deltas,
   stale counts per key, first agreement, any later divergence and
   observation end. Report non-convergence as such, never zero delay.
   Repeat with fresh fixtures for each provider. Do not retry a failing
   run until green or require a stale window to exist. Use bounded
   barriers, not sleeps or exact wall times on shared runners.

**Interpretation:** fail on broken isolation, an incorrect control,
unexpected tenant data, leaked resources or incomplete evidence. If
staleness persists, report it and require review before closing B;
never certify the cached route on missing evidence. If an agreed budget
is exceeded, demonstrate and recommend the uncached route for that use
case. Do not switch a shared client at runtime or silently fail over.
A passing experiment is not a general consistency or latency guarantee.

## Packaged acceptance

Put shared application code in the already compiled sample Java roots.
Keep relay and scenario helpers test-only, available to the Boot 3
runner and packaged tests without adding test dependencies to consumers
of the library. One new `PredictableCacheReadsCompatibilityTest` in
[consumer tests](../gradle/consumer-tests/java) should require:

| Proposed test | Evidence per staged cell |
|---|---|
| `nativeTenantLifecycle()` | B1 through the starter-selected native manager and physical IMaps |
| `jcacheTenantLifecycle()` | B1 through the starter-selected JCache adapter and typed caches |
| `boundedTenantReadOutcomes()` | B2 value, miss, controlled offline, timeout, overload and successful reuse |
| `nearCacheReaderReconnect()` | B3 isolated reader, independent control, update and deletion observations |

Register the exact class and names with `verifiedSuites` in
[consumer-compatibility.gradle](../gradle/consumer-compatibility.gradle).
Require one `PREDICTABLE_READS_RUN=` marker matching the current
invocation, the correct suite and fresh XML. Include the B3 observations
in the retained report. Negative checks must reject missing, duplicate,
skipped, failed, wrong-class and mixed-run evidence. Preserve the existing
annotation, budget, Near Cache and recovery checks.

| Boot | 5.5.0 | 5.6.0 | 5.7.0 | Total |
|---|---:|---:|---:|---:|
| 2.7.18 | 45 | 45 | 45 | 135 |
| 3.5.7 | 53 | 53 | 53 | 159 |
| 4.0.0 | 42 | 42 | 42 | 126 |
| Total | 140 | 140 | 140 | 420 |

These are targets: 384 existing tests plus four per cell. Verify full
test classpaths and matching Hazelcast Spring artifacts; retain the
[5.6.0 exception](compatibility-matrix.md#hazelcast-version-policy)
only where applicable. Keep the 29 Maven variants on 5.7.0 separate.

## Implementation and review order

1. Confirm the freshness decision. Start with the small isolation
   feasibility check, then failing key and outcome controls. Do not
   change the release version, source or test configuration during
   planning. At implementation set `0.49.0-SNAPSHOT` and update
   [unreleased notes](unreleased.md).
2. Build B1 and B2 with focused tests. Add the B3 fixture, runner and
   staged checks. Document exact commands, expected output, migration
   and when to bypass caching in the sample guides, README, compatibility
   matrix and upgrade guide. Keep the existing scalar and retry examples.
3. Proposed Java 17 checks after implementation (new tasks and tests
   below are deliverables, not available on the base):

```bash
./gradlew :toolkit-spring-boot3:test --rerun --no-build-cache \
  --tests '*SpringCacheAnnotation*' --tests '*TenantCatalog*' \
  --tests '*BoundedBookReadTest' --tests '*OperationBudgetIntegrationTest' \
  --tests '*DeclarativeNearCacheIntegrationTest' --tests '*NearCacheReconnectIntegrationTest'
./gradlew :toolkit-spring-boot3:runCacheCatalog -PcatalogMode=native
./gradlew :toolkit-spring-boot3:runCacheCatalog -PcatalogMode=jcache
./gradlew :toolkit-spring-boot3:runCacheCatalog -PcatalogMode=outage
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
git diff --check
```

Archive reports before cleaning. Follow the [staging loop](plan-0.40.0.md#4-verification-and-stop-conditions)
with `0.49.0-SNAPSHOT`, fresh output directories and one frozen manifest.
Verify all nine cells, origins, Maven applications, 28 unchanged
[pinned inputs](../experiments/upgrade/examples.json), unchanged production
classes in the ten JARs and no sample leakage. Review API and metadata
findings against 0.48 and the existing published pins. Report failures,
blocks and skips separately.

Before merge require automatic Compatibility and Integration Tests
(`all-tests`) on the same PR head, both Docker proofs, four tracing
reports, 22 JMH smoke cases, upgrade checks, AOT and native comparison.
No duplicate dispatch. Review B1-B3 outcomes, remaining risks and the
freshness decision in the roadmap before moving to C. No release action.

## Delegation

Planning used two read-only reviews of the base: `gpt-6.2-sol` medium
for annotation contracts and tests, and `gpt-6.3-astra` high for outage
isolation and freshness. The coordinator checked the prior artifacts,
bounded reader and gates. Token usage unknown.

For implementation assign one worker the tenant sample and one the
isolated relay fixture, with disjoint test files. The coordinator owns
the common key contract, bounded service integration, runner, Gradle,
staged suite, docs and verification. Have an independent reviewer check
isolation, concurrency and negative cases before handoff. Assign a
read-only [GitHub monitor](multi-agent-plan.md#github-monitor) only
when PR work is requested.

## Implementation evidence

The [runner and interpretation guide](../example-spring-boot3/samples/cache-catalog/README.md)
and [migration notes](upgrade-guide.md#0490-tenant-catalog-and-reader-outage)
describe the implemented example. The fixtures are compiled only into
test classpaths. No production settings, caches or retries were added.

- B1: proxy controls reproduced tenant-only, ID-only and default-key
  aliasing or stale reads. The deliberately naive delimiter key collided
  on `a:b:c`. Both real adapters now exercise the same encoded key.
  Raw JCache rejected an Integer put with ClassCastException; native
  IMap retained distinct Integer and String entries.
- B2: the failing control returned Missing instead of Offline. Both
  reconnect modes now exercise a real blocked reader. ASYNC surfaced
  Offline and ON exhausted the caller deadline. A full submission queue
  returned Busy. The same borrowed client read the updated sentinel.
- B3: explicit seeds and Discovery SPI conflicted in the initial setup.
  The relay uses only a fixed translation from the advertised member to
  the loopback gate. The first isolated 5.7 run failed its provisional
  convergence assertion: 134 stale observations per target including
  the offline probe. This was not a lost write or an empty replacement
  cluster. The independent direct route saw the new title and absence.

Independent review found that an early convergence assertion skipped
final continuity checks and that offline probes contaminated reconnect
counts. The final procedure completes all direct checks, excludes
offline samples from the reconnect counts, distinguishes unavailable
responses and retains the terminal observation under the invocation ID.
A missing or invalid observation fails qualification. Non-convergence
is recorded separately from execution success and requires review.

### Local stage

The full Java 17 build succeeded. Fresh module and example reports
contained 1,112 passing tests without skips, including 90 HTTP cases
and ten tracing cases. The count includes the forced Docker test
and 128 explicitly rerun runtime, metrics and common tests once.
The HTTP and meter contract verifiers passed on all three starters.

The 350-file stage manifest SHA-256 is
`51201b506896f71914dac53742a20d3d1337add7b31eef6e4ee1e890058f1317`.
The class entries in all ten production JARs matched the saved 0.48
artifacts byte for byte. All 28 pinned example inputs were unchanged.
These results refer to the working tree above the base commit.

All three documented run modes exited successfully on Java 17.
The nine Gradle cells passed 420 tests without skips. The four named
cases and their invocation markers matched the same stage in each cell.
The Boot 3 / 5.7.0 verifier rejected 18 report mutations, including
missing, duplicate, stale and incomplete records, a failed direct route
and impossible counts. Maven's 29 variants passed all 135 launches
(41 / 53 / 41) on 5.7.0. API and metadata fixtures passed; findings
against the published pins matched the 0.48 reports byte for byte.

Stale pairs / total post-reconnect pairs in the final retained runs:

| Boot | Hazelcast 5.5.0 | Hazelcast 5.6.0 | Hazelcast 5.7.0 |
|---|---:|---:|---:|
| 2.7.18 | 136 / 136 | 125 / 125 | 129 / 129 |
| 3.5.7 | 137 / 137 | 124 / 124 | 139 / 139 |
| 4.0.0 | 138 / 138 | 123 / 123 | 125 / 125 |

Each pair sampled one updated key and one deleted key. Neither read
was unavailable in these pairs. Sample counts depend on scheduling;
they are observations, not future assertions or latency targets.

**Freshness decision remains open.** On the tested standalone member,
with invalidation enabled and no TTL or idle expiry, both cached keys
remained stale during the 15-second observation window on all nine
combinations. The uncached writer checked the revised title, the removed
key and the untouched tenant after acknowledgement, at reconnect and
at observation end. This is not a measurement of eventual repair time
or a claim about all deployments. Do not close B or move to C without
reviewing the finding. No hosted CI or publishing action is implied.

Implementation used two independent `gpt-6.2-sol` medium workers
for B1 and B3, a coordinator for B2, shared contracts, build, runner,
evidence and docs, and a `gpt-6.3-astra` high reviewer. The reviewer
also requested tests for full permit recovery and invalid direct
results; these are covered by the focused suite.

## Merge and Stage B review

[PR #54](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/54)
merged without publication as `505d69fb2d6f5b9d9e489f1d23953b66fb4ddc34`.
Its tree matched tested head `7ad01fb3d4cdcd890ffd975fa53e07faa5de9a9b`.
All 32 checks passed on the first attempt. The
[Compatibility run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52770127774)
verified 420 tests across nine cells, 22 JMH smoke cases, Boot 4 AOT
and [native comparison](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52770127774/job/163336758955).
The baseline and [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52770127772)
provided separate Docker evidence. The four tracing reports contained
40 passing tests on that head.

All nine hosted observations reported `NOT_CONVERGED`: in each cell,
149 of 149 post-reconnect pairs still returned both stale values.
No reads in those pairs were unavailable. Isolation and direct reads
were verified. B2 exercised a bounded reader in a separate fixture;
B3 used synchronous reads by the writer as its direct control. Neither
proves that a distinct bounded reader stays correct during that outage.
Continue [Stage B in 0.50.0](plan-0.50.0.md); do not infer a repair
deadline, a provider defect or permission to start C from green CI.
