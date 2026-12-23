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
