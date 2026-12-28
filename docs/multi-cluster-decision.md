# C2 decision: two named Hazelcast clients

## 0.35.0 experiment

The [implementation plan](plan-0.35.0.md) reopens C2 for Java 17,
Boot 3.5.7 and Hazelcast / Hazelcast Spring 5.7.0 in one JVM.
**Experimental only.** Single-instance mode is still the default. Do
not use this setting on Boot 2 or 4. No automatic failover, replication,
dynamic enrollment, native image or dual Hibernate L2 is implied.

The application creates two singleton Hazelcast clients and configures
their networks, retry policies, serialization and Near Caches. Point them
at different clusters. The toolkit rejects duplicate local client UUIDs,
including two proxies for the same client. Two different UUIDs do not
prove that the clients target different clusters. The integration tests
also check member UUIDs and read distinct sentinels on the members;
verify your deployment's routing separately. Treat each bean name as a
canonical local name, not a Spring alias. Remove single-instance
properties and toolkit auto-configuration exclusions, then set:

```properties
hazelcast.toolkit.multi-client.enabled=true
# Optional, with Micrometer core and a Near Cache on both clients:
hazelcast.toolkit.metrics.enabled=true
hazelcast.toolkit.metrics.near-cache-include[0]=shared-map
```

In the application configuration, given clients named `ordersHz` and
`catalogHz` and an annotated listener named `catalogListener`:

```java
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings.Binding;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ClientRoutes {
    @Bean
    MultiClientBindings bindings() {
        return new MultiClientBindings("orders", List.of(
                new Binding("orders", "ordersHz", null, List.of()),
                new Binding("catalog", "catalogHz", null, List.of("catalogListener"))));
    }
}
```

Inject `HazelcastClientRegistry` from the same package and call
`client("catalog").getMap("shared-map")` on it, or use Spring qualifiers.
The default ID routes unassigned annotated listeners only. Keep listener
beans singleton, unique and discoverable at startup. IDs must match
`[a-z][a-z0-9-]{0,31}`. Supplying the definition without opting in is
an error. Neither a primary client nor a bean named `hazelcastInstance`
selects the default. No extra connection or global client alias is created.

For JCache, replace **both** nulls with distinct manager bean names.
Create each with `HazelcastJCacheManagerFactory.create(client, Mode.CLIENT)`
using its qualified client; the application owns both managers. No Spring
adapter is required. For Spring Cache also supply two named
`JCacheCacheManager` wrappers, one per manager, and a `CachingConfigurer`
selecting the application default. Use e.g.
`@Cacheable(cacheNames = "shared-cache", cacheManager = "catalogCache")`
for the other route. See [the executable example](../experiments/maven-consumer/paired/PairCache.java).
Do not set toolkit Spring Cache mode, Hibernate L2, single-instance
health or diagnostic endpoints. No new HTTP endpoint is registered.

