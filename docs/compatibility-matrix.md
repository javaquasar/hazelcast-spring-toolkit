# Compatibility Matrix

This matrix documents the intended starter compatibility surface for
the current development branch. It is a support and verification contract, not a promise that every
nearby dependency patch version has been exhaustively tested.

The project builds all starters with Java 17. Consumer applications should run on
Java 17 or newer.

## Starter Lines

The [support policy](support-policy.md#jvm-support) defines priorities
for maintenance and new work. The line labels below are not evidence
for every patch. See the [exact JVM combinations](#hazelcast-version-policy).
Multi-client and AOT/Native Image remain [experimental](support-policy.md#experimental-integrations)
even on a Primary line.

| Starter artifact | Spring Boot line | Spring Framework line | JPA namespace | Hibernate line | Status |
|---|---|---|---|---|---|
| `hazelcast-toolkit-spring-boot2` | `2.7.x` | `5.3.x` | `javax.persistence` | `5.6.x` | Legacy: regression coverage and compatibility fixes. |
| `hazelcast-toolkit-spring-boot3` | `3.x` | `6.2.x` | `jakarta.persistence` | `6.6.x` | Primary JVM target for new work. |
| `hazelcast-toolkit-spring-boot4` | `4.0.x` | `7.0.x` | `jakarta.persistence` | `7.1.x` | Primary JVM target for new work. |

## Minimal first startup

The [0.44 first-start recipe](../README.md#first-run-without-a-cluster)
uses the Boot base starter and matching toolkit starter on Java 17.
The Gradle matrix exercises the isolated member on Hazelcast 5.5.0,
5.6.0 and 5.7.0; the separate Maven profiles pin 5.7.0. None includes
Hazelcast Spring, JPA, Micrometer core, Actuator or web integration.
Boot 3 includes the JCache API at runtime, unlike Boot 2 and 4.
See [startup diagnostics](upgrade-guide.md#0440-first-startup) for the
specific key spellings checked before the factory call.

## Application Logging

The 0.34.0 development candidate checks these default logging stacks
with Gradle and [Maven 3.9.11](plan-0.34.0.md#delivery-and-verification).
Maven covers Hazelcast 5.7.0 only; the older runtime checks use Gradle.
The application selects and configures the backend. No toolkit artifact
adds a logging provider. These are exact checks, not supported version ranges.

| Spring Boot | SLF4J API | Logback Classic and Core | Mechanism |
|---|---|---|---|
| 2.7.18 | 1.7.36 | 1.2.12 | Static binder |
| 3.5.7 | 2.0.17 | 1.5.20 | Service provider |
| 4.0.0 | 2.0.17 | 1.5.21 | Service provider |

The [Boot 2 compatibility change](upgrade-guide.md#boot-2-logging)
affects callers relying on the starter to supply SLF4J 2. Direct toolkit
dependencies can change resolution. No alternative backend, bridge
combination or native logging configuration is certified by these tests.

## Optional Near Cache Metrics

The [Maven checks](upgrade-guide.md#optional-micrometer-core) cover client
startup on each Boot line with and without `micrometer-core`. The no-core
case retains the JCache API and any Boot-managed observation libraries.
With core missing, no Near Cache binder is created, even on explicit
opt-in. With core present, the [meter contract](micrometer-compatibility.md)
and application-provided binder precedence still apply.

The [0.34.0 checks](plan-0.34.0.md#consumer-evidence) compare a real
client's IMap hit counter with Near Cache statistics on all three Boot
lines with and without the JCache API, using native Spring Cache on
Hazelcast 5.7.0. A separate startup probe retains the API without
Spring's JCache adapter or Micrometer core. Boot 3 also runs with its
transitive runtime-only API, without a direct Maven dependency.

Separate [Hibernate L2 probes](plan-0.31.0.md#reproduction-on-0300)
on Boot 2.7.18, 3.5.7 and 4.0.0 check the customizer with and without
core, including the Boot 4 Hibernate module. The no-core test invokes
the customizer on a map; it is not evidence of a cache hit. Real
cross-transaction hits are checked separately with the integration stack.

## Optional JCache

On Boot 2.7.18, 3.5.7 and 4.0.0, the [no-JCache Maven checks](plan-0.32.0.md#a1-permanent-consumer-regression)
omit the API at compile time and runtime. They cover default client
startup and native Spring Cache with and without Micrometer core on
Hazelcast 5.7.0. Boot 3 requires a deliberate exclusion for this test.
The live native check uses a supplied loopback member and verifies the
backing IMap, not a remote client connection. See the [upgrade guide](upgrade-guide.md#optional-jcache)
for classpath requirements.

The [0.33.0 persistence probes](plan-0.33.0.md#a-permanent-consumer-regression)
also omit JCache on all three lines, with and without Micrometer core.
They verify minimal L2 customization, the extended JCACHE error,
application backoff and both forms of exclusion. Boot 2 and 3 supply
the corresponding persistence API; Boot 4 adds the Hibernate module
and ORM. These checks do not prove live L2 hits without JCache or
extend native Hibernate provider support.

## Hazelcast Version Policy

The toolkit still compiles against and selects Hazelcast `5.7.0` by default.
From the 0.19.0 development milestone, the same Java 17 binaries are tested
with these exact Java dependencies. The results below are local snapshot
checks, subject to the PR matrix, not a Maven Central release announcement.

| Spring Boot | 5.7.0 | 5.6.0 | 5.5.0 |
|---|---|---|---|
| 2.7.18 | Pass | Pass with exclusion | Pass |
| 3.5.7 | Pass | Pass with exclusion | Pass |
| 4.0.0 | Pass | Pass with exclusion | Pass |

These are same-version clients and members. The grid does not certify
other patches, mixed-version clusters, a 5.7 client against older servers
or Enterprise-only features. The MULTI_MEMBER check reads configuration
without opening an Enterprise connection.

Each cell also verifies [client settings](configuration-compatibility.md#0520-configuration-review)
against the packaged starter: two default and override checks, two
destination reads and one pre-connection rejection. Comparing IDE
metadata alone cannot establish the selected destination.

The [0.49 catalog checks](plan-0.49.0.md#packaged-acceptance) exercise
tenant keys and eviction through both Spring managers. The bounded
read and Near Cache exercises use IMap, not JCache. A passing cell
requires correct direct reads and an explicit observation, not a
freshness guarantee. See [the outage guide](../example-spring-boot3/samples/cache-catalog/README.md#interpret-the-outage).

The [0.50 freshness checks](plan-0.50.0.md#verification-and-handoff)
add two staged cases per JVM cell. One exercises a third, uncached
client including an independent disconnect. The other compares
connected invalidation, hot-key expiry and two matched outage pairs.
An inconclusive TTL attribution fails qualification. Without local TTL,
neither stale hits nor spontaneous convergence is required.
The long reconciliation experiment runs separately on the Boot 3 sample,
not in this matrix.

For 0.66.0 qualification, require ordered, case-scoped evidence in the
packaged freshness checks, not just a successful task or final verdict.
In both connected cases the original reader relay pair must survive from
warm-up through the final direct reads, with consistent reader and writer
lifecycle histories. A second TCP opening alone does not prove a
disconnect; unchanged counts or UUIDs alone do not prove continuity.
Missing or ambiguous evidence, replacement or a disconnect fails the
connected case even if reads later agree. See the
[expiry evidence guide](../example-spring-boot3/samples/cache-catalog/README.md#check-the-expiry-evidence).
These are qualification criteria, not new matrix results or a guarantee
that enabled invalidation catches changes during disconnection.

The [0.48 recovery checks](plan-0.48.0.md#packaged-acceptance) cover
named member collisions, late monitoring through a disconnect and
reconnect, and a failed Hibernate statistics lookup followed by retry.
These are Gradle consumer checks. HTTP status mapping, application
overrides and concurrent meter registration have separate starter tests.

The [0.47 consumer tests](plan-0.47.0.md#2-qualify-the-packaged-starter)
load the [README rules](../README.md#which-maps-use-the-near-cache)
and verify broad, specific, exact and unmatched lookups. A managed
client reads two maps on an isolated member. Only the matching map
must record a local Near Cache hit. This check is for client IMap
reads, not member-side caching, JCache or expiry timing.

The [0.46 hierarchy tests](plan-0.46.0.md#3-prove-the-packaged-behavior)
build client and member configurations separately using the packaged
starter. Each must use the child serializer without invoking a lazy,
incompatible parent supplier. These tests run without a cluster and
do not establish new wire compatibility or native-image support.

The [0.45 cleanup tests](plan-0.45.0.md#3-qualify-the-packaged-implementation)
exercise the packaged starter on each JVM combination above. They inject
an exception before removing a map or reliable topic listener, after
removing an ordinary topic listener, and during cleanup of a failed
refresh. A separate subscription on the borrowed client must continue
to receive fresh events. These are controlled failures, not evidence
of recovery from a network partition or an exactly-once guarantee.

### Selecting an older runtime

Pin both modules together if using Hazelcast Spring. Do not introduce it
just to change versions. A lower direct Gradle request alone can lose to
the starter's transitive version. For example, in the consuming application:

```groovy
def hz = '5.5.0'
configurations.configureEach {
    resolutionStrategy.force "com.hazelcast:hazelcast:$hz", "com.hazelcast:hazelcast-spring:$hz"
}
```

For Maven, manage both coordinates at the same version in the application's
`dependencyManagement`. Inspect the runtime graph, including tests. Do not
change the toolkit's producer `hazelcastVersion` to simulate an older consumer.

**Only with `hazelcast-spring:5.6.0` on the classpath**, add the following
entry to the application's existing Spring Boot exclusions:

```properties
spring.autoconfigure.exclude=com.hazelcast.spring.HazelcastObjectExtractionConfiguration
```

Without it, object extraction can request the instance before configuration
binding, inspect unsupported client configuration, or reference a missing
Boot 4 type. The exclusion disables automatic object export, not native
Spring Cache. Applications relying on that exporter should stay on the
default combination. Do not apply this workaround globally. The toolkit
does not inject it. Boot 3 needs it only in the example's tests, while
all three minimal profiles run without Hazelcast Spring.

Keep source code on public Hazelcast APIs available in `5.7.0`. Do not use
`@Beta`, `@EvolvingApi`, `@PrivateApi`, `impl`, or `internal` Hazelcast types in
published modules unless the access is isolated behind reflection and covered by
the Hazelcast 5.7 baseline job.

## Client Routing Compatibility

`HazelcastClientFactory` maps `smartRouting=false` to
`ClusterRoutingConfig#setRoutingMode(RoutingMode.SINGLE_MEMBER)` using the
public `com.hazelcast.client.config.RoutingMode` API on 5.6.0 and 5.7.0.
On 5.5.0 only, `ClientRouting` uses the public but deprecated
`setSmartRouting(false)`. Remove this fallback when dropping 5.5. The
diagnostic reads the effective enum name reflectively because the getter's
return type changed in 5.6. It never imports the old internal enum. The toolkit-level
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
| Hazelcast Java runtime probes | `5.5.0`, `5.6.0` (see exclusion), `5.7.0` |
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

The [typed topic sample](../example-spring-boot3/samples/topic-events/README.md)
uses application beans, not new starter defaults. The staged JVM matrix
checks ordinary and reliable Compact events, missing reader codecs and
writer failure on all nine Boot/Hazelcast pairs. Each case uses a separate
member and Java client in the same process. Typed client reconnect and
paired-client detach are Boot 3 tests, not native-image guarantees.

The [bounded lookup sample](../example-spring-boot3/samples/bounded-reads/README.md)
adds a real-client lookup with queued expiry and a late-increment control
to the nine staged JVM cells. Boot 3 separately exercises client outages
under `ON` and `ASYNC`. These checks do not establish remote cancellation,
a maximum network latency or exactly-once processing.

The [Spring Cache catalog](../example-spring-boot3/samples/cache-annotations/README.md)
uses the same annotated service on the nine JVM pairs. Each pair checks
native and default JCache lifecycle with starter-created Spring managers,
then verifies manager precedence with application-owned managers. The
Boot 3 example separately checks explicit JCache selection and behavior
without caching advice. These checks cover synchronous calls through
class proxies, not transactional eviction or Hibernate L2.

The [traced lookup](../example-spring-boot3/samples/traced-reads/README.md)
is a separate Java 17 test suite under the Boot 3.5.7 dependency platform
with Hazelcast 5.5.0, 5.6.0 or 5.7.0 and OpenTelemetry 1.49.0. The
0.42 local checks passed ten named cases per version, including a real
client and member. The [report verifier](../scripts/check_tracing.py)
checks each run separately. The sample does not start a Spring
application or instrument the starter. The nine ordinary JVM cells check
for absence of OpenTelemetry and JMH, not enabled tracing on nine pairs.
This classpath check applies to the toolkit fixtures, not to user applications.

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

The [Boot 4 Native Image catalog client](../experiments/boot4-native-client/README.md)
is an experiment outside this JVM matrix. [C3 remains experimental](aot-native-decision.md#0420-evidence-and-0430-scope)
despite the [successful Linux build comparison](upgrade-guide.md#ci-confirmation-for-0430).

The starter and example test tasks check the actual runtime JARs against
`springBoot4Version`, including files added outside dependency resolution.

## Verification Expectations

Before merging a development milestone or publishing a release, run:

```bash
./gradlew test
```

The [one-build matrix](plan-0.19.0.md#execution-and-release-boundary)
in `Hazelcast Compatibility` is separate from project dependency tests.
The [0.17.0 upgrade rehearsal](upgrade-guide.md) is also separate: it runs
unchanged consumer binaries against the baseline and a staged candidate.

For Boot 2.7.18, 3.5.7 and 4.0.0 on Java 17, Hazelcast and Hazelcast
Spring 5.7.0 and JCache 1.1.1, require both [cold rollback](upgrade-guide.md#direct-upgrade-and-cold-rollback)
and [retained rollback](upgrade-guide.md#rollback-with-retained-cache-data)
from 0.55.0. The latter uses a dedicated client fixture and one unchanged
Compact schema. It does not extend the supported member or schema matrix.

For the 5.7 baseline alone, run:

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
