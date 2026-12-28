# 0.34.0 plan: optional Spring JCache adapter and live IMap metrics

**Status: merged in PR #39, not released.** See the
[CI results](upgrade-guide.md#ci-confirmation-for-0340).
Base: [PR #38](upgrade-guide.md#ci-confirmation-for-0330),
`8c7df0a0e8b6769b7b05c6f1b72bcc79823d61d1` on main. The candidate is
`0.34.0-SNAPSHOT`. See the [local review](upgrade-guide.md#0340-local-review).
This is a
[development milestone](roadmap-to-1.0.md#0340--optional-spring-adapter-and-imap-metrics),
not a release request.

## Decision

1. **Fix startup first.** A client application with the JCache API but
   without Spring's optional JCache adapter must be able to start.
   Keep the underlying JCache manager. Boot 3 can hit this failure
   without requesting caching or declaring either dependency directly.
2. **Make the IMap metrics opt-in effective.** When the JCache API itself
   is absent, a client with Micrometer core and
   `hazelcast.toolkit.metrics.enabled=true` should still expose the
   existing IMap Near Cache series. Do not require Spring Cache or a
   JCache provider to observe an IMap.

These are opposite classpaths. A successful context is not evidence of
meter registration, and a working native cache is not evidence that
default startup works. Review A and B independently. If B requires a
breaking API change, defer B rather than holding A or changing the
published contract.

## Baseline experiment

Local Windows runs used Java 17, Maven 3.9.11 and the verified
[0.33 CI stage](upgrade-guide.md#ci-confirmation-for-0330), not a new
build or a Central release. The PR head and main merge have the same
Git tree. These observations do not date the introduction of either bug.

1. Use the [consumer POM](../experiments/maven-consumer/pom.xml) with
   `bootN,with-micrometer` and either `without-jcache` or `with-jcache`.
   Keep Hazelcast and Hazelcast Spring at 5.7.0. Use a private Maven
   repository per Boot line, independent build directories and
   [graph checks](../experiments/maven-consumer/graph.py) on compile
   and runtime paths. Verify that both `javax.cache.Cache` and
   `javax.cache.CacheManager` load only on the API-present paths.
   None of the six graphs includes `spring-context-support`.
2. In a fresh JVM use normal [starter discovery](../experiments/maven-consumer/src/main/java/smoke/StarterProbe.java),
   no exclusions, a unique cluster, loopback member on port zero and
   an application-supplied real client connected to that member.
   Configure a Near Cache for `orders`, seed one key from the member,
   then read and check the value through the client before context startup.
   Set the metrics include list to `orders`. Verify client identity,
   effective metrics flag and filter. Leave L2 off.
3. Bind the discovered Micrometer binders to a fresh `SimpleMeterRegistry`.
   Sample the client's local Near Cache hits and the function counter
   `hazelcast.toolkit.near.cache.hits{cache=orders,kind=imap}`.
   Repeat five value-checked reads without writes and sample both again.
   Close the context, registry, client and member even on failure.

| Boot | Micrometer core | Runtime JARs without / with API | Default mode, API present, metrics on | Native mode, API present, metrics on |
|---|---|---:|---|---|
| 2.7.18 | 1.9.17 | 33 / 34 | Startup failed | Counter 0 to 5 |
| 3.5.7 | 1.15.5 | 35 / 36 | Startup failed | Counter 0 to 5 |
| 4.0.0 | 1.16.0 | 36 / 37 | Counter 0 to 5 | Counter 0 to 5 |

**Without the API**, all three lines started in default and native
Spring Cache modes with metrics enabled. In all six JVMs client hits
rose from 0 to 5 but no binder or counter was present. Three native
controls with metrics explicitly off had the same hits and correctly
had no counter. All four successful API-present runs had exactly
`hazelcastNearCacheMetricsBinder` and matched the live statistics.

**With the API**, the two default-mode failures were
`NoClassDefFoundError: org/springframework/cache/jcache/JCacheCacheManager`
caused by `ClassNotFoundException` during creation of `springCacheManager`.
The existing API-present starter probes normally exclude toolkit JCache
configuration for a proxy instance. The [0.33 follow-up](plan-0.33.0.md#separate-follow-up)
also identified that the API-absent probes left metrics unset.

**Two additional Boot 3 controls:** resolve the POM with only `boot3`,
no direct JCache dependency, no Micrometer core and no metrics setting.
The [starter](../toolkit-spring-boot3/build.gradle) brings in
`javax.cache:cache-api:1.1.1` at runtime. The default failed identically.
With only `hazelcast.toolkit.spring-cache.mode=none` changed, startup
succeeded with `jCacheManager` and no `springCacheManager`. This was a
separate runtime probe, not one of the six verified profiles above.

**0.33 workarounds:** supply Boot-aligned `spring-context-support` for
Spring's JCache adapter. If no toolkit Spring Cache manager is wanted,
use `none`. For IMap hit counts without JCache, read local Near Cache
statistics directly. Do not change cache providers just to collect metrics.

## A. Start without the Spring adapter

- Add a real-client case with the API, no adapter, no exclusions and
  Spring Cache mode unset on each line. First run it on the baseline:
  Boot 2 and 3 must fail for the recorded reason; Boot 4 is the control.
  Require a JCache manager bound to the supplied instance, no toolkit
  Spring adapter or native fallback, and unchanged default mode.
  Do not forbid unrelated application or Boot managers.
- Mirror the [Boot 4 method condition](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/HazelcastJCacheAutoConfiguration.java)
  on the Spring adapter factories in
  [Boot 2](../toolkit-spring-boot2/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot2/config/HazelcastJCacheAutoConfiguration.java)
  and [Boot 3](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/HazelcastJCacheAutoConfiguration.java).
  Do not guard the whole configuration or change public signatures.
  The API and the adapter are separate prerequisites.
- Test default and explicit `jcache` both with and without the adapter.
  Without it, back off only the adapter, matching Boot 4. With it,
  require the Spring wrapper to use the exact underlying manager.
  Check independent application manager overrides, `native`, `none`,
  existing exclusions and extended Hibernate JCACHE. Keep the existing
  missing-Hazelcast-Spring error for explicit native mode.

## B. Observe IMap without the JCache API

- Start with a failing staged probe using the experiment above. Use
  native mode in both API-present and API-absent JVMs to isolate B from
  A. Repeat default mode in starter tests. A registry bean must not be
  needed to create the binder. Explicitly bind it in the consumer;
  this does not claim automatic registry wiring without Actuator.
- Separate IMap discovery and meter ownership from JCache-specific
  enumeration, unwrapping and `ICache` checks in the
  [binder](../toolkit-metrics-spring/src/main/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/HazelcastNearCacheMetricsBinder.java).
  Prefer shared internal registration logic with a JCache-free entry
  point. No null manager, dummy provider, copied lifecycle or linkage
  error suppression. Preserve both public constructors and the combined
  binder when the API is present. Review any new public entry point.
- Use the no-JCache companion on Boot 2 and 3, preserving its exclusion
  guard, and a mutually exclusive configuration on Boot 4. Require client
  mode (including its default), core and explicit metrics opt-in.
  Keep the bean name, honor application overrides and allow unrelated
  binders. Never create two Near Cache binders. Test absent core, member
  mode, unset/false metrics, both exclusion forms, and API present with
  JCache configuration excluded. Do not treat a missing manager bean
  as proof that the API is absent.
- Enforce the [meter contract](micrometer-compatibility.md): eight IDs
  for one selected map, unchanged types and tags, no JCache IDs on
  the API-free path. Require a positive hit delta and exact agreement
  at both samples. No fixed sleeps or reads during polling. Test
  include/exclude precedence, an unrelated non-map object, discovery
  before and after binding, destroy/recreate and late destroy events.
  Scrapes must not create or enumerate objects.
- Test repeated binding, two registries, failed registration and
  idempotent shutdown. Register the listener before scanning. Remove
  only owned meters and listeners, preserve application replacements,
  and verify that the supplied client still works after context close.
  Re-run the existing same-name IMap/JCache and L2 contracts.

## Consumer evidence

Extend [the runner](../experiments/maven-consumer/verify.py) without
weakening its 24 builds and 111 existing outcomes. Use separate JVMs:

| Added case | Builds | JVMs | Required result |
|---|---:|---:|---|
| A: existing `no-core`, API present | 0 | 3 | Default startup without adapter; JCache retained |
| A: Boot 3 only, no optional profiles | 1 | 1 | Runtime-only transitive API; same result |
| B: existing `nocache-with-core` | 0 | 3 | Live IMap hits without API |
| B: existing `with-core` | 0 | 3 | Matching native control with API |

Target **25 builds and 121 outcomes** (Boot 2/3/4: 40/41/40).
The extra Boot 3 graph must reject a direct API edge or compile-scope
API. Keep the explicit API and no-API contracts strict elsewhere.
Check actual runtime absence of the adapter and the origins of the
starter, metrics implementation, core and Hazelcast. Keep typed
Micrometer code out of no-core compilation. Do not remove JARs after
compilation or replace existing negative controls.

Record profile, variant, mode, run identity and nonce-bound evidence.
Persist raw before/after samples. Add verifier tests rejecting missing,
duplicate, stale or mismatched evidence, zero deltas, incorrect meter
type/tags and a false pass from only starting the application.

## Delivery and verification

The [unreleased notes](unreleased.md) describe A and B separately.
Review each against its failing baseline and passing candidate. No dependency
scope changes, new properties, publication changes or diagnostics redesign.

Use Java 17, Maven 3.9.11, Docker and Python 3.11+. Focused commands
from the repository root in Bash after adding the tests:

```bash
set -euo pipefail
python -B -m unittest discover -s experiments/maven-consumer -p 'test_*.py'
./gradlew :toolkit-metrics-spring:test :toolkit-spring-boot{2,3,4}:test
python -B scripts/check_meter_tests.py
python -B scripts/test_meter_checks.py
./gradlew clean stageCompatibility
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
python -B experiments/maven-consumer/verify.py \
  --repo "$PWD/build/development-repo" --manifest "$PWD/build/consumer-manifest.json" \
  --digest "$digest" --version 0.34.0-SNAPSHOT --revision "$(git rev-parse HEAD)"
git diff --check
```

Keep the [previous verification gates](plan-0.33.0.md#delivery-and-verification).
Compile existing API callers against 0.33 and run unchanged on the
candidate. Review API and metadata findings online and offline. Verify
all three staged examples with Hazelcast 5.5/5.6/5.7, frozen upgrades,
logging, Docker, HTTP and Boot 4 JVM/AOT. The new Maven tests cover
5.7.0 only. Before merge require the same head and stage digest across
consumer reports, Linux native proof, all PR checks, separate
`all-tests` and both container proofs. Report skips and retries.
No release refs, signing, registry edits or uploads.

## Delegation

Planning: `gpt-6.2-sol` medium designed the minimal staged regression;
`gpt-6.3-astra` high reviewed class loading, API and ownership. The
coordinator ran the local probes and prioritized A after the control
exposed a startup failure. Token usage is unknown.

Implementation followed the [multi-agent plan](multi-agent-plan.md).
Two workers using inherited settings wrote the Java consumer probes
and shared starter tests respectively. The coordinator owned production
code, dependency checks, evidence validation, documentation and builds.
Independent `gpt-6.3-astra` high review led to regression cases for
application binder precedence, conflicting registries, cleanup exceptions
and application meter replacement during removal. On a later PR use one read-only
`gpt-6.2-sol` low monitor. Share paths, failures and report locations,
not full logs.
