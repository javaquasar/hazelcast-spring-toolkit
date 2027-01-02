# Hazelcast Toolkit

**Annotation-driven Hazelcast integration for Spring Boot.**
Register Compact serialization types with `@HzCompact`, wire IMap listeners with `@HzIMapListener`, and activate Hibernate second-level cache with one property — all without writing a single line of `ClientConfig` boilerplate.

[![Java 17](https://img.shields.io/badge/Java-17-blue)](https://adoptium.net/)
[![Spring Boot 2/3/4](https://img.shields.io/badge/Spring%20Boot-2%20%2F%203%20%2F%204-6db33f)](https://spring.io/projects/spring-boot)
[![Hazelcast 5.7](https://img.shields.io/badge/Hazelcast-5.7-ff6600)](https://hazelcast.com/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

---

## Why this library?

**hazelcast-toolkit** is a high-level, annotation-driven toolkit that brings modern Hazelcast 5+ best practices to Spring Boot applications.

While Spring Boot provides basic Hazelcast auto-configuration, it is intentionally minimal and focused only on core `HazelcastInstance` and `Cache` integration. hazelcast-toolkit goes significantly further by eliminating boilerplate for the most common real-world use cases.

### Key Differences from Official Spring Boot Hazelcast Support

| Feature                              | Official Spring Boot                          | hazelcast-toolkit                                      | Benefit |
|--------------------------------------|-----------------------------------------------|-------------------------------------------------------|---------|
| **Hazelcast Instance**               | Basic client/server auto-config               | Explicit `client` / `member` / `none` modes with smart client naming and type-safe customizers | Cleaner, more predictable topology |
| **Compact Serialization**            | Not supported                                 | `@HzCompact` + automatic package scanning (zero-config + explicit serializers) | Modern, efficient, cross-language ready |
| **IMap Event Listeners**             | Manual registration                           | `@HzIMapListener` on Spring beans (auto-registered) | Zero-boilerplate event-driven architecture |
| **Hibernate 2nd-Level Cache**        | No dedicated support                          | Full auto-configuration with safe defaults + known issue documentation | Production-ready L2 caching |
| **Configuration Style**              | Properties + XML/YAML files only              | Annotations + properties + type-safe customizers     | Developer-friendly and type-safe |
| **Multi Boot Version Support**       | Single implementation                         | Published starters for Boot 2 / 3 / 4 | Clear release scope |
| **Test Infrastructure**              | None                                          | Optional test-only module with embedded and container clusters | Isolated integration tests |
| **Metrics & Observability**          | Basic                                         | Micrometer near-cache + Hibernate L2 meters, diagnostic controller, and Near-Cache health Actuator endpoint | Production monitoring ready |

**In short:**  
Spring Boot gives you the foundation.  
**hazelcast-toolkit** gives you the complete, production-grade Hazelcast experience with almost zero boilerplate.

---

## Quick Start

Use Java 17 and **one** starter matching your application's Boot line.
The versions below describe the tested JVM combinations. Compatibility
checks use a local snapshot even when the checkout has a final version.

| Spring Boot BOM | Toolkit starter (group `io.github.javaquasar`) |
|---|---|
| 2.7.18 | `hazelcast-toolkit-spring-boot2` |
| 3.5.7 | `hazelcast-toolkit-spring-boot3` |
| 4.0.0 | `hazelcast-toolkit-spring-boot4` |

### First run without a cluster

The [first-start application](experiments/first-start/src/main/java/firststart/FirstStart.java)
runs a local member twice, writes and reads a map entry, then checks that
closing each Spring context stops its member. No external server or
optional Spring Cache integration is needed. The Java customizer restricts
the member to loopback. The matching [application.yml](experiments/first-start/src/main/resources/application.yml)
uses a new cluster name and an OS-assigned port for each run:

```yaml
hazelcast:
  toolkit:
    instance:
      mode: member
    cluster-name: first-start-${random.uuid}
    member:
      network:
        port: 0
        join:
          auto-detection-enabled: false
          multicast-enabled: false
```

From the repository root, run one of these commands for Boot 3. Change
`3` to `2` or `4` for another line. The Gradle test checks the same
application that Maven compiles in a fresh directory.

```bash
./gradlew :example-spring-boot3:minimalTest --rerun
```

For Maven 3.9.11 use Bash, Python 3 and a fresh checkout. The Gradle
wrapper stages the ten unpublished toolkit modules locally; Maven
resolves them from that stage. No signing or deployment is involved.

```bash
set -euo pipefail
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
version="${version%-SNAPSHOT}-SNAPSHOT"
./gradlew stageCompatibility "-PreleaseVersion=$version"
python3 -B experiments/maven-consumer/verify.py --minimal-only --profiles boot3 \
  --repo build/development-repo --manifest build/consumer-manifest.json \
  --digest "$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)" \
  --version "$version" --revision "$(git rev-parse HEAD)"
```

A successful run produces a passing Gradle test or a `boot3: passed`
report under `build/first-start/`. The isolated member configuration is
for this example only. **Client mode remains the default.**

### Add the starter to an application

These Boot 3 snippets assume the Boot 3.5.7 BOM and a `toolkitVersion`
(Gradle) or `toolkit.version` (Maven) available from your repository.
Use the matching BOM and starter above for other lines. For the snapshot
use the local stage. Do not mix in the toolkit's project classes.

```groovy
implementation 'org.springframework.boot:spring-boot-starter'
implementation "io.github.javaquasar:hazelcast-toolkit-spring-boot3:${toolkitVersion}"
```

With Maven, pin Hazelcast explicitly so the Boot BOM does not select an
older version. The [fixture POM](experiments/maven-consumer/pom.xml) does
this through dependency management. Its minimal profile does not add
`hazelcast-spring` or a direct JCache dependency. Boot 3 still brings
`javax.cache:cache-api` transitively at runtime.

```xml
<dependencies>
    <dependency>
        <groupId>io.github.javaquasar</groupId>
        <artifactId>hazelcast-toolkit-spring-boot3</artifactId>
        <version>${toolkit.version}</version>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter</artifactId>
    </dependency>
    <dependency>
        <groupId>com.hazelcast</groupId>
        <artifactId>hazelcast</artifactId>
        <version>5.7.0</version>
    </dependency>
</dependencies>
```

See the [compatibility matrix](docs/compatibility-matrix.md) for
[older Hazelcast versions](docs/compatibility-matrix.md#selecting-an-older-runtime)
and the [upgrade guide](docs/upgrade-guide.md) for 0.17.0, historical
Micrometer requirements and the Boot 2 logging migration.
The [combined 0.55.0 release notes](docs/releases/v0.55.0.md) describe
the candidate upgrade from 0.17.0, including changes to manual diagnostics.
Check the [release registry](docs/release-registry.md) for verified availability.
The [approved 1.x contract](docs/stable-contract.md) defines the supported
operations and exclusions for the [internal 1.0.0 candidate](docs/releases/v1.0.0.md).
Candidate coordinates are not evidence of publication.

### Companion Dependencies in Real Consumer Apps

For a standard Spring Boot application, the starter is the main entry point:

```groovy
implementation 'io.github.javaquasar:hazelcast-toolkit-spring-boot3:<version>'
```

In stricter enterprise builds, that may not be enough on its own. During real
consumer verification against an external application, a few companion
dependencies had to be declared explicitly because the host project used
centralized dependency management, module-level exclusions, and split
configuration across shared modules.

Add these explicitly when your application layout requires them:

- `com.hazelcast:hazelcast`
  Needed when the host application pins or excludes Hazelcast centrally and does
  not already bring the runtime transitively.
- `io.github.javaquasar:hazelcast-toolkit-scan-reflections`
  Needed when you rely on the Reflections-based scanner outside the simple
  starter-only path, for example in shared library modules or tests that create
  scanner-driven configuration directly.
- `io.micrometer:micrometer-core`
  Include this under the Boot BOM for Near Cache or Hibernate L2 metrics
  if your application does not already supply it. On the 0.31.0 development
  line, normal starter discovery can configure L2 without core, but
  `hazelcast.toolkit.metrics.enabled=true` alone cannot create a binder.
  See the [0.30.0 L2 workaround](docs/upgrade-guide.md#hibernate-l2-without-micrometer).
- `com.hazelcast:hazelcast-hibernate53:2.2.1`
  Needed for native Hibernate L2 modes such as `HAZELCAST_LOCAL` or
  `HAZELCAST`. Native Hibernate 7 region factories are not qualified.
- `com.hazelcast:hazelcast-spring`
  Needed only when `hazelcast.toolkit.spring-cache.mode=native` is used. The
  toolkit starters do not expose it transitively for default `jcache` users.
- `org.springframework:spring-context-support`
  Provides the Spring JCache adapter. From 0.34.0-SNAPSHOT, omitting it
  skips only that adapter, not the underlying Hazelcast JCache manager.
- `javax.cache:cache-api`
  Keep this when using a JCache provider or extended JCACHE wiring. From the
  0.32.0 development milestone, starter discovery for client startup or
  native Spring Cache does not require the API. Boot 3 still brings it
  at runtime by default. See [optional JCache](docs/upgrade-guide.md#optional-jcache)
  for the earlier workaround and the limits of this change.

Practical rule:

- start with the Boot starter only
- if your application uses custom dependency management, excludes transitive
  libraries, or moves Hazelcast setup into shared modules, add the companion
  dependencies above explicitly instead of assuming the starter is a single-jar
  distribution

### Connect to an existing cluster

In your application, replace the demo configuration with the following
client configuration. Start a member of cluster `dev` on `127.0.0.1:5701`
first, or supply your cluster name and addresses. Do not copy the demo's
member-only assertions or loopback customizer into your client.

```yaml
hazelcast:
  toolkit:
    cluster-name: dev
    network:
      seed-members:
        - 127.0.0.1:5701
```

### Troubleshoot first startup

| Symptom | Ignored key | Use instead |
|---|---|---|
| A client starts instead of a member | `hazelcast.toolkit.instance-mode` | `hazelcast.toolkit.instance.mode` |
| Shared addresses do not take effect | `hazelcast.toolkit.network.cluster-members` | `hazelcast.toolkit.network.seed-members` |
| A client ignores its address list | `hazelcast.client.network.seed-members` | `hazelcast.client.network.cluster-members` or the shared list above |

Since the 0.44 development milestone, the starter warns about these
specific spellings before creating its own instance. It never uses the
misspelled values. A nonempty shared list takes precedence over the
client-only list. See [startup diagnostics](docs/upgrade-guide.md#0440-first-startup)
for scope, exceptions and migration notes.

### Hazelcast Instance Mode

The toolkit is client-first by default. A Spring Boot application connects to an
external Hazelcast cluster unless another mode is explicitly selected.

| Mode | Behavior |
|---|---|
| `client` | Default. Creates a Hazelcast client using shared connection settings plus client-specific options and applies `HazelcastClientConfigCustomizer` beans. |
| `member` | Creates an embedded Hazelcast member using the same shared connection settings plus member-specific options and applies `HazelcastMemberConfigCustomizer` beans. |
| `none` | Does not create a `HazelcastInstance`; the application must provide one. |

Member mode is intended for legacy or advanced deployments where the Spring Boot
application must join the Hazelcast cluster as a member. Ordinary horizontally
scaled microservices should usually stay in client mode.

For production guidance, Kubernetes warnings, TLS notes, and client/member/mixed
examples, see [docs/production-member-mode.md](docs/production-member-mode.md).

From 0.48.0-SNAPSHOT the default Spring member factory always creates
a fresh member. Give independent contexts different instance names within
one JVM. To share an existing member intentionally, supply a
[borrowed bean](docs/production-member-mode.md#member-ownership).

Minimal member-mode configuration:

```yaml
hazelcast:
  toolkit:
    cluster-name: dev
    network:
      seed-members:
        - 127.0.0.1:5701
    instance:
      mode: member
    member:
      instance-name: my-service-member
      lite-member: false
      network:
        port: 5701
        port-auto-increment: true
        join:
          auto-detection-enabled: false
          multicast-enabled: false
```

With shared `cluster-name`, `network.seed-members`, and
`enterprise-license-key` configured, changing between client and member
topologies only requires changing `hazelcast.toolkit.instance.mode`. The older
`hazelcast.client.*` and `hazelcast.toolkit.member.*` connection properties are
still supported as compatibility fallbacks.

Set `hazelcast.toolkit.member.lite-member=true` when the application must join
the cluster as a member without owning primary or backup partitions. Starting
or stopping that application then does not move partition data to or from it.
The lite member still participates in cluster membership, and its map and cache
operations are routed to data members. The default is `false`, preserving the
existing full-member behavior.

Member mode also applies two safe defaults when possible:

- `hazelcast.logging.type=slf4j` unless the application already set it
- Spring `ApplicationContext` integration through Hazelcast `SpringManagedContext`
  when `com.hazelcast:hazelcast-spring` is on the classpath

### 3. Annotate your types

```java
@HzCompact                            // reflective compact serialization
public class UserProfile {
    private String userId;
}

@Component
@HzIMapListener(map = "users")        // auto-registered on startup
public class UserListener implements EntryAddedListener<String, UserProfile> {
    @Override
    public void entryAdded(EntryEvent<String, UserProfile> event) {
        // handle event
    }
}
```

That is all the code you need. The toolkit bootstraps the `HazelcastInstance`, scans `com.example.app.model` for `@HzCompact` types, and registers the listener bean against the `users` IMap.

### Runnable Example

If you want a minimal end-to-end sample with `@HzCompact`, `@HzIMapListener`,
Hibernate L2, and switchable `JCACHE` / `HAZELCAST_LOCAL` profiles, see
[`example-spring-boot3`](example-spring-boot3/README.md).

For release verification of the Boot 2 starter, the repository also contains a
small consumer smoke module: [`example-spring-boot2`](example-spring-boot2/README.md).

### Spring Boot 4

Use `io.github.javaquasar:hazelcast-toolkit-spring-boot4` with the Spring Boot 4
dependency platform. The [Boot 4 example](example-spring-boot4/build.gradle)
starts an embedded member and demonstrates a Hibernate 7 second-level cache
hit with H2 and JCache. The tests also connect a client, exercise native Spring
Cache and check startup without optional integrations.

On the 0.36 development branch, Boot 4 data members can use the same
[member map YAML](example-spring-boot3/samples/application-map-limits.yml)
as Boot 2 and 3. Read the [retention and migration notes](docs/upgrade-guide.md#member-map-configuration-in-0360)
before enabling expiration or eviction.

```bash
./gradlew :example-spring-boot4:run
./gradlew :example-spring-boot4:test
```

The [Boot 4 Native Image catalog client](experiments/boot4-native-client/README.md)
is a separate experiment with an ordinary JVM fallback. It does not
extend the starter's JVM support or qualify the starter for Native Image.

---

## Features

### Compact Serialization — `@HzCompact`

Two registration modes controlled by a single annotation:

**Zero-config (reflective)** — Hazelcast infers the schema from class fields:
```java
@HzCompact
public class OrderEntry {
    private String orderId;
    private BigDecimal amount;
    // getters + setters ...
}
```

**Explicit serializer** — full control over encoding (enums, versioning, cross-language):
```java
@HzCompact(serializer = OrderEntryCompactSerializer.class)
public class OrderEntry {
    private String orderId;
}
```

- Explicit serializers are registered **before** reflective classes (Hazelcast's recommended order).
- The toolkit validates that `serializer.getCompactClass() == annotatedClass` at startup — a mismatch throws `IllegalStateException`.

#### Compact scan roots and serializer beans

```yaml
hazelcast:
  toolkit:
    compact:
      base-package: com.example.orders
      base-packages:
        - com.example.orders.history
        - com.example.catalog
```

The client and member factories scan the original `base-package` first,
then `base-packages` in list order. Either setting works alone. Roots are
trimmed, blank and duplicate roots are skipped, and each class is resolved
once even when packages overlap. With no roots the toolkit does not scan.
Explicit type names must be nonblank and unique across the scan, including
reflective types whose names are the fully qualified Java class names.
Collisions identify both classes before any scanned type is registered.

Boot 2, 3 and 4 look up the concrete serializer class declared in
`@HzCompact`. A Spring AOP proxy is matched by its target class and retained
for callbacks. Prefer a concrete return type to avoid instantiating unrelated
interface-typed serializer beans during discovery:

```java
@Bean
OrderEntryCompactSerializer orderSerializer(OrderCodec codec) {
    return new OrderEntryCompactSerializer(codec);
}
```

One matching bean is used as-is. Multiple matches fail with their bean names,
even with `@Primary`. With no matching bean, the serializer must have a
no-argument constructor. Avoid dependencies on the instance being created.
Use thread-safe serializers and compatible encodings on every endpoint.
Outside Spring, `new CompactClientConfigSupport(scanner, List.of("com.example.catalog"))`
adds roots to the original single-package registration method and retains
constructor-based creation. A custom resolver may supply instances instead.

##### Parent and child contexts

Suppose a shared parent context defines a lazy string serializer and a
child scans `@HzCompact(serializer = OrderEntryCompactSerializer.class)`.
The child can configure a client or member without initializing the
unrelated parent bean:

```java
// Parent configuration
@Bean
@Lazy
CompactSerializer<String> textSerializer(TextCodec codec) {
    return new TextSerializer(codec);
}

// Child configuration
@Bean
OrderEntryCompactSerializer orderSerializer(OrderCodec codec) {
    return new OrderEntryCompactSerializer(codec);
}
```

Keep the generic value type on the parent factory method. Spring can
then rule out the string serializer for an order. A raw declaration
or a compatible wildcard may still require creating the bean to check
its target class. A child bean hides a parent of the same name; two
visible matches with different names are still ambiguous. See the
[executable client and member cases](gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/CompactHierarchyCompatibilityTest.java).

### IMap Listeners — `@HzIMapListener`

Annotate any Spring bean that implements `MapListener` or `EntryListener`:

```java
@Component
@HzIMapListener(map = "sessions", localOnly = true)
public class SessionEvictionListener implements EntryRemovedListener<String, Session> {
    @Override
    public void entryRemoved(EntryEvent<String, Session> event) {
        // handle event
    }
}
```

| Attribute | Default | Description |
|---|---|---|
| `map` | (required) | IMap name to listen on |
| `includeValue` | `true` | Include entry value in events |
| `localOnly` | `false` | Listen only to locally-owned partitions |

Listeners register after singleton initialization (`SmartInitializingSingleton`).
Spring calls the registrar's [cleanup hook](#closing-a-listener-context)
on shutdown. AOP proxies must expose the listener interface.

### Topic listeners

Annotate the **class** of a Spring bean. Use `@HzTopicListener(topic = "orders")`
with `MessageListener<T>` or `@HzReliableTopicListener(topic = "orders")` with
`ReliableMessageListener<T>`. A proxy must expose the required interface.
The name is a trimmed, nonblank literal. Property placeholders and SpEL
are rejected. Invalid declarations fail startup.

For the sending side, declare an application bean and inject it into
your service. The [runnable order example](example-spring-boot3/samples/topic-events/README.md)
provides `OrderEventPublisher`, `OrderPlaced` and the following binding:

```java
@Bean
OrderEventPublisher orderPublisher(@Qualifier("ordersClient") HazelcastInstance client) {
    return OrderEventPublisher.ordinary(() -> client);
}
```

Use the matching `reliable` factory and reliable listener for a
ringbuffer-backed stream. An ordinary and a reliable topic with the
same name are **different** streams. Register the same Compact serializer
at both ends: a receiver without it can get a `GenericRecord` instead
of the application type. The sample checks the payload before updating
its projection. A successful publish is not a processing acknowledgement.

The following listener shows the corresponding application boundary:

```java
@Component
@HzTopicListener(topic = "orders")
class OrderEvents implements MessageListener<OrderPlaced> {
    private final OrderProjection projection;

    OrderEvents(OrderProjection projection) {
        this.projection = projection;
    }

    @Override
    public void onMessage(Message<OrderPlaced> message) {
        projection.accept(message.getMessageObject());
    }
}
```

For production, validate the type and apply each event once in a
transactional service: insert the event ID into a
table with a unique key using `INSERT ... ON CONFLICT DO NOTHING`. Update
the projection only if the insert affected one row. Commit both writes in
one transaction so a rollback also releases the ID. Keep callbacks short;
for slow work use a durable inbox. This handles duplicate events, not gaps.

- [Ordinary topics](https://docs.hazelcast.com/hazelcast/5.7/data-structures/topic)
  have no replay for messages missed while disconnected. Expect order per
  publishing member, not global order by default. The toolkit does not retry
  failed callbacks or impose an order on different listener beans.
- [Reliable topics](https://docs.hazelcast.com/hazelcast/5.7/data-structures/reliable-topic)
  read in ringbuffer sequence order. Implement `retrieveInitialSequence()`
  (`-1` for new messages), `storeSequence(long)`, `isLossTolerant()` and
  `isTerminal(Throwable)`. If a sequence has been overwritten, returning
  `false` from `isLossTolerant()` cancels the subscription; `true` skips the
  gap. A terminal callback error stops the listener; a nonterminal one allows
  subsequent messages. Sequence notification is not a processing commit.
  Persist the next safe resume position separately from in-flight work.

The registrar passes the Spring bean itself to Hazelcast after singleton
initialization. It deduplicates by instance, topic kind, name and bean identity,
and removes only its own registration IDs on shutdown or failed startup.
Hazelcast manages reconnection. Neither listener guarantees exactly-once processing.

### Closing a listener context

When two contexts share an application-owned client, closing one must
leave the other context's subscriptions intact. For each map, ordinary
topic or reliable topic listener the registrar removes only its own ID.
If removal throws, the first shutdown finishes the other removals and
then tries each newly failed ID once more. A normal return, including
`false`, ends the attempt. This does not retry messages or callbacks.

Run the [Boot 3 replacement example](toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/Boot3TopicListenerIntegrationTest.java)
on Java 17 with a local member and borrowed client:

```bash
./gradlew :toolkit-spring-boot3:test --tests '*Boot3TopicListenerIntegrationTest.partialTopicStartupRollsBackBeforeDestructionAndAllowsReplacement' --rerun
```

The second subscription fails during startup. The example loses the
first removal's confirmation, starts a replacement on the same client
and checks which listeners receive fresh messages. See the
[shutdown limits](docs/upgrade-guide.md#0450-listener-cleanup) before
relying on a shared client.

### Hibernate Second-Level Cache

The toolkit is non-intrusive by default. Enable it and then choose how much it configures.

**Minimal mode** (default): with the default `JCACHE` selection, the toolkit
sets only `hibernate.cache.use_second_level_cache=true` if absent.
You configure the provider via `spring.jpa.properties.*`. From the 0.33.0
development milestone, this [customizer](docs/upgrade-guide.md#hibernate-l2-without-jcache)
can run without the JCache API when the application owns provider selection:

```yaml
hazelcast:
  toolkit:
    hibernate:
      l2:
        enabled: true
```

**Full wiring mode** — the toolkit also sets `region.factory_class`, the JCache provider binding,
`use_query_cache`, and `generate_statistics`. Existing non-topology
`spring.jpa.properties.*` values win through `putIfAbsent`; topology values that
contradict the live Hazelcast instance fail fast:

```yaml
hazelcast:
  toolkit:
    hibernate:
      l2:
        enabled: true
        extended-config: true      # apply full property set
        use-query-cache: false     # default false
        use-statistics: false      # default false
```

**Native Hazelcast RegionFactory** (advanced) — bypasses JCache entirely.
`HAZELCAST_LOCAL` is recommended for client applications (near-cache on the client side):

```yaml
hazelcast:
  toolkit:
    hibernate:
      l2:
        enabled: true
        region-factory: HAZELCAST_LOCAL   # or HAZELCAST for full distributed mode
```

The tested bridge is `com.hazelcast:hazelcast-hibernate53:2.2.1`.
For Hibernate 7 use the [Boot 4 JCache path](docs/compatibility-matrix.md#boot-4-notes);
native region factories are not certified on that line. The toolkit
detects whether the live `HazelcastInstance` is a client or member and binds the
native region factory accordingly.

The topology-neutral property name is the same in both modes:

```properties
spring.jpa.properties.hibernate.cache.hazelcast.instance.name=<actual-hazelcast-instance-name>
```

This property is optional because the toolkit derives it from the live instance.
When supplied, it must match the actual instance name. The toolkit translates
this alias to the provider-specific `instance_name` or
`native_client_instance_name` key internally; applications should not configure
those internal keys when they need to switch topology.

| Property | Default | Description |
|---|---|---|
| `enabled` | `false` | Master switch |
| `region-factory` | `JCACHE` | `JCACHE` \| `HAZELCAST_LOCAL` \| `HAZELCAST` |
| `extended-config` | `false` | Apply full property set using `putIfAbsent` |
| `use-query-cache` | `false` | `hibernate.cache.use_query_cache` — `extended-config` only |
| `use-statistics` | `false` | `hibernate.generate_statistics` — `extended-config` only |

#### JPA / JCache Corner Cases

When Hibernate L2 uses `region-factory: JCACHE`, prefer the fully managed path:

```yaml
hazelcast:
  toolkit:
    hibernate:
      l2:
        enabled: true
        extended-config: true
```

This matters because `extended-config: true` binds Hibernate to the toolkit-managed
Hazelcast-backed `javax.cache.CacheManager`.

Without that binding, Hibernate's `JCacheRegionFactory` may fall back to its own
default-cache-manager bootstrap path and create a separate internal Hazelcast client
instead of reusing the toolkit-managed one. In logs or thread dumps this may appear
as an internal client name such as `_hzinstance_jcache_shared`.

Use these rules in real applications:

- If you do not need Hibernate L2, keep `hazelcast.toolkit.hibernate.l2.enabled=false`
- If you want `JCACHE`, prefer `enabled=true` plus `extended-config=true`
- If you want to avoid the JCache layer entirely, use `region-factory: HAZELCAST_LOCAL`
- In tests or multi-context applications, use a unique effective client name per context.

#### Native Hibernate L2 and Hazelcast Management Center Storage View

The Hazelcast Management Center storage section depends on which Hibernate L2
`RegionFactory` is used.

When `region-factory: JCACHE` is active, Hibernate stores L2 regions through
Hazelcast JCache. Those regions appear under **Storage -> Caches**.

When `region-factory: HAZELCAST` is active, Hibernate uses Hazelcast's native
`HazelcastCacheRegionFactory`, which stores regions in Hazelcast `IMap`
structures. Those regions appear under **Storage -> Maps**.

For native Hibernate mode, the toolkit selects the client or member loader from
the live instance. The same application configuration works in both topologies:

```properties
hazelcast.toolkit.hibernate.l2.enabled=true
hazelcast.toolkit.hibernate.l2.extended-config=true
hazelcast.toolkit.hibernate.l2.region-factory=HAZELCAST

# Optional; omit this line to derive the name from the live instance.
spring.jpa.properties.hibernate.cache.hazelcast.instance.name=<actual-hazelcast-instance-name>
```

Provider-specific properties remain accepted for backward compatibility when
they agree with the active topology. Remove them from switchable configurations.

Use `HAZELCAST` when the goal is to store Hibernate L2 regions as distributed
Hazelcast maps.

Be careful with `HAZELCAST_LOCAL` in pure client applications. It uses
`HazelcastLocalCacheRegionFactory`, which keeps entries in a local JVM cache and
uses Hazelcast topics for invalidation. It may not create the distributed map
shape expected in Management Center, and with Hazelcast clients it can log
`Client has no local member!` during listener handling.

`hazelcast.toolkit.spring-cache.mode=native` is a separate setting. It affects
Spring's `@Cacheable` / `CacheManager` integration, but it does not change the
Hibernate L2 `RegionFactory`.

#### Local Performance Notes

A local multi-run characterization of `JCACHE` vs `HAZELCAST_LOCAL`, with and
without client near-cache, is documented in [docs/performance.md](docs/performance.md).
Treat those numbers as engineering guidance, not as a universal benchmark.

### Spring Cache Mode

With the JCache API present, the toolkit creates a Hazelcast-backed
`javax.cache.CacheManager`. In default mode it exposes the manager through
Spring's `JCacheCacheManager` if that adapter is available. The JCache
manager uses the client provider for a live
Hazelcast client and the server provider for a live member.

```yaml
hazelcast:
  toolkit:
    spring-cache:
      mode: jcache   # default
```

Available modes:

| Mode | Behavior | Use when |
|---|---|---|
| `jcache` | Uses the JCache API and, when available, Spring's JCache adapter | Default; good for new apps and JCache / Hibernate-oriented setups |
| `native` | Creates Spring `com.hazelcast.spring.cache.HazelcastCacheManager` around the toolkit-managed `HazelcastInstance` | Legacy apps migrating from Hazelcast member mode that previously used Hazelcast's native Spring cache manager |
| `none` | Does not auto-configure a Spring `CacheManager` | The application wants full control or provides its own cache manager bean |

`native` mode requires `com.hazelcast:hazelcast-spring` on the application
classpath. The toolkit keeps this dependency optional (`compileOnly` in the
starter modules), so applications must add it explicitly when they opt into
`native`. It uses Spring's native Hazelcast cache adapter around the
toolkit-managed `HazelcastInstance`; it does not create an embedded Hazelcast
member. JCache remains available for Hibernate/JPA where the existing JCache
auto-configuration applies, but Spring application caching uses Hazelcast's
native Spring adapter.

Gradle:

```groovy
implementation "com.hazelcast:hazelcast-spring:${hazelcastVersion}"
```

Maven:

```xml
<dependency>
  <groupId>com.hazelcast</groupId>
  <artifactId>hazelcast-spring</artifactId>
  <version>${hazelcast.version}</version>
</dependency>
```

If your application uses Hazelcast Enterprise, declare Enterprise explicitly and
exclude ordinary `com.hazelcast:hazelcast` from `hazelcast-spring` so Enterprise
keeps dependency priority:

```xml
<dependency>
  <groupId>com.hazelcast</groupId>
  <artifactId>hazelcast-enterprise</artifactId>
  <version>${hazelcast.version}</version>
</dependency>

<dependency>
  <groupId>com.hazelcast</groupId>
  <artifactId>hazelcast-spring</artifactId>
  <version>${hazelcast.version}</version>
  <exclusions>
    <exclusion>
      <groupId>com.hazelcast</groupId>
      <artifactId>hazelcast</artifactId>
    </exclusion>
  </exclusions>
</dependency>
```

Migration note for Core-style legacy cache semantics:

```properties
hazelcast.toolkit.spring-cache.mode=native
```

Use `native` when a legacy application relied on Hazelcast's native Spring Cache
semantics. `HazelcastCacheManager` resolves cache names lazily as Hazelcast maps,
so `getCache("some.dynamic.cache")` can work even when no JCache cache has been
pre-created. `jcache` is the backward-compatible toolkit default, but it is not
behaviorally equivalent for applications that expect arbitrary dynamic cache
names to resolve automatically.

#### Caching a method result

The [Spring Cache catalog example](example-spring-boot3/samples/cache-annotations/README.md)
uses the same service with native maps and JCache. The application
enables caching with `@EnableCaching`. With JCache, provision both
`titles` and `summaries` before calling the service.

```java
@Caching(
    put = @CachePut(cacheNames = "titles", key = "#p0"),
    evict = @CacheEvict(cacheNames = "summaries", key = "#p0"))
public String rename(String id, String title) {
    return store.rename(id, title);
}
```

Invoke this method through an injected Spring bean. A call to
`this.rename(...)` bypasses the proxy: the source changes but both
cached values can remain stale. On normal return the proxy caches the
returned title and evicts only that book's summary. Grouping operations
does not make the store update and cache changes atomic.

#### Spring Cache vs Hibernate L2 Cache

Do not confuse Spring Cache mode with Hibernate L2 region-factory mode. They
configure different integration layers and can intentionally use different
backends:

```properties
hazelcast.toolkit.spring-cache.mode=native
hazelcast.toolkit.hibernate.l2.region-factory=JCACHE
```

In this example, application-level Spring caching (`@Cacheable`,
`org.springframework.cache.CacheManager`, and cache utility code) uses
Hazelcast's native Spring `HazelcastCacheManager`, while Hibernate second-level
cache still uses JCache. This is a valid migration setup for legacy applications
that need native Spring Cache semantics while keeping existing JCache-based
Hibernate L2 wiring.

For a fuller decision table and a migration recipe from JCache-backed Spring
Cache to Hazelcast native Spring Cache, see
[docs/cache-modes-maturity.md](docs/cache-modes-maturity.md).

### Observability

The toolkit exposes the following observability surfaces:

1. **Micrometer meters** for production monitoring
2. **`/hz-toolkit/...` diagnostic endpoints** for manual inspection
3. **`/actuator/hazelcastNearCache`** for an active near-cache probe
4. **[`/actuator/hazelcastToolkit`](docs/actuator-operations.md#passive-toolkit-diagnostics)** for passive, aggregate diagnostics

For a single request, the [traced lookup example](example-spring-boot3/samples/traced-reads/README.md)
follows an asynchronous map read through a worker and a completion
callback. It uses an application-supplied OpenTelemetry tracer. The
starters do not install tracing or require the SDK. The sample has separate
checks for Hazelcast 5.5.0, 5.6.0 and 5.7.0. Use the [JMH experiment](experiments/lookup-jmh/README.md)
to distinguish local handoff and tracing costs from loopback client latency.

Enable Micrometer binders:

```yaml
hazelcast:
  toolkit:
    metrics:
      enabled: true
```

Enable the optional Hazelcast health indicator:

```yaml
hazelcast:
  toolkit:
    health:
      enabled: true
```

Enable the diagnostic HTTP controller separately:

```yaml
hazelcast:
  toolkit:
    metrics:
      diagnostic-endpoint:
        enabled: true
```

`/hz-toolkit` is intentionally separate from Spring Boot Actuator. It is an
opt-in debugging surface and should be exposed only in trusted environments or
protected by application security rules.

Documented meter names, tags, and usage guidance live in
[docs/observability.md](docs/observability.md). Troubleshooting guidance for
the active near-cache probe lives in
[docs/near-cache-actuator-troubleshooting.md](docs/near-cache-actuator-troubleshooting.md).
Production exposure guidance lives in
[docs/actuator-operations.md](docs/actuator-operations.md), and starter
Prometheus/Grafana examples live in
[docs/prometheus-grafana-examples.md](docs/prometheus-grafana-examples.md).
Production setup recipes live in
[docs/production-recipes.md](docs/production-recipes.md).
Supported Boot, Hibernate, Hazelcast, and JPA namespace combinations are listed
in [docs/compatibility-matrix.md](docs/compatibility-matrix.md).

### Near-Cache Health Check — `/actuator/hazelcastNearCache`

A lightweight Actuator endpoint that verifies, in production, that the Hazelcast near-cache is functioning correctly for a JPA entity of your choice.

**What it probes:**
1. Loads the entity in a fresh `EntityManager` to populate the L2 / near-cache.
2. Reloads it in a second fresh context — the hit must be served from the near-cache.
3. Evicts it via `JPA Cache.evict()`, which propagates cluster-wide to all near-caches.
4. Reloads once more — this load must reach the database (near-cache is cold).

Hibernate cache statistics are used as the primary hit/miss signal when enabled; sub-millisecond timing serves as a fallback.

**Enable and configure:**

```yaml
hazelcast:
  toolkit:
    actuator:
      near-cache-check:
        enabled: true
        entity-class: com.mycompany.entity.User   # cacheable JPA entity
        entity-id: "42"                           # must exist in the database
    hibernate:
      l2:
        enabled: true
        extended-config: true
        use-statistics: true   # enables precise hit/miss detection
```

**Query parameters** — override defaults per request:

```
GET /actuator/hazelcastNearCache
GET /actuator/hazelcastNearCache?entity=com.mycompany.entity.Product&id=99
```

The `id` value is converted using the JPA metamodel id type. Simple ids such as
`Integer`, `Long`, `Short`, `Byte`, `String`, primitives, and value-object ids
with `static valueOf(String)` are supported. Composite ids are intentionally not
supported by this probe.

**Example response:**

```json
{
  "status": "OK",
  "entity": "com.mycompany.entity.User",
  "id": "42",
  "idType": "java.lang.Long",
  "resolvedId": 42,
  "nearCache": {
    "hitVerified": true,
    "invalidationVerified": true
  },
  "timings": {
    "cachedLoadMs": 0,
    "postEvictionLoadMs": 41
  },
  "hibernateStats": {
    "l2HitsDeltaOnCachedLoad": 1,
    "l2MissesDeltaAfterEviction": 1,
    "l2HitsDeltaAfterEviction": 0
  }
}
```

**Requirements:** `spring-boot-actuator` and `jakarta.persistence` on the classpath. Works with all three region-factory modes (`JCACHE`, `HAZELCAST_LOCAL`, `HAZELCAST`). The endpoint is read-only except for one targeted `Cache.evict()` call on the probe entity — secure it via Spring Security.

---

### Declarative Client Near Cache

For a runnable Java 17 example, see the [tenant catalog and reader outage](example-spring-boot3/samples/cache-catalog/README.md).
It exercises native Spring Cache and JCache separately from bounded
IMap reads. Even with invalidation enabled, a disconnected client can
miss an invalidation and serve an old or deleted value after reconnect.
Neither reconnect nor readiness is a freshness signal.

For IMap reads that cannot tolerate a missed update or deletion, use an
uncached client from the first request, including during rollback. Check
the effective client configuration after late customizers: neither an
exact rule nor a wildcard may select the map. Surface unavailability
without treating it as absence or falling back to cached data.

For IMap reads that tolerate stale results, leave invalidation enabled
and evaluate a positive local TTL against refill load and latency. TTL
measures age since local insertion, not time since a remote write or
reconnect. Max idle alone cannot expire a continuously accessed key.
See the [freshness comparison](example-spring-boot3/samples/cache-catalog/README.md#choose-a-read-route)
for the trade-offs and limits of the test evidence.

The 0.14.0 milestone introduced opt-in local caching for toolkit-managed
Hazelcast clients. For example, cache `users` and maps starting with
`catalog-`. Give each local price entry a five-second TTL from insertion,
not a five-second freshness guarantee after a write:

```yaml
hazelcast:
  toolkit:
    near-cache:
      enabled: true
      maps:
        users:
          time-to-live-seconds: 300
          max-idle-seconds: 60
          invalidate-on-change: true
          eviction:
            size: 10000
            policy: LRU
        "[catalog-*]":
          time-to-live-seconds: 60
        catalog-prices:
          time-to-live-seconds: 5
```

Use quoted bracketed keys for wildcards and punctuation, for example
`"[catalog.items]"`. Otherwise Spring may strip the wildcard or split the
key. An exact name wins over a pattern. Hazelcast chooses the most specific
matching pattern; avoid ambiguous matches. Exact entries do not inherit
pattern settings. Use one entry per name. Spring resolves properties across
configuration sources before the toolkit runs. A later Java customizer can
modify a rule or replace it by adding a configuration with the same name.

| Per-map option | Default | Meaning |
|---|---|---|
| `time-to-live-seconds` | `0` | Lifetime since insertion. Zero disables TTL. |
| `max-idle-seconds` | `0` | Time since last access. Zero disables idle expiration. |
| `invalidate-on-change` | `true` | Enables asynchronous invalidation on remote changes. Invalidations can be missed during disconnection even when enabled. |
| `eviction.size` | `10000` | Positive entry count per client and map. |
| `eviction.policy` | `LRU` | `LRU`, `LFU`, `RANDOM` or `NONE` (no eviction). |

TTL and idle time cannot be negative. Names must be nonblank, without
surrounding spaces, and contain at most one `*`. The global fallback names
`default` and `*` are rejected. **Use distinct names for different data
structures.** Hazelcast matches by name, so a JCache cache or ReplicatedMap
matching an IMap rule can also acquire a Near Cache. The toolkit does not
translate Hibernate region names or configure member-side Near Caches.

With `hazelcast.toolkit.near-cache.enabled=false` (the default), the client
skips **applying** the rules, not **binding** them. Existing client
customizers still run. The toolkit never
applies these settings in `member` or `none` mode or to an externally
provided instance. A replacement client factory owns its own configuration.

#### Which maps use the Near Cache?

The [consumer test](gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/NearCacheCompatibilityTest.java)
loads this YAML with a local member and a toolkit-managed client:

```yaml
hazelcast:
  toolkit:
    instance:
      mode: client
    near-cache:
      enabled: true
      maps:
        "[orders-*]":
          time-to-live-seconds: 60
        "[orders-eu-*]":
          time-to-live-seconds: 30
        orders-eu-live:
          time-to-live-seconds: 5
```

The effective TTL is 60 seconds for `orders-us-1`, 30 for `orders-eu-1`
and 5 for `orders-eu-live`. The map `other` has no matching rule.
Changing the broad TTL does not alter the other two.

**Troubleshooting**

- **Startup fails even when disabled.** Spring converts
  `maps.users.eviction.policy` to an enum while binding the shared
  properties. Correct or remove an unknown policy even in member mode.
  A negative TTL, by contrast, binds as an integer and is rejected
  when an enabled client applies the rule, before user customizers.
- **A map is unexpectedly uncached.** Quotes alone do not protect
  `*` from Spring's map-key normalization. Use `"[orders-*]"`, not
  `"orders-*"`. Check `clientConfig.getNearCacheConfig("orders-us-1")`
  on the effective client configuration. A null result means no match.
  For a live client, read an existing key, record
  `map.getLocalMapStats().getNearCacheStats().getHits()` if statistics
  are present, then repeat the read. An increased hit count on an
  otherwise idle map confirms a local hit; equal values alone do not.

### Client Connection Resilience

Starting with the 0.15.0 milestone, Boot 2, 3 and 4 can configure the
[Hazelcast Java client](https://docs.hazelcast.com/hazelcast/5.7/clients/java)
without a customizer. For example, allow 30 seconds for each connection
cycle and reconnect in the background after an outage:

```yaml
hazelcast:
  toolkit:
    client:
      reconnect-mode: "ASYNC"
      retry:
        cluster-connect-timeout-millis: 30000
        initial-backoff-millis: 250
        max-backoff-millis: 5000
        multiplier: 2.0
        jitter: 0.2
```

**Startup** is synchronous by default, even with `ASYNC`. The client must
connect before the bean is ready. Exhausting the retry budget fails startup.
The budget applies to a whole connection cycle, not each socket attempt or
map operation. An in-flight attempt can extend the elapsed time.

**After startup**, losing one member need not disconnect the client. When
all connections are lost, `"ON"` waits for reconnection subject to operation
timeouts. `"ASYNC"` reconnects in the background; operations requiring a
connection can throw `HazelcastClientOfflineException`. `"OFF"` shuts down
the client. Quote mode names in YAML to avoid interpreting ON/OFF as booleans.
Each reconnect cycle gets a fresh retry budget. Once exhausted, the client
shuts down; the toolkit does not create a replacement. Restart the application
to recreate its managed client.

The [configuration reference](#configuration-reference) lists the Hazelcast
5.7 defaults. Omitted values remain untouched. Backoff grows by the multiplier
up to the base maximum. Jitter then varies the delay to spread retries across
clients: a 5000 ms maximum with 0.2 jitter can yield delays near 6000 ms.
Prefer a positive initial delay to avoid a tight retry loop. The toolkit
validates the effective delay pair, including any inherited default, before
running user customizers. These settings apply only to toolkit-managed clients,
not member mode, external instances or a replacement client factory.

### Bounding a single read

A connection timeout is not a request deadline. The [bounded book lookup](example-spring-boot3/samples/bounded-reads/README.md)
uses one caller budget for queueing, map access, waiting and optional
backoff. A miss returns an empty result; an offline client is an error.
Only a completed offline read can be retried, once and by explicit choice.
The example is application code, not a starter setting.

Stopping the wait does not stop the remote operation. A timed-out
increment can still commit. Reconcile an unknown write outcome before
issuing another command; never put the whole service behind a blind retry.

### Client Customization

Register `HazelcastClientConfigCustomizer` beans to extend the default config (TLS, connection retry, labels, etc.):

```java
@Bean
@Order(10)
public HazelcastClientConfigCustomizer tlsCustomizer() {
    return config -> config.getNetworkConfig()
            .setSSLConfig(new SSLConfig().setEnabled(true));
}
```

All detected customizers are applied in `@Order` sequence before the client is created.

### Client Naming

The final Hazelcast instance name is derived from up to three inputs:

| Property | Default |
|---|---|
| `hazelcast.toolkit.client.base-name` | _(empty)_ |
| `hazelcast.client.instance-name` | _(empty)_ |
| `spring.application.name` | (empty) |

Resolution order:

1. If `hazelcast.toolkit.client.base-name` is set, it acts as the naming prefix.
   If `spring.application.name` is also set, the result is
   `<base-name>-<sanitized-application-name>`.
2. Otherwise, if `hazelcast.client.instance-name` is set, it is used as-is.
3. Otherwise, if `spring.application.name` is set, the sanitized application name is used.
4. Otherwise, the toolkit generates a unique fallback such as `hz-client-<random-suffix>`.

Application names and `base-name` values are lowercased and reduced to `[a-z0-9-]`.

Examples:

| base-name | instance-name | application-name | Result |
|---|---|---|---|
| `hz.client` | `legacy-name` | `my-service` | `hz-client-my-service` |
| `hz.client` | `legacy-name` | `Billing/API @ EU` | `hz-client-billing-api-eu` |
| _(empty)_ | `legacy-name` | `my-service` | `legacy-name` |
| _(empty)_ | _(empty)_ | `my-service` | `my-service` |
| _(empty)_ | _(empty)_ | _(empty)_ | generated unique fallback |

---

## Configuration Reference

### `hazelcast.client.*`

| Property | Default | Description |
|---|---|---|
| `instance-name` | _(empty)_ | Explicit Hazelcast client instance name when toolkit naming policy is not configured |
| `enterprise-license-key` | _(empty)_ | Optional Hazelcast Enterprise license key applied to the client config |
| `cluster-name` | `dev` | Hazelcast cluster name |
| `network.cluster-members` | `[]` | Cluster member addresses (`host:port`) |
| `network.smart-routing` | `true` | Route operations to owner partition member |

### `hazelcast.toolkit.*`

| Property | Default | Description |
|---|---|---|
| `cluster-name` | _(empty)_ | Shared cluster name for client and member modes; overrides the legacy mode-specific value when set |
| `network.seed-members` | `[]` | Shared addresses used by client connections and member TCP/IP discovery |
| `enterprise-license-key` | _(empty)_ | Shared Hazelcast Enterprise license key for client and member modes |
| `client.base-name` | _(empty)_ | Toolkit naming prefix; when combined with `spring.application.name`, produces `<base-name>-<app-name>` |
| `client.reconnect-mode` | `ON` | `ON`, `ASYNC` or `OFF` after losing all connections |
| `client.retry.cluster-connect-timeout-millis` | `-1` | Milliseconds per startup or reconnect cycle; `-1` unlimited, `0` stops once elapsed time exceeds zero (not a single-attempt guarantee) |
| `client.retry.initial-backoff-millis` | `1000` | Initial retry delay in milliseconds, at least 0 |
| `client.retry.max-backoff-millis` | `30000` | Base delay cap in milliseconds before jitter, at least the effective initial delay |
| `client.retry.multiplier` | `1.05` | Finite growth factor, at least 1 |
| `client.retry.jitter` | `0.0` | Fraction from 0 to 1 inclusive; 0 disables jitter |
| `near-cache.enabled` | `false` | Apply client Near Cache rules before user customizers |
| `near-cache.maps` | `{}` | [Per-name expiry, invalidation and eviction](#declarative-client-near-cache) |
| `member.lite-member` | `false` | Start member mode without owning primary or backup partitions; useful when application joins/leaves must not move partition data |
| `compact.base-package` | _(empty)_ | Root package to scan for `@HzCompact` classes |
| `compact.base-packages` | _(empty)_ | Additional scan roots in list order, after the single root |
| `spring-cache.mode` | `JCACHE` | Spring Cache manager mode: `JCACHE` \| `NATIVE` \| `NONE` |
| `metrics.enabled` | `false` | Enable Hibernate L2 metrics and client Near Cache metrics; [IMap metrics](docs/micrometer-compatibility.md#imap-without-jcache) also work without the JCache API from 0.34.0-SNAPSHOT. No Near Cache binder in member mode. |
| `metrics.near-cache-include` | `[]` | Include map and cache names matching any wildcard pattern. Empty includes all names. |
| `metrics.near-cache-exclude` | `[]` | Exclude matching names even when included. Use `*` for any sequence of characters. |
| `metrics.diagnostic-endpoint.enabled` | `false` | Enable the optional `/hz-toolkit/...` diagnostic controller separately from metrics publishing |
| `health.enabled` | `false` | Enable the optional Hazelcast toolkit health indicator for `/actuator/health` |
| `health.require-data-member` | `false` | Require a visible data member for the toolkit health indicator to report UP |
| `hibernate.l2.enabled` | `false` | Activate Hibernate second-level cache support |
| `hibernate.l2.region-factory` | `JCACHE` | RegionFactory type: `JCACHE` \| `HAZELCAST_LOCAL` \| `HAZELCAST` |
| `hibernate.l2.extended-config` | `false` | Apply full property set (region.factory_class, query cache, statistics) |
| `hibernate.l2.use-query-cache` | `false` | Enable Hibernate query result cache (`extended-config` only) |
| `hibernate.l2.use-statistics` | `false` | Enable Hibernate cache statistics (`extended-config` only) |
| `actuator.near-cache-check.enabled` | `false` | Register the `/actuator/hazelcastNearCache` endpoint |
| `actuator.toolkit-endpoint.enabled` | `false` | Register passive toolkit diagnostics; configure Actuator exposure separately |
| `actuator.near-cache-check.entity-class` | _(empty)_ | Fully-qualified JPA entity class used as probe |
| `actuator.near-cache-check.entity-id` | _(empty)_ | Primary-key value of the probe entity; converted through the JPA metamodel id type |

---

## Known Limitations

- **JVM-scoped instance name uniqueness**: concurrent clients need distinct
  effective names. A nonblank `hazelcast.toolkit.client.base-name` wins
  over `hazelcast.client.instance-name` before sanitization. Use distinct
  sanitized names, or omit the base name and set unique legacy names.

- **Hibernate 5 composite-key issue**: If you use Hibernate 5 and JPA entities with composite keys, Hazelcast's L2 cache key conversion may fail. See [`docs/hibernate-l2-cachekey-converter-issue.md`](docs/hibernate-l2-cachekey-converter-issue.md) for root cause analysis and workarounds.

- **Boot 4 support**: `toolkit-spring-boot4` is part of the regular build and provides Boot 4 auto-configuration for the shared Hazelcast client, JCache wiring, Hibernate L2 integration, listener registration, metrics binders, and the Near-Cache Actuator endpoint. Some advanced auto-configurations are still guarded by `@ConditionalOnClass` and activate only when the relevant Spring Boot / JPA / Actuator types are present on the application classpath. See [`docs/compatibility-matrix.md`](docs/compatibility-matrix.md) for the current Boot 4 support notes.

---

## Isolated test clusters

Starting with the 0.17.0 milestone, add the test helper to the **test**
classpath only. Use the same toolkit version as your application. For an
unpublished snapshot, use the [local staging procedure](docs/release-publishing.md#development-milestones).

```groovy
testImplementation "io.github.javaquasar:hazelcast-toolkit-test:${toolkitVersion}"
// Only for container-backed tests:
testImplementation "org.testcontainers:testcontainers:1.21.4"
```

The embedded backend uses a unique cluster and client name, a dynamic
IPv4 loopback port and no network discovery. It does not need Docker,
Testcontainers, a database or JPA. For Spring tests, use your normal
`spring-boot-starter-test` and the toolkit starter:

```java
import io.github.javaquasar.hazelcast.toolkit.test.HazelcastTestCluster;

@Test
void isolatedClient() {
    try (var cluster = HazelcastTestCluster.embedded()) {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                ConfigurationPropertiesAutoConfiguration.class,
                HazelcastToolkitAutoConfiguration.class))
            .withPropertyValues(cluster.properties().entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue()).toArray(String[]::new))
            .run(context -> {
                var client = context.getBean(HazelcastInstance.class);
                assertEquals(1, client.getCluster().getMembers().size());
            });
    }
}
```

Alternatively, call `cluster.registerProperties(registry)` in a Spring
`@DynamicPropertySource` method. Keep the cluster alive for the lifetime of
every context that uses it, including cached contexts. Plain Java clients can
use `cluster.clusterName()` and `cluster.address()` directly. Close clients
and contexts before closing their cluster. Closing twice is safe; no global
shutdown is used. On failed startup, cleanup runs with a five-second wait
budget. Cleanup errors are suppressed on the original failure; a slow backend
can finish asynchronously.

For Docker, replace `embedded()` with
`container("hazelcast/hazelcast:5.7.0")`. Supply Testcontainers on the test
classpath, a reachable Docker daemon and a cached or pullable image that
supports Hazelcast environment variables and port 5701. The helper uses
the mapped host port and single-member routing. Set `HZ_TOOLKIT_TEST_IMAGE`
to this image name to include the real container test in `:toolkit-test:test`.
The shared Postgres and JPA fixtures remain internal.

## Modules

| Module | Published | Description |
|---|---|---|
| `toolkit-core` | Yes | Public annotations: `@HzCompact`, `@HzIMapListener`, `@HzTopicListener`, `@HzReliableTopicListener` |
| `toolkit-scan-api` | Yes | `ClassScanner` interface |
| `toolkit-scan-reflections` | Yes | `org.reflections`-based scanner implementation; common companion dependency in shared-module integrations |
| `toolkit-runtime` | Yes | `HazelcastClientFactory`, `HazelcastClientConfigCustomizer`, properties |
| `toolkit-spring-common` | Yes | Spring-aware Compact serializers and IMap, topic and reliable topic listeners |
| `toolkit-metrics-spring` | Yes | Optional `HzToolkitMetricsController`; may require explicit `micrometer-core` in stricter consumer builds |
| `toolkit-spring-boot2` | Yes | Spring Boot 2 auto-configuration |
| `toolkit-spring-boot3` | Yes | Spring Boot 3 auto-configuration (primary) |
| `toolkit-spring-boot4` | Yes | Spring Boot 4 auto-configuration starter with shared client, JCache, Hibernate L2, Micrometer, and Actuator support |
| `toolkit-testcontainers` | No | Shared Hazelcast + Postgres test infrastructure |
| `toolkit-test` | From 0.17.0 | Optional consumer test support; use test scope only |
| `example-spring-boot2` | No | Minimal consumer smoke app for verifying the Boot 2 starter locally or from Maven Central |
| `example-spring-boot3` | No | Runnable sample app with `@HzCompact`, `@HzIMapListener`, and Hibernate L2 profiles |
| `example-spring-boot4` | No | Boot 4 consumer with Hibernate 7, JCache, native Spring Cache and a minimal startup test |

---

## Build and Release

Development uses `-SNAPSHOT` versions. A milestone merged into `main` is
not necessarily available on Maven Central. See the [unreleased changes](docs/unreleased.md)
and [local consumer checks](docs/release-publishing.md#development-milestones).

```bash
# Build and test everything
./gradlew build

# Run a single test class
./gradlew :toolkit-spring-boot3:test --tests io.github.javaquasar.hazelcast.toolkit.boot3.Boot3MapListenerIntegrationTest

# Run the full Boot 4 starter test suite
./gradlew :toolkit-spring-boot4:test

# Verify a published toolkit version from the example consumer app
./gradlew :example-spring-boot2:test -PusePublishedToolkit=true -PtoolkitReleaseVersion=<releaseVersion>
./gradlew :example-spring-boot3:test -PusePublishedToolkit=true -PtoolkitReleaseVersion=<releaseVersion>
./gradlew :example-spring-boot4:test -PusePublishedToolkit=true -PtoolkitReleaseVersion=<releaseVersion>
```

### Publishing to Maven Central

The [hybrid strategy](docs/release-publishing.md#hybrid-release-strategy)
uses a verified final commit on `main` and a `vX.Y.Z` tag by default.
Maintenance branches are only for supported older lines. For a deferred
standalone milestone, use the [release registry](docs/release-registry.md)
and [historical release procedure](docs/release-publishing.md#historical-releases).
Prepare and publish from `main` in separate runs. Preparation never publishes.

For an ordinary manual GitHub Actions release, select `main` in
`Release to Maven Central` with `historical_version` blank instead of pushing
a tag manually. The workflow reads the final version from
`gradle.properties` and automatically fills the release tag, title, and notes
from `docs/releases/v<releaseVersion>.md`.

Publish all Maven publications into local staging repositories:

```bash
./gradlew publishMavenJavaPublicationToLocalStagingRepository -PreleaseVersion=<releaseVersion>
```

Bundle all published modules for Central Portal upload:

```bash
./gradlew centralBundleAll -PreleaseVersion=<releaseVersion>
```

Collect all generated Central Portal bundles into one folder:

```bash
./gradlew collectCentralBundles -PreleaseVersion=<releaseVersion>
```

GPG signing can use either in-memory Gradle properties (`signingKey`, `signingPassword`, optional `signingKeyId`) or the local GPG command (`useGpgCmd=true`). Staging repositories are written under each published module's `build/staging-repo/`, and the final ZIP bundles are collected under `build/central-bundles/`.

For a full release walkthrough, see [docs/release-publishing.md](docs/release-publishing.md) and the private operator notes in [SECRETS.md](SECRETS.md).

## Development Plans

- [Toolkit roadmap through 1.0](docs/roadmap-to-1.0.md)
- [Multi-agent planning, analysis, and testing](docs/multi-agent-plan.md)
