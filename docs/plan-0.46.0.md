# 0.46.0 plan: Compact serializers in Spring context hierarchies

**Status: merged in [PR #51](upgrade-guide.md#ci-confirmation-for-0460), not released.** Base:
[PR #50](upgrade-guide.md#ci-confirmation-for-0450), main
`fb84b4df54416797c1f5334633252201d403f4d3`.
[Roadmap](roadmap-to-1.0.md#0460--compact-serializers-in-spring-context-hierarchies)
| [Serializer contract](../README.md#compact-scan-roots-and-serializer-beans)
| [Compatibility matrix](compatibility-matrix.md)

## Consumer outcome

A parent Spring context provides a lazy serializer for strings. A child
needs only its own order serializer to configure a Hazelcast client or
member. Today, looking up the order serializer can create the string
serializer and fail if its dependencies are unavailable. When Spring
already knows the value types are incompatible, the parent supplier
should never run. A compatible parent serializer must remain available.

Prioritize this reproducible failure over new serialization features.
No change to the annotation, scan roots, wire names, formats, public
Java API, properties, dependencies or supported combinations. No
promise that every lazy bean stays dormant: raw interfaces and unknown
types can require inspection of a live instance. Do not change
non-Spring registration, customizer order, multi-cluster support or AOT.

## Baseline experiment

The [resolver](../toolkit-spring-common/src/main/java/io/github/javaquasar/hazelcast/toolkit/spring/compact/SpringCompactSerializerResolver.java)
enumerates visible names including ancestors but checks for a bean
definition only in the starting factory. For an interface-typed bean
in a parent the concrete class check is inconclusive, and the generic
check is skipped. The subsequent `getBean` calls the unrelated supplier.
The [existing lazy control](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/compact/ManagedCompactTestSupport.java)
puts both candidates in the same context.

Reproduced with JShell 17.0.12 on the local 0.45 stage. All 350 files
matched manifest SHA-256
`66b5426de2fd61078f8c1f75570171da7bf9b9234e2e3317c209c621ee4d4681`.
Each probe used JARs checked against that cell's first-start
`runtime.json`. Boot / Spring Beans pairs were 2.7.18 / 5.3.31,
3.5.7 / 6.2.12 and 4.0.0 / 7.0.1, each with Hazelcast 5.5.0, 5.6.0
and 5.7.0.

1. Create a fresh `DefaultListableBeanFactory` with a lazy
   `RootBeanDefinition` named `irrelevant`. Use the interface
   `CompactSerializer` and set its target type with
   `ResolvableType.forClassWithGenerics(CompactSerializer.class, String.class)`.
   Have its supplier increment a counter and throw `IllegalStateException`.
2. Add zero, one or two child factories in a chain. In the last factory
   register a singleton `S implements CompactSerializer<Integer>` named
   `match`. For the shadowing control name it `irrelevant` instead.
3. Call `new SpringCompactSerializerResolver(last).resolve(S.class)`.
   Check object identity, exception and supplier count independently.

| Location of lazy definition | Observed in all nine cells | Required after fix |
|---|---|---|
| Same factory | Exact singleton, zero calls | Unchanged |
| Parent | `BeanCreationException`, one call | Exact singleton, zero calls |
| Grandparent | `BeanCreationException`, one call | Exact singleton, zero calls |
| Parent hidden by same-name child | Exact singleton, zero calls | Unchanged |

These 36 observations test lookup only. They are not Boot startup,
cluster, serialization or post-fix results. No data loss was observed
or inferred.

## Delivery sequence

### 1. Capture the failure through the managed factories

Extend `ManagedCompactTestSupport` through the existing Boot 2, 3 and 4
subclasses. Refresh a parent with the throwing lazy definition, then
a child with property binding, starter configuration and a managed
`InjectedSerializer` for the scanned `Value`. Use mode `none` and set
the scan root for both factories. Do not start a cluster for lookup.

- Test `createClientConfig` and `createMemberConfig` in independent
  contexts so a client failure cannot hide the member result. Verify
  zero calls before configuration, after configuration and after close.
  Prove the intended serializer was actually used, not just that no
  exception escaped. Close children before parents.
- Run against the unchanged resolver first. Require the unexpected
  supplier call and its cause, not a generic context failure. Preserve
  the single-context control. If either path does not reproduce, trace
  the injected factory and scan inputs before changing production code.

### 2. Read metadata from the visible definition

Limit production changes to `SpringCompactSerializerResolver`. Keep
Spring's existing name enumeration, non-eager type lookup and final
lookup through the original factory. Only the metadata lookup needs
to follow the hierarchy.

- Find the nearest local owner of each visible name, including through
  an empty intermediate factory. Use Spring's public hierarchy and
  configurable factory interfaces. Stop at a local singleton even
  without a definition; never borrow a hidden ancestor's metadata.
- Apply the current generic exclusion rule only when the owner exposes
  a usable merged definition and the requested type is known. For an
  opaque factory or unresolved declaration retain existing candidate
  inspection. Do not initialize a bean to discover its metadata, cache
  factories across lookups, or catch and suppress creation exceptions.
- Keep target-class matching and return the actual managed proxy.
  A matching parent alone wins; distinct matching parent and child
  names still fail with both names even with `@Primary`. No matches
  still allow the existing constructor fallback.

Add controls for a grandparent, a child singleton hiding a mismatched
parent definition, a child definition hiding a matching parent, a
parent-only advised interface proxy and a raw candidate. Assert advice
runs. Check cross-level ambiguity, failure of a genuinely matching
supplier, and fallback with only incompatible candidates. A first-match
shortcut or ignoring all parent beans must fail these controls.

### 3. Prove the packaged behavior

Add `CompactHierarchyCompatibilityTest` under
[shared consumer tests](../gradle/consumer-tests/java) with isolated
scan roots. Use the packaged starter and binding, not a replacement
resolver. Keep the throwing parent and a positive managed control in
each case. Require these exact methods in every Gradle cell:

- `clientSkipsUnrelatedParent()`
- `memberSkipsUnrelatedParent()`

Extend the [consumer verifier](../gradle/consumer-compatibility.gradle)
to check fully qualified class, method names, counts and current-run
reports alongside existing checks. Reject missing, duplicate, skipped,
failed or stale cases; prove rejection with copied report mutations.
First verify failure against the 0.45 stage. With no other test changes,
expect 36 / 44 / 33 tests for Boot 2 / 3 / 4 per Hazelcast version,
339 total. Counts alone are insufficient. Keep the 28 pinned example
inputs intact. Existing round trips cover wire interoperability; these
new tests cover configuration only.

### 4. Verification and documentation

At implementation time set `0.46.0-SNAPSHOT`, update unreleased notes,
the upgrade guide, compatibility matrix and README. Show a parent and
child example linked to the executable tests. Explain when precise
return types avoid initialization and why a raw declaration may not.
Do not prescribe a migration or advertise general lazy startup.

Proposed commands after adding the tests, with Java 17 and Bash:

```bash
set -euo pipefail
for boot in 2 3 4; do
  ./gradlew ":toolkit-spring-boot$boot:test" --tests "*Boot${boot}ManagedCompactTest" --rerun
done
./gradlew :toolkit-runtime:test --tests '*CompactClientConfigSupportTest' \
  --tests '*CompactClientMemberRoundTripTest' --rerun
./gradlew :toolkit-spring-common:test :toolkit-spring-boot2:test \
  :toolkit-spring-boot3:test :toolkit-spring-boot4:test
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
python3 -B scripts/check_meter_tests.py
python3 -B scripts/check_http_tests.py
git diff --check
```

Archive reports before cleaning. Run the [staging and nine-cell loop](plan-0.40.0.md#4-verification-and-stop-conditions)
with `0.46.0-SNAPSHOT` and a dedicated result directory. Verify one
manifest throughout and retain XML, runtime inventories and logging
evidence. Compare the ten module payloads, API and configuration metadata
against 0.45. Require the 29 Maven variants on 5.7.0 and automatic
Compatibility and Integration Tests on the reviewed PR head, including
upgrade, Docker, HTTP, tracing, JMH and both native builds with comparison.

Stop for a shadowed bean lookup, lost proxy advice, hidden ambiguity,
swallowed failure, changed wire or public contract, or missing evidence.
Report blocked and skipped checks separately. No tag or publication.

## Delegation and follow-up

Two read-only `gpt-6.2-sol` medium agents inspected Compact discovery
and cache configuration independently. The coordinator verified the
stage, ran the probes and selected the scope. Token usage is unknown.

For implementation, assign one worker the shared starter tests and
another the packaged fixture. The coordinator owns the resolver,
Gradle verifier, documentation and all Gradle executions. Request
independent review of shadowing, proxy matching and fallback before
merge. Follow the [multi-agent plan](multi-agent-plan.md) for models,
handoffs and read-only GitHub monitoring.

Defer the Near Cache question: an invalid eviction enum might fail
property binding even when the rules will not be applied. Reproduce
with eager disabled-client, member and enabled-client contexts and
valid controls before deciding whether documentation alone is enough.
Do not change binding behavior in this milestone.

## Local implementation evidence

Two `gpt-6.2-sol` high workers wrote the shared starter tests and the
packaged fixture separately. The coordinator integrated the fixtures,
changed the resolver and verifier, and ran all builds. Independent
`gpt-6.3-astra` high review caught a bounded wildcard regression, a
gap in the constructor fallback test and missing XML counter checks.
Token usage is unknown.

Before the fix, each Boot suite failed three cases: client, member
and grandparent lookup. Both packaged cases also failed on 0.45
with Boot 3 and Hazelcast 5.7.0. Each stack trace identified the
unexpected lazy supplier call.

Comparing resolved classes alone discarded a compatible parent proxy
declared as `CompactSerializer<? extends Record>` on all three Boot
lines. Accepting only literal class arguments then broke inherited
bindings in five cases per line. A separate probe reproduced loss of
the proxy candidate through `GenericBase<? extends Record>`.
The final resolver compares Spring's generic declarations using
`isAssignableFrom` and leaves unresolved metadata to live inspection.
Re-review found no remaining blocker.

All 53 focused tests passed without skips: 15 per Boot line, seven
registration tests and one client/member round trip. The final stage
has 350 verified files, manifest SHA-256
`0a95af18d1c7e8b3ae7bb3304fb0e6a71b534b54e930c8424425b0ba3c4f0e50`.
Of 163 classes across ten main JARs, only
`SpringCompactSerializerResolver.class` changed versus 0.45. All 28
pinned example inputs matched. The API report against 0.17.0 showed
no binary risks; the metadata report had no blocking findings.

The final Gradle consumer matrix passed 339 tests without skips
(36 / 44 / 33 on each Hazelcast line). Each cell had both named cases
and a marker matching its logging run and stage. The verifier rejected
nine report mutations: missing, duplicate, skipped, failed or stale
cases and inconsistent tests, errors, failures or skipped counters.
Direct checks on the three 5.7.0 first-start classpaths returned the
registered object in all 12 concrete and wildcard cases.

The public signatures and JVM descriptors of the changed class match
0.45 (`javap -public -s`). All 29 Maven variants passed: 41 / 53 / 41
launches on Boot 2 / 3 / 4. The three reports matched the same run
and final manifest. Intermediate stages were excluded.

The full Java 17 build passed with 1,034 tests and zero skips in
module and example reports, including 78 HTTP and ten tracing tests.
The meter and HTTP contract checks and the Docker mapped-address and
single-member routing case passed. Focused tests overlap these counts.
[Same-head CI](upgrade-guide.md#ci-confirmation-for-0460) passed all 32
checks including the independent native comparison. No publication.
