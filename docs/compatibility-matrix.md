# Compatibility Matrix

This matrix documents the intended starter compatibility surface for
the current development branch. It is a support and verification contract, not a promise that every
nearby dependency patch version has been exhaustively tested.

The project builds all starters with Java 17. Consumer applications should run on
Java 17 or newer.

## Starter Lines

| Starter artifact | Spring Boot line | Spring Framework line | JPA namespace | Hibernate line | Status |
|---|---|---|---|---|---|
| `hazelcast-toolkit-spring-boot2` | `2.7.x` | `5.3.x` | `javax.persistence` | `5.6.x` | Primary legacy target for Services-style applications. |
| `hazelcast-toolkit-spring-boot3` | `3.x` | `6.2.x` | `jakarta.persistence` | `6.6.x` | Main modern starter line and example target. |
| `hazelcast-toolkit-spring-boot4` | `4.0.x` | `7.0.x` | `jakarta.persistence` | `7.1.x` | Tested with the Boot 4 dependency platform and a standalone consumer. |

## Hazelcast Version Policy

The toolkit compiles and tests against Hazelcast `5.7.0`. For the current line,
the supported Hazelcast range is:

| Hazelcast line | Reference version | Verification status |
|---|---:|---|
| `5.7.x` | `5.7.0` | Compile baseline and CI target |

Keep source code on public Hazelcast APIs available in `5.7.0`. Do not use
`@Beta`, `@EvolvingApi`, `@PrivateApi`, `impl`, or `internal` Hazelcast types in
published modules unless the access is isolated behind reflection and covered by
the Hazelcast 5.7 baseline job.

Consumers may test a newer Hazelcast version by adding their own direct Hazelcast
dependency or dependency-management entry. The repository uses the same override:

```bash
./gradlew :toolkit-runtime:test :toolkit-spring-boot3:test -PhazelcastVersion=5.7.0
```

## Client Routing Compatibility

`HazelcastClientFactory` maps `smartRouting=false` to
`ClusterRoutingConfig#setRoutingMode(RoutingMode.SINGLE_MEMBER)` using the
public `com.hazelcast.client.config.RoutingMode` API. The toolkit-level
`smartRouting` property remains unchanged: `false` creates a single-member
client routing configuration, while `true` retains Hazelcast's default
all-members routing mode.

**Compact diagnostic compatibility:** the scan checks type names using public
APIs and applies registrations to a copy of the existing configuration. If
Hazelcast rejects a conflict with a preconfigured type, the runtime attempts
to include the previous Java class in the error. Hazelcast 5.7 has no public
lookup for this owner. Only this error path inspects registration metadata
reflectively; if unavailable, the original Hazelcast exception is preserved.
Recheck `CompactClientConfigSupportTest` on upgrades and remove the reflective
lookup when Hazelcast provides a public equivalent.

## JCache instance binding

Starting with 0.18.0, the shared factory selects the public
`HazelcastMemberCachingProvider` or `HazelcastClientCachingProvider` from
the live endpoint. Both receive the caller's instance via
`propertiesByInstanceItself`. On 5.7.0 the factory tests verify identity,
isolation of same-named caches on two independent members and member
survival after manager shutdown. This replaces direct construction of the
internal server provider, not the Hazelcast 5.7 baseline.

## Build-Time Reference Versions

These are the versions currently used by the repository test matrix:

| Component | Version |
|---|---|
| Java toolchain | `17` |
| Hazelcast compile baseline | `5.7.0` |
| Hazelcast verified lines | `5.7.0` |
| Spring Boot 2 | `2.7.18` |
| Spring Boot 3 | `3.5.7` |
| Spring Boot 4 | `4.0.0` |
| Spring Framework for Boot 2 compile/test support | `5.3.31` - `5.3.34` |
| Spring Framework for Boot 3 compile/test support | `6.2.0` |
| Spring Framework for Boot 4 compile/test support | `7.0.1` |
| Hibernate 5 test line | `5.6.15.Final` |
| Hibernate 6 test line | `6.6.33.Final` |
| Hibernate 7 test line (Boot 4) | `7.1.8.Final` |
| Jakarta Persistence (Boot 4) | `3.2.0` |
| Hazelcast Hibernate native factory bridge | `com.hazelcast:hazelcast-hibernate53:2.2.1` |
| JCache API | `1.1.1` |
| Micrometer core | Shared module: `1.12.13`; Boot 4: `1.16.0` |
| Testcontainers | `1.21.4` |

## Cache Integration Notes

