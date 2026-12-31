# Unreleased Changes

These are development milestones, not a list of published artifacts.
The [combined 0.55.0 candidate](releases/v0.55.0.md) covers 0.18.0 through
0.55.0 since the last verified release, 0.17.0. Retain the entries below
until publication and consumer checks are complete.

## 0.55.0 milestone (merged without release)

The [approved support policy](support-policy.md) retains Boot 2 as
Legacy and treats Boot 3 and 4 as Primary JVM targets. The tested
Hazelcast combinations have not expanded. Multi-client and AOT/Native
Image remain experimental. Both deprecated scanner types stay through
1.x; no removal notice has been issued. The [compatibility checks](plan-0.55.0.md#local-verification)
verify their annotations in the staged JAR and connect Java API,
configuration, behavior and consumer evidence to one candidate.
No runtime migration is required.

## 0.54.0 milestone (merged without release)

On Boot 2 and 3, enabling manual diagnostics without a JCache manager
now leaves the controller unregistered instead of failing startup.
This matches Boot 4. The maps route still requires a JCache manager.
Applications that import individual configurations should check the
[migration notes](upgrade-guide.md#manual-diagnostics-in-0540).
The separate Near Cache metrics opt-in keeps its prerequisites.
The [direct binder guide](micrometer-compatibility.md#using-binders-without-a-starter)
lists the optional dependencies tested with Gradle metadata and POMs.
No new transitive dependencies are required.

## 0.53.0 milestone (in development)

Passive health and the toolkit summary now discard membership counts
when the client disconnects and reconnects during the same observation.
Readiness can briefly return 503 instead of reporting stale UP. The
next fresh observation can recover immediately. No probe, configuration
or meter changes are required. See [operational contracts](plan-0.53.0.md).

## 0.52.0 milestone (in development)

The [configuration checks](plan-0.52.0.md) compare packaged metadata,
client defaults and connection precedence. The member map hint now
distinguishes LRU and LFU from the fixed PER_NODE size policy. No
runtime defaults or supported modes change.

## 0.51.0 milestone (in development)

The [Java upgrade checks](plan-0.51.0.md) review the changes since
0.17.0 and compare metrics binder calls from unchanged binaries and
rebuilt source. These checks do not change runtime APIs or defaults.

## 0.50.0 milestone (in development)

The [read freshness example](../example-spring-boot3/samples/cache-catalog/README.md#choose-a-read-route)
compares bounded uncached reads and local expiry after missed invalidations.
The [separate experiment](plan-0.50.0.md#provider-experiment) observed stale
hits throughout 130 seconds after reconnect, even with zero miss tolerance.
No starter default or public API changes.

## 0.49.0 milestone (in development)

The [Stage B example](../example-spring-boot3/samples/cache-catalog/README.md)
covers tenant-scoped Spring Cache
keys, bounded IMap lookups and a disconnected Near Cache reader. The
sample is test-only; no starter setting or existing key format changes.

## 0.48.0 milestone (in development)

The default Spring member factory now rejects instance name collisions
even without map declarations. See [member ownership](upgrade-guide.md#0480-member-ownership-and-recovery)
before upgrading applications that share a JVM. Passive health detects
a client disconnected before monitoring began. Hibernate metrics allow
another explicit bind after a failed attempt.

## 0.47.0 milestone (in development)

The [Near Cache example](../README.md#which-maps-use-the-near-cache)
now runs against the packaged starters. It demonstrates wildcard and
exact-name precedence, a local hit and an uncached control. The
[upgrade note](upgrade-guide.md#0470-near-cache-binding) distinguishes
Spring binding from client rule validation. No runtime or API change.

## 0.46.0 milestone (in development)

Spring client and member configuration now checks the owning context's
type metadata before creating an ancestor's Compact serializer. A lazy
serializer with an incompatible value type can stay dormant. Compatible
managed proxies remain eligible. No new property, dependency, public
API or wire format. See the [upgrade note](upgrade-guide.md#0460-compact-serializer-lookup).

## 0.45.0 milestone (in development)

The shared listener registrar gives a failed map or topic removal one
additional attempt on first shutdown. This also covers a failed refresh
after registration. Only owned IDs are eligible. No new setting, Java
API or dependency is required. See the [limits](upgrade-guide.md#0450-listener-cleanup)
and [replacement example](../README.md#closing-a-listener-context).

## 0.44.0 milestone (in development)

The [first-start example](../README.md#first-run-without-a-cluster) runs an isolated
embedded member on Boot 2, 3 and 4. The starter still defaults to client
mode. [Three misplaced keys](upgrade-guide.md#0440-first-startup) now
produce value-free warnings at managed startup. IDE metadata clarifies
client routing and the precedence of shared connection settings.

## 0.43.0 milestone (in development)

An [experimental Boot 4 catalog client](../experiments/boot4-native-client/README.md)
exercises a managed Compact serializer and a map listener on the JVM
and through generated initialization. Native Image qualification is
limited to the [C3 evaluation](plan-0.43.0.md). No starter dependency,
configuration key or public API change is required.

## 0.42.0 milestone (in development)

The PR workflow now selects the full integration suite automatically.
Compatibility is configured to check
the optional tracing example on Hazelcast 5.5.0, 5.6.0 and 5.7.0 and
keep dedicated tracing reports. An isolated [JMH project](../experiments/lookup-jmh/README.md)
separates local lookup overhead from loopback latency. No starter
dependency, public API or migration changes.

## 0.41.0 milestone (in development)

The [traced lookup](../example-spring-boot3/samples/traced-reads/README.md)
shows how to follow a single asynchronous map read across threads with
an application-owned OpenTelemetry tracer. The caller records a bounded
outcome without exporting keys, titles or exception messages. Tracing
is opt-in sample code, not a starter dependency or a migration.

## 0.40.0 milestone (in development)

The [Spring Cache catalog](../example-spring-boot3/samples/cache-annotations/README.md)
shows how to cache reads, refresh a title and evict a derived summary
with the standard Spring annotations. It covers proxy boundaries, manager
selection and JCache provisioning. No new starter behavior, dependency
or migration is required. See the [verification scope](plan-0.40.0.md).

## 0.39.0 milestone (in development)

The [bounded lookup sample](../example-spring-boot3/samples/bounded-reads/README.md)
gives a caller one time budget for a book read. It can optionally retry
one completed offline failure. It does not retry timed-out work or change
connection settings, starter defaults or the published API. See the
[verification scope](plan-0.39.0.md).

## 0.38.0 milestone (in development)

The [typed topic sample](../example-spring-boot3/samples/topic-events/README.md)
pairs application-owned Spring publishers with existing ordinary and
reliable listeners. It demonstrates explicit Compact serialization and
duplicate handling. No new starter API, dependency or configuration
change is required. See the [verification scope](plan-0.38.0.md).

## 0.37.0 milestone (in development)

The [fenced lock experiment](plan-0.37.0.md) checks Community lock
refusal and demonstrates conditional writes with fencing tokens.
No new starter behavior, published dependency or CP support is added.

## 0.36.0 milestone (in development)

[Member map configuration](plan-0.36.0.md) adds opt-in expiration and
capacity eviction for toolkit-created data members. No configuration
change is required for existing applications without member maps.

## 0.35.0 milestone (in development)

Boot 3 experiment: [explicit bindings for two application-owned clients](plan-0.35.0.md).
The opt-in scopes listeners, passive diagnostics and Near Cache meters
by logical client ID. Existing single-client applications require no
configuration changes. This is not a support matrix expansion.

## 0.34.0 milestone (in development)

Boot 2 and 3 now skip just the Spring JCache adapter when
`spring-context-support` is missing, matching Boot 4. The underlying
JCache manager remains available. No native fallback is selected.

On all three Boot lines, clients opting into Near Cache metrics with
Micrometer core but without the JCache API now get
[IMap meters](micrometer-compatibility.md#imap-without-jcache). A new
`HazelcastIMapNearCacheMetricsBinder` shares discovery and cleanup with
the existing combined binder. No new required dependency or default.

## 0.33.0 milestone (in development)

Fixed [minimal Hibernate L2 configuration](upgrade-guide.md#hibernate-l2-without-jcache)
on Boot 2, 3 and 4 when the JCache API is absent. Starter discovery now
preserves application-owned settings with or without Micrometer core.
Extended JCACHE still requires a `javax.cache.CacheManager` bean and now
reports that requirement during customization instead of failing to load
the manager type. No cache provider, runtime dependency or default changed.

## 0.32.0 milestone (in development)

Fixed startup on Boot 2 and 3 when `javax.cache:cache-api` is absent.
The [starter](upgrade-guide.md#optional-jcache) now selects core beans
without loading the JCache diagnostic factory, including in native
Spring Cache mode. No dependency scope or cache default changed.

Docker-enabled confidence workflows now require a fresh, passing result
for the test kit's mapped-port routing test. Local tests still opt in
with `HZ_TOOLKIT_TEST_IMAGE`. Historical release tests are unchanged.

## 0.31.0 milestone (in development)

Boot 2, 3 and 4 can configure [Hibernate L2 without Micrometer core](upgrade-guide.md#hibernate-l2-without-micrometer)
through starter discovery. The L2 customizer still respects application
settings. Collecting metrics still requires Micrometer.

The Boot 2 starter now supplies IDE metadata for five existing
`hazelcast.client.*` settings. No property names, runtime defaults or
binding precedence changed. See [configuration compatibility](configuration-compatibility.md).

## 0.30.0 milestone (in development)

Fixed client startup on Boot 2 and 3 when Micrometer core is absent.
Spring now skips the optional Near Cache metrics configuration before
loading its binder type, as on Boot 4. No mandatory dependency was added.
See [optional Micrometer core](upgrade-guide.md#optional-micrometer-core)
for the opt-in behavior and the 0.29.0 workaround.

## 0.29.0 milestone (in development)

Added [Maven starter verification](plan-0.29.0.md) for all three Boot
lines on Java 17 and Hazelcast 5.7.0. It checks the selected dependencies,
staged JARs and POMs, auto-configuration and application logging. No
published dependency or public API changes.

## 0.28.0 milestone (in development)

The Boot 2 starter now requests SLF4J 1.7.36 so its default Logback 1.2
binding can deliver events. **Compatibility change:** Boot 2
callers using SLF4J 2 methods through the starter must migrate before
upgrading. See [logging and direct dependencies](upgrade-guide.md#boot-2-logging).
Standalone modules retain their SLF4J 2 exports. Added logging checks
for staged Boot 2/3/4 consumers and a separate Boot 2 linkage rehearsal.

## 0.27.0 milestone (in development)

Added an [upgrade guide](upgrade-guide.md) and paired checks for Boot 2,
3 and 4 applications compiled once against published 0.17.0 and run
against both 0.17.0 and the staged toolkit on Hazelcast 5.7.0. Includes
an executable example of optional Compact scanner migration. No runtime
defaults, published dependencies or deprecation policy changed.

## 0.26.0 milestone (in development)

Added [passive Actuator HTTP tests](actuator-operations.md#passive-http-contract-tests)
on Boot 2, 3 and 4 for the diagnostic summary, health detail visibility,
readiness and liveness. No application dependencies, endpoint exposure
or health defaults changed.

## 0.25.0 milestone (in development)

Added [Micrometer contract checks](micrometer-compatibility.md) for Near
Cache and Hibernate metrics across Boot 2, 3 and 4. Tests cover exact
meter IDs, live readings and Near Cache ownership. No runtime meters,
configuration defaults or application dependencies changed.

## 0.24.0 milestone (in development)

Added [Spring configuration checks](configuration-compatibility.md) for
published and staged metadata, plus YAML binding and precedence tests on
Boot 2, 3 and 4. No application defaults or runtime dependencies changed.

## 0.23.0 milestone (in development)

Added a [Java API comparison](java-api-compatibility.md) against the published
0.17.0 binaries. This is a review tool, not a change to the published API,
runtime dependencies or compatibility policy.

## 0.22.0 milestone (in development)

The [Boot 4 listener experiment](plan-0.22.0.md) uses a generated candidate
index with the starter's Spring-managed registrar. Ordinary JVM discovery,
public configuration and supported runtime combinations remain unchanged.
This does not establish general native image support.

## 0.21.0 milestone (in development)

Added an isolated [Boot 4 AOT and native client experiment](aot-native-decision.md)
with staged artifacts, generated Compact and listener indexes, and Linux
smoke checks. No change to JVM support or published APIs.

## 0.20.0 milestone (in development)

Added test-only coverage for two named clients in one Boot 3 context.
The [C2 investigation](multi-cluster-decision.md) found ambiguous starter
selection and a collision between same-name Near Cache metrics. No new
starter configuration, published API or supported topology is introduced.

## 0.19.0 milestone (in development)

The same toolkit binaries now handle the 5.5.0 routing API and report
the effective client mode across Hazelcast 5.5.0, 5.6.0 and 5.7.0.
The default remains 5.7.0. Older runtimes require an application-level
version override. With `hazelcast-spring:5.6.0`, also apply the
[object extraction exclusion](compatibility-matrix.md#selecting-an-older-runtime).
The [consumer grid](plan-0.19.0.md) covers Boot 2, 3 and 4.

## 0.18.0 milestone (in development)

Central ZIPs omit checksums of detached signatures, retaining the signatures
and all payload checksums. Release checks cover the aggregate and individual
module archives and bind the upload to the verified ZIP digest.

The shared JCache factory uses the public Hazelcast member provider. It
continues to bind to the supplied instance even when the configured mode
differs. Applications need no configuration changes.
