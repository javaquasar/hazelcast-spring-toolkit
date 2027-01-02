# Tenant catalog and reader outage

Run these Java 17 examples from the repository root with the wrapper
(use `gradlew.bat` on Windows). Each starts and closes its own loopback
cluster, clients and Spring contexts as needed. The task runs on the
Boot 3 test classpath, not in a published toolkit JAR.

```bash
./gradlew :toolkit-spring-boot3:runCacheCatalog -PcatalogMode=native
./gradlew :toolkit-spring-boot3:runCacheCatalog -PcatalogMode=jcache
./gradlew :toolkit-spring-boot3:runCacheCatalog -PcatalogMode=outage
./gradlew :toolkit-spring-boot3:runCacheCatalog -PcatalogMode=freshness
```

## Rename one tenant's book

Both Spring modes print a verified catalog result. Tenant `acme` reads
book `42`, renames it from `Original` to `Revised` and deletes it.
Tenant `beta` still reads `Other tenant` for `42`. An independent store
counts loads and mutations. Member-side assertions check every entry.

Use [TenantCatalogRequests](../cache-annotations/java/sample/catalog/TenantCatalogRequests.java)
at an authorized request boundary. Pass the tenant from trusted context;
encoding an ID is not a permission check. The [key](../cache-annotations/java/sample/catalog/TenantKey.java)
stores exact case and spaces with decimal UTF-16 component lengths:
`("a:b", "c")` becomes `v2:3:a:b:1:c`, distinct from `v2:1:a:3:b:c`.
Reject null or blank components. Do not mix byte and Java String lengths
in another language.

The boundary calls a [Spring proxy](../cache-annotations/java/sample/catalog/TenantCatalog.java)
with the encoded key as its first argument. Rename puts only the title
and evicts the derived summary. Delete evicts both views after success.
A failure before mutation preserves both entries. A cache operation
after a successful store write cannot roll that write back. Do not
retry the whole command. This fixture is sequential, not a transaction
or a solution for concurrent writers or in-flight loads.

- Native Spring Cache uses IMaps. Numeric `42` and String `"42"` are
  different keys. Java generics alone do not reject the wrong type.
- JCache uses two pre-provisioned String/String caches. The negative
  test attempts a raw Integer put and expects rejection. Validate the
  configured types, not only a Java cast.
- Do not silently change the [scalar recipe](../cache-annotations/README.md).
  Provision `titles-v2` and `summaries-v2` separately. Drain old writers,
  switch readers and writers together and refill from tenant-scoped
  source data. Never fall back to a legacy scalar hit. Before rollback,
  drain new writers, invalidate obsolete views and verify that the
  previous application can represent the data without crossing tenants.

## Interpret the outage

The outage task runs two separate exercises using the same key format.
Neither changes the Spring cache adapters above.

1. [Bounded reads](java/sample/outage/BoundedTenantScenario.java) use
   a client without Near Cache. The [service](java/sample/books/TenantRead.java)
   passes the remaining duration to a [single attempt](../bounded-reads/README.md).
   A completed null gives `Missing`; a saturated executor gives `Busy`.
   With this fixture's settings the disconnected ASYNC client returns
   `Offline`, while ON exhausts its caller deadline (`Expired`). A late
   provider reply is not a new success or permission to replay a write.
   After reconnect the original client reads `Recovered`. Interrupts
   and unrelated errors propagate.
2. [Near Cache](java/sample/outage/NearCacheScenario.java) uses one
   continuously running member and three clients on the **same** IMap
   `book-titles`. A test-only [relay](java/sample/outage/LoopbackRelay.java)
   disconnects only the cached reader. The writer changes one
   title and deletes another. A cold read must fail offline, new relay
   connections must be rejected while blocked, and reconnect must use
   a new relay connection. A separate uncached client checks both mutations and
   the untouched tenant before, during and after recovery.

Read `B3_NEAR_CACHE` lines grouped by run ID. `offline` samples are
separate from `first` and `poll` after the connection event. Nanosecond
offsets use a monotonic clock relative to each acknowledgement and
reconnect. `n/a` is not zero. A local hit can return stale data even
after reconnect: invalidation can be missed during disconnection even
when enabled. No entry is cleared manually and no TTL is imposed.

| Result | Interpretation |
|---|---|
| `CONVERGED` | Three consecutive pairs matched the direct route. This run does not establish a freshness guarantee. |
| `NOT_CONVERGED` | The observation window ended without three matching pairs. Check stale and unavailable counts separately. Do not rely on this route for strict reads. |

