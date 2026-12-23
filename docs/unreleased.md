# Unreleased Changes

These are development milestones, not a list of published artifacts.
When preparing a combined release, include all relevant entries since the
last version verified on Maven Central.

## 0.17.0 milestone (in development)

The [test-only artifact](../README.md#isolated-test-clusters) starts isolated
embedded or container-backed members. It is not a dependency of any starter.
The [passive Actuator endpoint](actuator-operations.md#passive-toolkit-diagnostics)
is disabled by default and requires separate exposure. Neither feature
requires changes to existing applications. Central verification expects
ten artifacts from this milestone and nine for older registered milestones.

## 0.16.0 milestone

Merged at `cd186fd`.

The [Compact configuration](../README.md#compact-scan-roots-and-serializer-beans)
accepts additional roots and resolves a unique Spring serializer bean.
Existing single-root and standalone constructor-based setups still work.
Check for duplicate type names and multiple beans of the declared serializer
class before upgrading. Boot 2, 3 and 4 share the same adapter.

[Topic listeners](../README.md#topic-listeners) support standard and reliable
topics. Select a reliable listener's loss and exception policies explicitly.
Test coverage includes mixed single/list-root client and member exchange,
Spring proxies, cleanup, context restart, reconnect and overwritten sequences.

## 0.15.0 milestone

Merged at `b1951ef`.

Boot 2, 3 and 4 support [client connection resilience](../README.md#client-connection-resilience)
through `hazelcast.toolkit.client.reconnect-mode` and
`hazelcast.toolkit.client.retry.*`. No migration is required. Omitted settings keep Hazelcast
defaults; ordered Java customizers still run last. A finite connection budget
limits both synchronous startup and subsequent reconnect cycles.

Verification covers YAML binding, invalid settings, unavailable startup,
member loss, full outage, readiness recovery, Near Cache invalidation,
listener delivery, automatic shutdown on retry exhaustion and explicit
shutdown during retries.

## 0.14.0 milestone

Merged at `7727353`. See the [release registry](release-registry.md) for historical preparation.

Boot 2, 3 and 4 now bind [client Near Cache rules](../README.md#declarative-client-near-cache)
before user customizers. The feature is off by default. Keep IMap names
separate from JCache and ReplicatedMap names because the client shares
rules by name. No changes are needed for existing Java customizers.

Verification covers YAML binding, member and external mode isolation,
two-client invalidation, TTL, idle expiry, metrics and same-name JCache behavior.
Snapshot consumers can be tested locally without Central credentials.

## 0.13.0 milestone

Merged at `5a86066`. The Spring Boot 4 starter now uses the Boot 4 runtime
and Hibernate 7. See [compatibility and verification](releases/v0.13.0.md).

## 0.12.3 milestone

Merged at `61b5169`. Includes the 0.12.2 work, routing, metrics, readiness
and validation changes. See [upgrade guidance](releases/v0.12.3.md).