`status(id)` and `diagnostics(id)` are passive. `ready()` requires both
routes UP and is independent of liveness. `detach(id)` stops toolkit
listeners, monitoring and [meters](micrometer-compatibility.md#two-client-meters)
for that route until a new context starts. It does not revoke references
already obtained by application code, including Spring Cache wrappers.
`close()` detaches both. The toolkit never shuts down supplied clients
or managers; configure Spring destroy methods according to who owns them.
To revert, remove the definition and switch together, retain one client
and restore single-client settings.

### Local evidence for 0.35.0

The [Maven verifier](../experiments/maven-consumer/verify.py) ran the
Boot 3 profile on the clean local 0.35.0-SNAPSHOT stage, manifest SHA-256
`34d8b8163b17e69a168e8c42a53d7c92f9151a1902f1948bceac882fef136de5`.
The working tree was based on `45a1dae`, not a reviewed release SHA.
Ten Boot 3 builds produced 52 expected outcomes. The original 41 are
controls. Six more reproduced the [legacy selection table](#0340-baseline)
with the switch off. Two rejected a duplicate client in opt-in mode.
Each of the remaining three ran in a separate JVM:

| Classpath | Data and routing | Restarts | Near Cache |
|---|---|---|---|
| No JCache API | IMap and annotated map/topic listeners | Both members in turn | 16 / 8 / 0 |
| JCache API, no adapter | Same plus two borrowed raw managers | Not exercised | 16 / 8 / 0 |
| JCache API and Spring adapter | Same plus default and named Spring cache routes | Not exercised | 16 / 8 / 0 |

The last column counts IDs at startup, after orders detach and after
close. Each run checked one matching map and topic delivery per side,
and measured hits from 1 to 4 on orders and 1 to 8 on catalog with
zero movement on the idle peer. The API-free test repeated the delta
checks after each outage. The minimal Maven applications explicitly
bind the discovered binder; the Boot 3 integration suite also exercises
automatic binding through Actuator. Inspect `build/maven-consumer/boot3.json`
for graph, stage, run and per-mode evidence. [Reviewed-head CI](upgrade-guide.md#ci-confirmation-for-0350)
confirmed the narrow experiment. Retain the single-instance support
matrix. External, concurrent same-ID
meter replacement is [not covered](micrometer-compatibility.md#two-client-meters).

On Java 17 the focused outage and ownership tests passed three times
on the final implementation, including two full Boot 3 module runs.
All 52 `Boot3MultiCluster*` tests passed together (22 historical
controls, 30 new tests). The first full Boot 3 run failed only the
exact imports list: its expectation still contained ten configurations.
After including the new eleventh entry, 206/206 passed. An earlier
adapter test used a filtering class loader that could not proxy a
package-private CGLIB target. The positive adapter test now uses the
application loader and excludes only unrelated DataSource setup.

## 0.20.0 decision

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

## 0.34.0 baseline

**Reopen for design, not for general support.** On
[main after PR #39](upgrade-guide.md#ci-confirmation-for-0340) the
six Boot 3 suites passed again: selection 6, operations 6, isolation 2,
ownership 5, resilience 2 and Hibernate 1. No failures, errors or skips.
The selection and lost-hit assertions still **expect** the old defects.
This was one planning run, not the three candidate runs required below.

```bash
./gradlew :toolkit-spring-boot3:dependencies --configuration testRuntimeClasspath \
  :toolkit-spring-boot3:test --tests '*Boot3MultiCluster*' --rerun --offline --no-build-cache
```

The test graph resolved Boot 3.5.7, Hazelcast and Hazelcast Spring
5.7.0, Hibernate 6.6.33.Final and Micrometer core 1.12.13.
The [selection test](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/Boot3MultiClusterSelectionTest.java)
imports just the main toolkit configuration and uses mocks for the pair.
To distinguish that result from ordinary starter discovery, the coordinator
also ran six disposable consumer JVMs on the clean
[local 0.34 stage](upgrade-guide.md#0340-local-review), **not** the CI ZIP.

Use the [Maven fixture](../experiments/maven-consumer/pom.xml) on Java 17,
`boot3,with-micrometer` plus either `with-jcache` or `without-jcache`.
Verify both graphs against the manifest. Here Micrometer core was 1.15.5.
Start two isolated loopback members with distinct cluster names and
ephemeral ports. Connect one real client per member and verify UUIDs.
Register both clients before normal Boot startup, with inferred destruction
disabled and no auto-configuration exclusions. Leave metrics and cache
mode unset. Inspect the registrar's actual instance in the disposable
test and, where present, the Hazelcast JCache manager's instance.
Close the context before shutting down the clients and members.

| Spring client beans | No JCache API | With JCache API |
|---|---|---|
| `orders`, `catalog` | Ambiguous registrar | Ambiguous registrar |
| Rename orders to `hazelcastInstance` | Registrar selects orders | Registrar and manager select orders |
| `orders`, `catalog` with catalog primary | Registrar selects catalog | Registrar and manager select catalog |

Both ambiguous cases failed at `hzListenersAutoRegistrar` with
`NoUniqueBeanDefinitionException`. Each successful context retained two
clients but only one registrar. The API-free contexts had no JCache
manager. This does not test paired cache routing or qualify a primary
bean as a solution. See the [0.35.0 acceptance gates](plan-0.35.0.md).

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