| Area | Boot 2 | Boot 3 | Boot 4 |
|---|---|---|---|
| JCache API | `javax.cache` | `javax.cache` | `javax.cache` |
| [Declarative client Near Cache](../README.md#declarative-client-near-cache) | Opt-in | Opt-in | Opt-in |
| [Client connection resilience](../README.md#client-connection-resilience) | Opt-in overrides | Opt-in overrides | Opt-in overrides |
| [Compact scan roots and serializer beans](../README.md#compact-scan-roots-and-serializer-beans) | Supported | Supported | Supported |
| [Topic and reliable topic listeners](../README.md#topic-listeners) | Shared registrar | Shared registrar | Shared registrar |
| [Passive toolkit diagnostics](actuator-operations.md#passive-toolkit-diagnostics) | Opt-in | Opt-in | Opt-in |
| JCache topology binding | Client provider for clients; server provider for members | Client provider for clients; server provider for members | Client provider for clients; server provider for members |
| JPA API | `javax.persistence` | `jakarta.persistence` | `jakarta.persistence` |
| Default Spring Cache mode | `JCACHE` | `JCACHE` | `JCACHE` |
| Native Spring Cache mode | Requires `com.hazelcast:hazelcast-spring` | Requires `com.hazelcast:hazelcast-spring` | Requires `com.hazelcast:hazelcast-spring` |
| Hibernate L2 default mode | `JCACHE` | `JCACHE` | `JCACHE` |
| Native Hibernate L2 modes | Require `com.hazelcast:hazelcast-hibernate53` compatible with Hazelcast 5 | Require `com.hazelcast:hazelcast-hibernate53` compatible with Hazelcast 5 | Require `com.hazelcast:hazelcast-hibernate53` compatible with Hazelcast 5 |
| Near-cache actuator endpoint | `/actuator/hazelcastNearCache` | `/actuator/hazelcastNearCache` | `/actuator/hazelcastNearCache` |
| Diagnostic controller | Opt-in `/hz-toolkit/...`, separate from Actuator | Opt-in `/hz-toolkit/...`, separate from Actuator | Opt-in `/hz-toolkit/...`, separate from Actuator |
| Health indicator | Opt-in `hazelcast.toolkit.health.enabled=true` | Opt-in `hazelcast.toolkit.health.enabled=true` | Opt-in `hazelcast.toolkit.health.enabled=true` |

Client retry binding and customizer precedence are tested on all three Boot
lines. The shared runtime tests cover startup against an unavailable cluster.
Boot 3 exercises member loss, total outage, recovery and shutdown during retries
on a loopback cluster.

Compact binding, constructor injection and Spring proxy handling are tested on
each starter. A runtime test exchanges reflective and explicitly serialized
values between two JVMs. Boot 3 exercises the shared listener registrar with
real topics, including reconnect, restart and reliable-topic sequence loss.

Native Hibernate L2 topology is derived from the live Hazelcast endpoint on all
three Boot lines. `hibernate.cache.hazelcast.instance.name` is the shared
toolkit alias; provider-specific underscore keys remain internal compatibility
details.

## Boot 4 Notes

The starter uses the Boot 4 Hibernate, health, cache and Actuator modules.
Use Boot 4 starters for the integrations you need. The minimal consumer runs
without JCache, JPA, Actuator, Micrometer or Hazelcast Spring. The full example
uses Hibernate 7 via `hibernate-jcache`; it does not certify native Hibernate
region factories for Hibernate 7. Native **Spring Cache** is tested separately
with `hazelcast-spring`.

The starter and example test tasks check the actual runtime JARs against
`springBoot4Version`, including files added outside dependency resolution.

## Verification Expectations

Before merging a development milestone or publishing a release, run:

```bash
./gradlew test
```

For Hazelcast baseline confidence, run the GitHub Actions
`Hazelcast Compatibility` workflow, or run it locally:

```bash
./gradlew :toolkit-runtime:test :toolkit-test:test :toolkit-spring-boot2:test :toolkit-spring-boot3:test :toolkit-spring-boot4:test :example-spring-boot3:test :example-spring-boot4:test -PhazelcastVersion=5.7.0
```

The test helper runs its embedded checks by default. Select the manual
`Integration Tests` / `docker` suite for its container backend as well.

For targeted starter confidence, run:

```bash
./gradlew :toolkit-spring-boot2:test
./gradlew :toolkit-spring-boot3:test
./gradlew :toolkit-spring-boot4:test
./gradlew :example-spring-boot2:test
./gradlew :example-spring-boot3:test
./gradlew :example-spring-boot4:test
```

After Maven Central shows the version as available, run from the release revision:

```bash
./gradlew :example-spring-boot2:test -PusePublishedToolkit=true -PtoolkitReleaseVersion=<releaseVersion>
./gradlew :example-spring-boot3:test -PusePublishedToolkit=true -PtoolkitReleaseVersion=<releaseVersion>
./gradlew :example-spring-boot4:test -PusePublishedToolkit=true -PtoolkitReleaseVersion=<releaseVersion>
```

The GitHub Actions `Integration Tests` workflow exposes the same post-release
check as the `published-consumer-smoke` suite.
