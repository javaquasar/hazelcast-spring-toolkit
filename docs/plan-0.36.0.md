# 0.36.0 plan: configure member maps in YAML

**Status: implemented and [locally tested](upgrade-guide.md#0360-local-review), not released.** Base:
[PR #40](upgrade-guide.md#ci-confirmation-for-0350), main
`6a0e5501235d136918e0a2737d1868519dc7cffe`, `0.35.0-SNAPSHOT`.
This [development milestone](roadmap-to-1.0.md#0360--member-map-configuration)
does not change the [support matrix](compatibility-matrix.md).

### Contract refinements from implementation review

Exact declarations mean Hazelcast **base** names, not separate policies
for partition suffixes. A live TTL control checks that `orders.eu@eu`
inherits the `orders.eu` rule. Also, the validation boundary is Spring's
effective enumerable property source, not the original YAML syntax.
Boot 3/4 discard empty objects before binding. They cannot be treated
as profile overrides or rejected reliably. Use an explicit empty list
and check the [migration risks](upgrade-guide.md#member-map-configuration-in-0360).

## User outcome

An application running a toolkit-managed data member can expire old
orders and bound a separate lookup map without writing Java. A typo
must not silently leave data unbounded or apply a removal rule to a
different map. A client cannot set a remote map's retention policy.
Its Near Cache holds local copies only.

Configuration, not available in 0.35:

```yaml
hazelcast:
  toolkit:
    instance:
      mode: MEMBER
    member:
      maps:
        - name: orders.eu
          time-to-live-seconds: 300
          max-idle-seconds: 60
        - name: lookup
          eviction:
            size: 10000
            policy: LRU
```

Expiration and eviction can remove data from the cluster. Use this
example only with disposable data. Configure every data member
consistently before startup. Do not promise synchronized changes to
running members, durable deletion deadlines or a global size ceiling.

## Evidence and design decisions

The coordinator ran disposable Java 17 probes against the reviewed
0.35 CI stage, with normal auto-configuration and the Maven `with-core`
runtime graphs on Hazelcast 5.7.0. All 34 / 36 / 37 runtime JARs matched
the respective Boot 2.7.18 / 3.5.7 / 4.0.0 CI report by SHA-256.
Each application used its own isolated member. Convert these observations
to committed regression tests first:

1. Spring saw `member.maps.orders.time-to-live-seconds=2` under
   `hazelcast.toolkit`, but `findMapConfig("orders")` returned TTL 0.
   A negative TTL on a second map did not prevent startup. A control
   map configured by `HazelcastMemberConfigCustomizer` expired after
   setting TTL 2 while the orders entry was still readable. Retain the
   keyed form as a negative case; demonstrate the missing behavior with
   the proposed list before implementing it.
2. With the same instance name, `getOrCreateHazelcastInstance` returned
   the existing member and ignored a requested TTL of 7. A successful
   context start is not proof of applied configuration.
3. In a separate `YamlPropertySourceLoader` and `Binder` comparison
   on all three Boot lines, binding to a map changed `ord/ers` to
   `orders`, `orders-*` to `orders-`, `orders@eu` to `orderseu` and
   trimmed a padded name. `orders.eu` was lost without bracket syntax.
   List elements preserved the literal names. Use values, not keys, and
   validate before indexing. This also exposes duplicate declarations.
   See [Spring Boot binding rules](https://docs.spring.io/spring-boot/3.5/reference/features/external-config.html).
4. The public `MapConfig` and `EvictionConfig` methods needed here exist
   in Hazelcast 5.5.0, 5.6.0 and 5.7.0. With plain Java configuration
   on each version, both LRU and LFU emitted eviction events and removed
   a reported key. Each limited map retained one of 32 entries; the
   uncapped control kept 32. This establishes a feasible fixture, not a
   promised count or proof of toolkit YAML support.

## Binding and validation contract

| Input below `hazelcast.toolkit.member.maps` | Required behavior |
|---|---|
| Omitted or empty list | No new map configs. Keep existing startup, network defaults, customizers and instance reuse. |
| `[i].name` | Required, case-sensitive, unique. Accept only `[A-Za-z0-9][A-Za-z0-9._-]*` and reserve `default`. No trimming, internal prefixes, wildcards, partition suffixes, slash or whitespace. A dot is literal. |
| `[i].time-to-live-seconds` | Optional integer >= 0. Positive values expire after the last write, not the last read. |
| `[i].max-idle-seconds` | Optional integer, 0 or >= 2. Reject 1. Access refreshes idle time. |
| `[i].eviction` | When supplied require both a positive integer `size` and `policy` LRU or LFU. Fix `MaxSizePolicy.PER_NODE`. Reject partial blocks, unknown policies and alternate size units. |

Require at least one setting per record. Omission leaves that upstream
setting alone; an explicit zero disables the corresponding expiration.
With both limits enabled the first expiration condition wins. Capacity
is evaluated per partition; the policy samples candidates. Do not
guarantee victim order or an exact size. See [Hazelcast map memory management](https://docs.hazelcast.com/hazelcast/5.7/data-structures/managing-map-memory).

Bind the effective list once. A higher-priority profile replaces the
whole list; never merge records by index or name. Test this with actual
profile YAML, including a shorter override and a malformed winning list.
Reject a keyed object, non-record elements, empty or unknown settings,
bad scalar types, overflow and negative values. Test the original strings
from the binding probe as both property keys and explicit name values.
Scope strict binding to this subtree. Check for supplied but unbound input
as well as unknown fields, without rejecting valid shadowed profiles.
Prove this across Boot lines before committing to a binder strategy.
Report the property path, index and field where available, including both
indices for duplicates. Do not dump the environment. Validate the entire
list before applying any entry or starting a toolkit instance.

## Ownership and precedence

- Allow nonempty declarations only for a toolkit-created, non-lite
  `MEMBER`. Reject `CLIENT`, `NONE`, lite members, an application-provided
  instance or replacement factory with an actionable error. Check before
  toolkit creation or connection, even when a conditional bean backs off.
  Do not claim control over an application's own earlier startup.
  Keep Boot 3 C2's existing rejection of the whole `member` subtree.
- Build a fresh `MapConfig` per name per invocation. Apply after Compact
  setup, before **all** ordered member customizers. Customizers can edit
  or replace an exact config; do not reapply YAML afterwards. Retain final
  network validation and check the final member is still a data member.
  Test highest-priority customizers, explicit replacement, a programmatic
  wildcard, an exact match and an unmatched map. Leave pattern resolution
  to Hazelcast; do not merge settings from different declarations.
- With maps requested, use create-only startup even for a name supplied
  by a customizer. Prove `newHazelcastInstance` rejects a name collision
  without adopting, modifying or closing the first member. Test concurrent
  starts and cleanup on all three versions. A lookup followed by
  `getOrCreate` is not sufficient. If uniqueness cannot be enforced,
  block named opt-in pending review. Keep legacy reuse without maps.

No client Near Cache changes, public builder redesign, dynamic updates,
new dependencies, MapStore, backups, indexes, serialization options,
distributed locks or multi-cluster expansion. Keep Java customizers as
the escape hatch for advanced settings.

## Implementation sequence

1. **Regression and runtime.** At implementation start set
   `0.36.0-SNAPSHOT` in `gradle.properties` and open the
   [unreleased notes](unreleased.md). In `toolkit-runtime` add an
   empty-by-default list on `HzToolkitProperties.Member` and a separate
   element type, not `NearCacheProperties`. Separate validation and
   conversion from member creation. Preserve all `HazelcastMemberFactory`
   constructors and overloads. Prefer a named factory path to an
   ambiguous overload. Test repeated builds for shared mutable state.
2. **Spring startup.** Wire the managed factory in Boot 2 and 3
   `HazelcastToolkitBeans` and Boot 4 `HazelcastToolkitAutoConfiguration`.
   Cover JCache present and absent. Share binding fixtures in
   `toolkit-spring-common` following `NearCacheBindingTestSupport`.
   Exercise normal discovery, not just direct factory calls. For every
   invalid case assert the specific diagnostic and zero toolkit starts
   with a creation spy. A connection timeout is a test failure.
3. **Metadata and compatibility.** Update runtime
   `META-INF/spring-configuration-metadata.json`,
   `gradle/configuration-contract.json` and `SpringConfigurationMetadataTest`.
   Describe the list type and maintain a distinct entry-field inventory;
   do not repurpose Near Cache `mapEntryFields`. In
   `scripts/metadata_report.py`, `reviewed` currently checks the common
   runtime inventory against both JARs. Add candidate-only requirements,
   leaving published 0.17.0 intact. Reject missing or mistyped candidate
   entries and regressions in shared keys with negative fixtures. Compile
   callers against 0.35 and run them unchanged on the candidate.
4. **Consumers and documentation.** Add four named tests to the shared
   `gradle/consumer-tests` suite and enforce their presence in
   `gradle/consumer-compatibility.gradle`. Include one runnable opt-in
   Boot 3 example, link the same YAML from Boot 2 and 4 instructions and
   document identical configuration across members, profile replacement,
   customizer precedence, collisions and removal risks in the upgrade
   guide. Leave example defaults unchanged.

## Behavioral proof

Use a fresh loopback member per scenario, discovery disabled, a unique
cluster and instance name, isolated ports, bounded waits and cleanup in
`finally`. Verify effective configuration, initial writes and reads on
both member and uncached client. Register keyed event observation before
writing. Repeat focused live tests three times. No sleeps as assertions.

| Required staged case | Pass condition |
|---|---|
| TTL | Idle disabled. Keep reading the key. Observe its expiration event and eventual absence on both paths; an unlimited sibling map retains its value. |
| Idle | TTL disabled. Keep a sibling key active beyond the idle window. Do not poll the idle key, even via `containsKey`, until its expiration event. Only that key disappears. |
| LRU capacity | Disable both timers. Require an eviction event for an inserted key, absence of that key and an intact uncapped control. |
| LFU capacity | Repeat the capacity proof independently with LFU; verify the effective policy, not which key the sampler selects. |

For capacity use one member, 271 partitions, `PER_NODE` size 271 and
32 distinct integers mapping to partition 0 via `PartitionService`.
Bound the key search at 100,000 candidates. No overwrites or manual
removals. The planning probe saw events within five seconds; use a
bounded CI deadline and report partition, observed events and counts
on failure. Do not turn that timing into a product guarantee.

Separately extend the existing Boot 3 declarative Near Cache integration
coverage. Prove a cached hit, then local expiration or eviction while
the member and an uncached client still read the original value and the
member configuration is unchanged. Do not count this as a staged TTL test.

## Verification and stop conditions

Run on Java 17 after implementation. Use Bash from the repository root
with Docker, Python 3.11+ and the existing CI tools:

```bash
set -euo pipefail
./gradlew :toolkit-runtime:test :toolkit-spring-common:test :toolkit-spring-boot{2,3,4}:test metadataFixtures
./gradlew clean stageCompatibility -PreleaseVersion=0.36.0-SNAPSHOT --no-build-cache
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew metadataReport "-PexpectedManifestDigest=$digest" -PreleaseVersion=0.36.0-SNAPSHOT -PapiPython=python3
for boot in 2 3 4; do
  for hz in 5.7.0 5.6.0 5.5.0; do
    echo "$digest  build/consumer-manifest.json" | sha256sum --check
    args=()
    if [[ "$hz" != 5.7.0 ]]; then args+=("-PconsumerHazelcastVersion=$hz"); fi
    ./gradlew ":example-spring-boot$boot:qualifyConsumer" -PreleaseVersion=0.36.0-SNAPSHOT \
      -PusePublishedToolkit=true -PtoolkitStagingRepo=build/development-repo \
      -PverifyConsumer=true -PapiPython=python3 "${args[@]}" --rerun-tasks
    # Archive each cell's XML before the next invocation replaces it.
    mkdir -p "build/map-results/$boot/$hz"
    cp -R "example-spring-boot$boot/build/test-results" "build/map-results/$boot/$hz/"
  done
done
git diff --check
```

- Inspect fresh XML, resolved versions, toolkit origins and manifest
  digest for every [workflow cell](../.github/workflows/hazelcast-compatibility.yml).
  Preserve 138 existing staged cases. Four new tests per cell add 36,
  targeting at least 17 / 25 / 16 per Hazelcast line, 174 total.
  Reject missing, duplicate, skipped or failed mandatory cases regardless
  of totals. Retain the 5.6.0 extraction exclusion only where required
  with `hazelcast-spring`.
- Retain the [0.35 verification gates](plan-0.35.0.md#d-staged-evidence-and-decision)
  and [reviewed baseline](upgrade-guide.md#ci-confirmation-for-0350):
  full build, HTTP, Docker, API and metadata, frozen upgrades, logging,
  Boot 4 AOT and Linux native checks. Keep all 26 Maven builds and 132
  expected outcomes as 5.7 controls, not evidence for the older lines.
  Require both CI workflows and their container proofs on the reviewed
  head before merge. Record skips and infrastructure blockers separately.
- Stop for any misdirected rule, ignored malformed configuration, partial
  startup, instance adoption, unexplained removal or incomplete matrix.
  Keep the reproducer and revisit the contract before exposing the option.

## Delegation

Planning used two read-only reviews of the same base: `gpt-6.3-astra`
high for architecture and compatibility and `gpt-6.2-sol` medium for
test design. The coordinator ran the binding, member and eviction
experiments and chose the list contract. Token usage is unknown.

For implementation follow the [multi-agent plan](multi-agent-plan.md).
The coordinator owns the public contract, production wiring, shared build
files, metadata checks, Gradle and final evidence. After freezing the
contract, assign at most two `gpt-6.2-sol` medium workers: one for
runtime and Spring test sources, one for staged consumer Java tests.
Request focused diffs, failing cases and remaining risks, not raw logs.
Then use an independent `gpt-6.3-astra` high reviewer for name safety,
ownership, compatibility and missing coverage. On a later PR use one
read-only `gpt-6.2-sol` low GitHub monitor pinned to its head SHA.
No release refs, registry edits, signing or publication.

Implementation used two read-only coverage checks (`gpt-6.2-sol` medium),
then two `gpt-6.2-sol` high developers for Spring fixtures and consumer
Java tests. An independent `gpt-6.3-astra` high reviewer identified the
empty-profile and partition-suffix cases above and requested stronger
collision checks. The coordinator added those controls and owned the
runtime, binding guard, metadata, verification and documentation.
See the [local evidence](upgrade-guide.md#0360-local-review). Token
usage is unknown.
