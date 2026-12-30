# 0.47.0 plan: Near Cache binding and map selection

**Status: merged in [PR #52](upgrade-guide.md#ci-confirmation-for-0470), not released.** Base:
[PR #51](upgrade-guide.md#ci-confirmation-for-0460), main
`05ecb9a2d106645e8edd6088aff541020524dff6`.
[Roadmap](roadmap-to-1.0.md#0470--near-cache-binding-and-map-selection)
| [Current YAML example](../README.md#declarative-client-near-cache)
| [Compatibility matrix](compatibility-matrix.md)

## Consumer outcome

A service shares a configuration file between clients and members.
Turning off Near Cache does not let the application start with a
misspelled eviction enum. Conversely a valid file can start successfully
and silently miss an entire family of maps if Spring strips a wildcard.
A maintainer needs to know **which phase failed** and **which map gets
a local cache**, without debugging the client or changing a cluster.

Resolve the [0.46 follow-up](plan-0.46.0.md#delegation-and-follow-up)
with a tested configuration contract and a runnable example. Keep
strict conversion: a disabled switch controls application, not whether
the shared properties object can be populated. Do not mask invalid
fields, weaken the enum into a string, reconstruct lost characters,
change matcher semantics or introduce another binder. No production
code change is planned. Reopen scope if a supported input fails.

## Baseline experiment

On Java 17, verified all 350 files in the local 0.46 stage against
manifest SHA-256
`0a95af18d1c7e8b3ae7bb3304fb0e6a71b534b54e930c8424425b0ba3c4f0e50`.
Reconstructed each first-start classpath from its `runtime.json` JAR
hashes. Boot / Spring Beans: 2.7.18 / 5.3.31, 3.5.7 / 6.2.12 and
4.0.0 / 7.0.1, each with Hazelcast 5.5.0, 5.6.0 and 5.7.0.

1. For each case create a fresh `AnnotationConfigApplicationContext`
   with `@EnableAutoConfiguration`. Keep `hzToolkitProperties` and
   infrastructure eager, defer other application beans and close the
   context after use. This exercises conversion on refresh without
   opening sockets. Select the starter through Boot discovery: directly
   registering a JCache configuration on a minimal classpath produced
   an unrelated missing `SpringManagedContext` in an exploratory run.
2. In a map property source set `hazelcast.toolkit.instance.mode`,
   `hazelcast.toolkit.near-cache.enabled` and the policy and TTL of
   `maps.users`. After refresh build the selected configuration through
   the managed client or member factory. Record the phase and cause.
3. Separately load the YAML below through `YamlPropertySourceLoader`
   with client mode and caching enabled. Repeat with only the first
   key changed to `"orders-*"`. Inspect bound keys and the effective
   `ClientConfig.getNearCacheConfig(name)`, not just the input map.

| Input | Disabled client | Enabled client | Member, rules enabled |
|---|---|---|---|
| `BOGUS`, TTL 60 | Bind failure | Bind failure | Bind failure |
| `LRU`, TTL 60 | No rule | `users` configured | No member Near Cache |
| `LRU`, TTL -1 | No rule | Configuration failure | No member Near Cache |

All conversion failures named
`hazelcast.toolkit.near-cache.maps.users.eviction.policy`.
The negative integer bound successfully; only applying the enabled
client rule rejected
`hazelcast.toolkit.near-cache.maps[users].time-to-live-seconds`.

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

| Lookup | Bracketed first key | Quotes only on first key |
|---|---|---|
| `orders-us-1` | 60 seconds | No match |
| `orders-eu-1` | 30 seconds | 30 seconds |
| `orders-eu-live` | 5 seconds | 5 seconds |
| `other` | No match | No match |

With quotes alone the bound key was `orders-`, not `orders-*`.
The same nine property cases and two YAML runs agreed across all
nine classpaths (99 observations). This is evidence for binding and
configuration lookup only. It does not show real hits, TTL expiry,
invalidation or a full eager application startup. Do not promise
that future binders will normalize malformed keys the same way.

## Delivery sequence

### 1. Separate conversion and application

Extend [NearCacheBindingTestSupport](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/NearCacheBindingTestSupport.java)
and its three existing Boot subclasses. Today all definitions are
made lazy and all policies are valid. Keep those controls. Exercise
the table above with eager property binding and no instance creation.
Do not mark the properties bean lazy or fetch it after a failed refresh.

- Verify the nested binding cause and structured property path, not
  platform-specific wording. Include a healthy twin of each failure.
  Count factory/customizer calls to rule out a connection failure.
- For a disabled client, show that a customizer still sees no toolkit
  rule and can add its own. For an enabled client verify the bound TTL
  before the first customizer and its final override. For members,
  inspect the member map configuration and prove no client call.
- Preserve the existing runtime checks in
  [NearCacheConfigurer](../toolkit-runtime/src/main/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/internal/NearCacheConfigurer.java).
  No rule rewrite, broad exception handling, environment enumeration,
  property-value logging or speculative warning for names ending in a
  hyphen. Such names can be intentional.

### 2. Qualify the packaged starter

Add `NearCacheCompatibilityTest` under
[shared consumer tests](../gradle/consumer-tests/java). Use the packaged
starter, its bound properties and actual factory. Do not construct the
rules in Java or replace the matcher. Reuse the documented YAML from
one tested fixture or check the snippet for drift.

- `bracketedRulesSelectExpectedMaps()`: verify the three bound keys,
  broad and specific matches, exact override and unmatched control.
  Change the broad TTL and prove the other two rules are independent.
  Reproduce the quotes-only mistake as a diagnostic, not a new contract
  for malformed input.
- `wildcardReadHitsOnlyMatchingMap()`: start a uniquely named loopback
  member on an allocated port with discovery disabled. Connect only
  the test client with bounded retries. Seed identical values in
  `orders-us-1` and `other` through the member. Warm the client, capture
  a hit baseline and require a subsequent correct read to increase
  the matched map's local Near Cache hits. The other map must return
  the correct value without a Near Cache. Establish how each provider
  reports an absent cache before deciding the assertion. Do not infer
  a hit from timing or repeated equality. Close owned instances even
  on failure. No global shutdown, fixed sleeps or public endpoints.

Use the existing Boot 3 live integration test for expiry and
invalidation. Do not expand coverage claims to JCache, ReplicatedMap,
multiple clients, member-side caching or mixed-version clusters.

Extend the [Gradle verifier](../gradle/consumer-compatibility.gradle)
to require both exact method names, correct class, suite counters,
zero skips and a fresh run marker tied to the logging report. Reject
missing, duplicate, stale and failed evidence. First run the supported
fixture on 0.46. Mutate the YAML by removing the brackets and prove
the broad-match assertion fails. Remove the rule and prove the hit
test fails. Restore the fixture before qualification. No production
regression is required for a documentation and test correction.

### 3. Documentation and gates

At implementation time set `0.47.0-SNAPSHOT`. Replace the ambiguous
README wording about ignoring disabled rules. Explain the two failure
phases, give the tested YAML and show how to inspect an effective map
and local hits. Add a troubleshooting note, upgrade guidance, matrix
scope and unreleased entry. No API, metadata, dependency, default or
wire change. Keep the 28 pinned example inputs untouched.

Proposed commands on Java 17 with Bash and Docker:

```bash
set -euo pipefail
./gradlew :toolkit-runtime:test --tests '*NearCacheConfigurationTest' \
  --tests '*SpringConfigurationMetadataTest' --rerun
for boot in 2 3 4; do
  ./gradlew ":toolkit-spring-boot$boot:test" --tests "*Boot${boot}NearCacheBindingTest" --rerun
done
./gradlew :toolkit-spring-boot3:test --tests '*DeclarativeNearCacheIntegrationTest' --rerun
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
python3 -B scripts/check_meter_tests.py
python3 -B scripts/check_http_tests.py
git diff --check
```

Archive reports before cleaning. Run the [staging and nine-cell loop](plan-0.40.0.md#4-verification-and-stop-conditions)
with `0.47.0-SNAPSHOT` and a dedicated result directory. Require one
verified manifest, the expected runtime origins, both named cases
and unchanged existing coverage. With exactly two additions per cell
expect 38 / 46 / 35 tests per Hazelcast line (357 total). Compare all
ten main JAR payloads, API and configuration metadata with 0.46.
Run all 29 Maven variants on 5.7.0. Require same-head Compatibility
and Integration Tests including Docker, tracing, JMH, upgrades, AOT
and native comparison. This milestone does not authorize publication.

Stop if valid controls fail, binding errors are hidden, a customizer
is bypassed, an unmatched map gains a cache, the live hit cannot be
demonstrated or a negative control passes. Investigate provider-specific
differences rather than relaxing assertions. Report blocked, failed
and skipped cases separately.

## Delegation

Two read-only `gpt-6.2-sol` medium agents inspected binding and API
constraints, and independently reviewed consumer and live coverage.
The coordinator verified the stage and ran the baseline probes.
Token usage is unknown.

Two `gpt-6.2-sol` medium workers implemented the shared starter tests
and packaged fixture separately. The coordinator integrated the tests,
updated Gradle and the documentation and ran all local verification.
Independent `gpt-6.3-astra` high review caught the client naming issue,
possible documentation drift, mixed run markers and unnecessary factory
proxies. The final tests use the documented instance-name property,
load YAML from the README and guard against unexpected instance startup
without intercepting factory methods. Follow the
[multi-agent plan](multi-agent-plan.md) for read-only GitHub monitoring.

## Local implementation evidence

The initial live fixture set its client name in a customizer. The
factory applied its naming policy afterwards, so the name assertion
failed before the hit check. With the normal client property, both
cases passed on the 0.46 stage (Boot 3 / Hazelcast 5.7.0).

Two negative controls used separate copies of the example. With only
quotes around the broad key, the selection test found no rule for
`orders-us-1`. Removing the broad rule entirely failed the live check
because the client had no Near Cache statistics for that map. Neither
experiment requires a particular normalized spelling for invalid input.

All 52 focused tests passed without skips, including nine new binding
and application cases per starter. The 0.47 stage has 350 verified
files, manifest SHA-256
`a5841e5ebbc631d444cc70c6b972cce7bcd1f1675cb6e7cb1a9d68162173fd91`.
All entries in the ten main JARs, including 163 classes, matched 0.46.
The 28 pinned example inputs are unchanged. Comparison with published
0.17.0 reported no binary risks and no blocking metadata findings.

On Boot 3 / Hazelcast 5.7.0 the verifier rejected 12 Near Cache report
mutations, including a mixed stale/current marker, and all nine previous
Compact hierarchy mutations. The Gradle check requires the exact two
test names, suite identity, counters and a single current run marker.

All 357 Gradle consumer tests passed without skips (38 / 46 / 35
per Hazelcast line). Each of the nine cells recorded both the YAML
selection and live IMap cases against the same manifest, with its run
marker matching the logging report. The live client recorded a local
hit for `orders-us-1` and no Near Cache statistics for `other`.
All 29 Maven variants passed (41 / 53 / 41 launches); the three Maven
reports matched one run and the same stage. The live wildcard cases
belong to the Gradle matrix, not the Maven smoke tests.

The Java 17 build passed 1,061 tests without skips in the module and
example reports, including 78 HTTP and ten tracing cases. Focused
tests overlap this total. The meter and HTTP contract checkers and
the Docker mapped-address and single-member routing case passed.
[Same-head CI](upgrade-guide.md#ci-confirmation-for-0470) passed all
32 checks. No release or publication was performed.
