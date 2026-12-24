# C2 decision: two named Hazelcast clients

**No-go for public multi-cluster support in 0.20.0.** Keep one instance
per starter context. Two independent data paths work with explicit test
wiring, but the stock starter cannot select them reliably and the stock
Near Cache binder loses one client's signals. Passing characterization
tests reproduce those failures; they do not qualify the topology.

## Scope and controls

[Plan](plan-0.20.0.md), baseline `dea38e9`, development version
`0.20.0-SNAPSHOT`. Java 17, Spring Boot 3.5.7, Hibernate 6.6.33.Final,
resolved `hazelcast` and `hazelcast-spring` 5.7.0. See the
[Boot 3 tests](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3) named `Boot3MultiCluster*Test`.
No production code, configuration key, annotation, metric schema or
published dependency changed.

- **Stock selection (SelectionTest, blocked).** With no supplied bean the
  configured member starts. With one supplied instance the starter backs
  off and the registrar uses it. Two beans named `orders` and `catalog`
  fail at `hzListenersAutoRegistrar` with `NoUniqueBeanDefinitionException`.
  Renaming either to `hazelcastInstance` instead allows startup and selects
  that bean by injection point name. Reversing registration does not fix it.
- **Adapted selection (OperationsTest, passed).** `MultiClusterFixture`
  registers named clients, managers, registrars and diagnostics in one
  context. The two independent loopback members use ephemeral ports.
  Verify UUIDs, addresses, effective cluster names, retry backoffs, Near
  Cache filters and shared-before-local client customization. Both defaults
  deliver only their own topic token in either registration order.
  Reject invalid IDs, defaults, normalized name collisions and unbound
  listeners before opening owned clients.
- **Data and events (IsolationTest, passed).** Explicit injection, a
  `CachingConfigurer` default and named `@Cacheable` selection route
  identical keys in `shared-map` and `shared-cache` to different values.
  Member-side reads verify updates and eviction leave the peer intact.
  Verify manager identity via `HazelcastCacheManager.getHazelcastInstance()`;
  JCache `unwrap(HazelcastCacheManager.class)` threw `IllegalArgumentException`.
  Map and ordinary topic listeners, including a JDK proxy, receive their
  own tokens once within bounded observation windows.
- **Hibernate (HibernateTest, passed for one unit).** Full Boot discovery
  excludes `HazelcastToolkitAutoConfiguration` because its registrar does
  not back off. The test disables unrelated Spring Data repository scanning
  and pins the data source to a PostgreSQL 16 Testcontainer. Exactly two
  client, registrar, JCache and Spring manager beans of each type remain.
  An unqualified JCache provider fails. A qualified adapter rejects conflicting
  manager settings and delegates to the existing extended L2 customizer.
  Verify the persistence unit's manager identity, a positive hit delta in
  a fresh session and no corresponding region on catalog. This does not
  establish minimal JCache routing or two simultaneous persistence units.
- **Diagnostics and recovery (OperationsTest, ResilienceTest, passed).**
  Each registrar and diagnostic reader receives a restricted bean-factory
  view of selected objects, not a second application context. Stock global
  discovery would not provide that boundary. Vary listener and provider
  counts; reading summaries leaves distributed object inventories unchanged.
  Test-only readiness requires both clients. Stop each member in turn:
  the original client stays alive but DOWN, the peer stays UP and handles
  fresh reads, writes and events. An offline write fails without appearing
  on the peer. On same-address restart verify UUID, first warmed-proxy read
  against new data, map and topic delivery and readiness. Closing during
  retry prevents a later reconnect.
- **Ownership (OwnershipTest, passed).** Fail during second client creation
  and after registration. Verify client inventories, owned manager closure,
  listener removal with a live control, meter cleanup and double close.
  A borrowed client survives with a borrowed or owned manager. Reject a
  manager belonging to the other client. The caller closes its own resources.
  A delayed member start deliberately ignores interruption and returns
  after fixture closure. It must shut down instead of joining the closed
  fixture, and the live member inventory must return to baseline.
- **Shared metrics (OperationsTest, blocked).** The first assertion expected
  16 series (eight per client) and found **eight**. With both binders on
  one `SimpleMeterRegistry`, `kind=imap,cache=shared-map` identifies both
  sources. Catalog's local hits increase while the registered counter stays
  flat; orders hits move it. The regression test explicitly expects eight
  series and verifies the lost delta, not just a successful bind.
  Churning excluded names does not grow the
  inventory. No synthetic meters or second registry. Independent deltas
  and stable per-client series across two reconnects remain unqualified.

## Conditions to reopen

1. Design explicit selection, scoped discovery and backoff for starter
   collaborators. Validate resource ownership and fail on ambiguous bindings
   without relying on names, a global primary bean or registration order.
2. Specify a bounded logical metric alias and backward compatibility for
   existing single-client series. Test both binder orders, independent
   removal, asymmetric hits and 16 stable series across two reconnects.
3. Require an explicit manager per persistence unit for any dual-L2 design.
   Review public configuration, migration, readiness and destruction order
   separately. Repeat with staged multi-client consumers before changing
   the [support matrix](compatibility-matrix.md).

## Local verification

On Java 17 with Docker, run the full suite once and repeat the focused
suite twice. Count the first C2 run inside the full suite, not in addition
to it.

```bash
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew clean stageCompatibility test --continue
./gradlew :toolkit-spring-boot3:test --tests '*Boot3MultiCluster*' --rerun
```

| Local check | Passed | Failed | Skipped | Blocked tests |
|---|---:|---:|---:|---:|
| Full build, including Boot 2 / 3 / 4 (81 / 136 / 92) | 419 | 0 | 0 | 0 |
| C2, per run (three runs) | 22 | 0 | 0 | 0 |
| Staged consumers, Boot 2 / 3 / 4 (13 / 21 / 12 per Hazelcast version) | 138 | 0 | 0 | 0 |

Use the [staged grid commands](plan-0.19.0.md#execution-and-release-boundary)
with this same snapshot on 5.7.0, 5.6.0 and 5.5.0. The ten-artifact
snapshot manifest hash was unchanged across all nine combinations. These are
single-instance controls, not evidence for multiple clients. Apply the
Spring object extraction exclusion only on 5.6.0. Compatibility CI and
manual integration `all-tests` remain PR checks.
