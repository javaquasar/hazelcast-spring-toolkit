# Tenant catalog and reader outage

Run these Java 17 examples from the repository root with the wrapper
(use `gradlew.bat` on Windows). Each starts and closes its own loopback
cluster, clients and Spring contexts as needed. The task runs on the
Boot 3 test classpath, not in a published toolkit JAR.

```bash
./gradlew :toolkit-spring-boot3:runCacheCatalog -PcatalogMode=native
./gradlew :toolkit-spring-boot3:runCacheCatalog -PcatalogMode=jcache
./gradlew :toolkit-spring-boot3:runCacheCatalog -PcatalogMode=outage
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
   continuously running member and two clients on the **same** IMap
   `book-titles`. A test-only [relay](java/sample/outage/LoopbackRelay.java)
   disconnects only the cached reader. The direct client changes one
   title and deletes another. A cold read must fail offline, new relay
   connections must be rejected while blocked, and reconnect must use
   a new relay connection. The direct route checks both mutations and
   the untouched tenant before, during and after recovery.

Read `B3_NEAR_CACHE` lines grouped by run ID. `offline` samples are
separate from `first` and `poll` after the connection event. Nanosecond
offsets use a monotonic clock relative to each acknowledgement and
reconnect. `n/a` is not zero. A local hit can return stale data even
after reconnect. No entry is cleared manually and no TTL is imposed.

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