The 15-second window is a test cutoff, **not** a promised delay or a
limit on how long entries can remain stale. An experiment can complete
successfully with `NOT_CONVERGED`: that result requires review, not
certification. Failed isolation, missing evidence or a wrong direct
result fails the check. For reads that must reflect these writes, choose
an uncached route up front and surface its failures. Never silently
switch to cached data or infer consistency from readiness. A direct
read avoids local stale hits; it does not add transactional guarantees.

## Choose a read route

The `freshness` mode runs two IMap scenarios. They assume an authorized
tenant, a single live member, acknowledged writes and no competing writes.

| Requirement | Route | Cost and failure policy |
|---|---|---|
| An old title or a deleted book is unacceptable | Use the uncached client from the first request, including during rollback. Check that neither an exact nor a wildcard Near Cache rule selects `book-titles` after all client customizers run. | Budget a remote read every time. Surface `Offline`, `Busy` or `Expired`; never treat them as absence or retry on the cached client. |
| Old results are acceptable while local entries age | Keep invalidation on and evaluate a positive [local TTL](../../../README.md#declarative-client-near-cache). It starts at local insertion, not at a write or reconnect. | Expect more refills, including bursts. Measure remote load and tail latency. Max idle alone does not age out hot reads. |
| Both policies on the same map | Wire distinct clients explicitly and keep their ownership separate. | Extra connections and lifecycle work. The sample does not enable automatic routing or starter-managed multi-client support. |

[StrictReadScenario](java/sample/outage/StrictReadScenario.java) checks
the member, writer and bounded service against the same keys while the
warmed client is cut off, immediately after reconnect and after a second
outage with a reinsert. Read `STRICT_SAMPLE` in order: `Missing` is a
completed null only. An independent cutoff of the strict client must
give `Offline` despite a warm alternative. Recovery reads a new sentinel
on the original proxy. Neither a readiness signal nor one fresh key
authorizes switching back.

### Check the expiry evidence

[LocalExpiryScenario](java/sample/outage/LocalExpiryScenario.java)
uses the toolkit client factory with a per-map rule. It first checks
connected invalidation and a hot key with no writes. It then
repeats the outage pair on fresh fixtures with local TTL off and on
(five seconds **for the test**). Member TTL, idle expiry, loader,
eviction pressure, batching and periodic reconciliation are off. Group
`EXPIRY_SAMPLE` by case and run. Times are monotonic within a fixture.
Compare fill, write acknowledgements, disconnect, reconnect and the first
refetch of each key. Do not end the seven-second observation early after
three matches or count offline reads as misses after reconnect.
Without local TTL, neither stale hits nor spontaneous convergence is
required. The separate 15-second reconnect observation is not the
seven-second expiry window.

In the TTL cases the original copies must still hit on the first read.
An expiration counter alone is insufficient: each key must refetch the
expected result, including absence for the deleted key, with no competing
eviction or unexplained invalidation. Both background and on-read heap
expiry count an invalidation request on the tested versions. On-read
expiry can refetch without incrementing misses. An early refresh, missing
attribution or subsequent divergence blocks the TTL claim. Do not turn
this workload's timing into an application deadline.

For both connected cases, check the ordered relay and lifecycle evidence
from warm-up through the final direct reads. A second TCP opening only
shows that another connection was accepted. It does not show that the
original reader connection closed or was replaced. The original relay
pair must remain active throughout, with any extra pair accounted for
and no conflicting reader or writer lifecycle events. Unchanged active
counts or UUIDs alone do not prove continuity. If the original pair is
lost, replaced or cannot be identified, or the evidence cannot establish
an end checkpoint before intentional shutdown, the connected case does
not pass. In the outage cases, look for closure of the original pair,
rejected retries and an offline cold read while blocked, then a different
pair on recovery. That recovery does not count as continuous connection.

## Investigate reconciliation separately

Run the optional Java 17 experiment once per version (`5.5.0`, `5.6.0`,
`5.7.0`). It is outside `build` and staged tests.

```bash
./gradlew :toolkit-spring-boot3:runReconciliationExperiment -PreconciliationHazelcastVersion=5.7.0
```

The [runner](test/sample/outage/ReconciliationExperiment.java) checks
the provider JAR and probes negative property values before running
four independent loopback clusters concurrently. Record stdout and
stderr. Expect two deliberate negative probes (`REJECTED`); the
provider may log a listener error for each before the trials begin.
Group `RECONCILIATION` by trial and run ID. All readers have
zero TTL and idle expiry. Requested interval in seconds / tolerated
misses: `60/10`, `60/0`, `30/0` and `0/0` (periodic scan disabled).
Every trial polls for 130 seconds after reconnect, even on agreement;
the process watchdog is five minutes. Parsing a property and starting
a handler do not prove a scan ran or repaired either key. See the
[experiment results](../../../docs/plan-0.50.0.md#provider-experiment).
These settings are not production advice.
