# 0.40.0 plan: Spring Cache annotations on Hazelcast

**Status: [implemented as a test-only sample](upgrade-guide.md#spring-cache-annotations-in-0400), not released.** Base:
[PR #44](upgrade-guide.md#ci-confirmation-for-0390), main
`c142fb3a0b5fcd0e3281514e7444c7a686dc795d`.
[Roadmap](roadmap-to-1.0.md#0400--spring-cache-annotations)
| [Spring Cache modes](../README.md#spring-cache-mode)
| [Cache ownership](cache-modes-maturity.md#user-provided-cachemanager-beans)

## Consumer outcome

A catalog service caches book titles and summaries by ID. Reading the
same title twice should load it once. Renaming a book should replace its
cached title and invalidate its derived summary. Removing a book should
evict both entries for that ID, not another book or the same key in
a different manager. A failed operation must not masquerade as success.

**Decision: demonstrate standard Spring Cache, not a toolkit annotation.**
The missing piece is a tested example of method interception and cache
selection across the two supported adapters. The planning experiments
below found no need for a second interceptor, expression language or
cache manager. Reopen the API question only for a failing consumer case
that cannot be addressed with the standard annotations, an explicit
manager or an application-owned resolver.

Keep caching opt-in. Do not change starter defaults, dependency scopes,
published JARs, configuration metadata, cache creation, map policies or
client ownership. This work does not provide transactional invalidation,
a distributed lock, per-method TTL, cross-cluster consistency or a new
Native Image guarantee. Native Spring Cache here means the IMap adapter.

## What already exists

- The [book projection service](../example-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/example/boot3/service/ExampleBookProjectionService.java)
  updates two distinct map projections. This is not a cache of method
  results. The [entity](../example-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/example/boot3/model/ExampleBookEntity.java)
  uses persistence caching, not Spring method advice. Leave the frozen
  application and Hibernate L2 region configuration alone.
- [Boot 3 isolation](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/Boot3MultiClusterIsolationTest.java)
  and the [paired Maven probe](../experiments/maven-consumer/paired/PairCache.java)
  already exercise default and named JCache reads. The latter evicts
  through a cache handle. Neither establishes grouped annotation-driven
  eviction across both adapters.
- [Mode tests](../toolkit-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/boot3/Boot3SpringCacheModeAutoConfigurationTest.java)
  check manager selection and backoff. The
  [JCache configuration](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/HazelcastJCacheAutoConfiguration.java)
  separates the raw javax manager from the Spring adapter. The
  [native configuration](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/HazelcastNativeSpringCacheAutoConfiguration.java)
  expects optional `hazelcast-spring`. A manager bean is not proof
  that an annotated service is proxied or that the named caches exist.

## Planning evidence

A temporary Java 17 probe compiled once against the oldest dependency
set. It ran in a separate JVM per combination using the relevant local
JARs from the 0.39.0 staged consumer test graphs. The Boot 3 example
dependency report also confirmed Spring 6.2.12, Hazelcast and
`hazelcast-spring` 5.7.0 and `javax.cache:cache-api` 1.1.1.

| Dependency set | Spring Context and Context Support | Hazelcast and hazelcast-spring | Successful adapter paths |
|---|---|---|---|
| Boot 2.7.18 | 5.3.34 | 5.5.0, 5.6.0, 5.7.0 | 3 native, 3 JCache |
| Boot 3.5.7 | 6.2.12 | 5.5.0, 5.6.0, 5.7.0 | 3 native, 3 JCache |
| Boot 4.0.0 | 7.0.1 | 5.5.0, 5.6.0, 5.7.0 | 3 native, 3 JCache |

Each run used a fresh loopback member, an annotation-enabled Spring
context, a primary local control manager and a class-level named manager.
Native used the Hazelcast Spring adapter. JCache used
[the toolkit factory](../toolkit-spring-common/src/main/java/io/github/javaquasar/hazelcast/toolkit/spring/cache/HazelcastJCacheManagerFactory.java)
bound to that member, with Spring's adapter. Observed in all nine runs:

1. With `unless = "#result == null"`, a null was not cached. A subsequent
   load populated the entry and the next call hit it. A cache put replaced
   the value. Internal eviction through the same instance and a throwing
   external eviction both left that value in place. Successful external
   eviction forced a fresh load. There were three loads in total.
2. The class-level manager won over the primary control. An explicit
   method-level eviction on the control manager left the selected
   Hazelcast value intact.
3. With both names available, grouped eviction removed the selected key
   from both caches and preserved the neighboring key. Native resolved
   names lazily. Missing JCache `titles` prevented the loader from running.
   With only `titles` provisioned, missing `summaries` prevented the
   grouped delete body from running and left the first cache intact.
   With both created, the grouped call succeeded.

These were direct adapter experiments, not Boot auto-configuration,
separate client/member or 0.40.0 qualification runs. In particular,
resolution failure before invocation does **not** make two evictions
atomic if the second store fails after the method returns. Recreate
the controls in tracked tests; do not depend on temporary files.

## Proposed sample contract

Use an in-memory source of truth independent of Hazelcast, two book
IDs, string values, observable source counters and a deterministic
failure before mutation. Keep the service non-final, methods public
and non-final, and the cache names fixed. Use positional `#p0` so
the example does not require Java parameter metadata. Use Spring's
`org.springframework.cache.annotation` package throughout.

| External call | Spring declaration | Observable behavior |
|---|---|---|
| Read title or summary | `@Cacheable` on the corresponding cache, key `#p0`, veto null | Two reads load once. An absent book is not cached; creating it makes the next read succeed. |
| Rename and return the new title | `@Caching` combining `@CachePut` on titles and `@CacheEvict` on summaries | Execute even on a hit. Return and store the new title, evict only its summary and reload the summary once on demand. |
| Delete one book | `@Caching` with two key-specific `@CacheEvict` declarations | Both entries disappear on normal return. A neighboring ID survives. A pre-mutation exception leaves both warm entries intact. |
| Reproduce an internal call | Test-only public wrapper calling an annotated method on the same target | Source changes but a warm value stays stale. Move the call to an injected collaborator crossing the proxy for the positive case. |

Keep `beforeInvocation` and `allEntries` false. Never use a whole-cache
clear to fix a key mismatch. Do not mix `@Cacheable` and `@CachePut` on
the same method. Do not use self-injection, expose the current proxy or
add weaving. Show a deliberate negative control without `@EnableCaching`
and a positive control with `AopUtils.isAopProxy` plus source counters.
Check the supported proxy style explicitly; do not infer support for
final, private or asynchronous methods from a public synchronous call.

### Keep the two selection decisions separate

1. **Who supplies the Spring manager?** Use the actual starter with one
   client and no user Spring manager for the normal example. Omit the
   mode for JCache, repeat with explicit `jcache` as a parity control,
   and select `native` explicitly. Let unqualified operations use the
   single manager. Provision both JCache names through the intended raw
   manager before first use, outside the business method. Use isolated
   test-owned names or clusters; do not create caches in the starter.
   Check raw manager identity, the chosen adapter and physical contents.
2. **Where does an operation go?** In a separate fixture supply two
   application-owned Spring managers: a primary local control and a
   named Hazelcast adapter. With the same name and key seeded in each,
   prove the unqualified default, a class-level
   `@CacheConfig(cacheManager = "catalog")` and a method override
   `cacheManager = "local"`. Check both stores after each call, including
   eviction. Do not expect the starter to create a second Spring manager
   beside user beans. Keep this explicit fixture separate from the
   normal example; do not alias or hard-code starter bean names.
3. **What must remain unchanged?** Existing user managers win when the
   adapter is available. Mode `none` contributes no toolkit Spring
   manager; this does not disable every Boot or user cache configuration.
   Preserve raw JCache where applicable, the missing native dependency
   diagnostic, optional JCache startup and paired-client isolation.
   Do not bundle optional libraries to make the sample work.

## Implementation sequence

### 1. Capture the stale-read regression

At implementation time, verify the base, set `0.40.0-SNAPSHOT` and update
[unreleased notes](unreleased.md). First warm book A through the proxy.
Change the source via an internal annotated call. Record the failing
expectation that the next read reflects the change. Preserve the stale
value as a negative control and repeat on fresh data via a second bean.
Check source counters and both underlying entries. Do not let an uncached
method or an empty store satisfy the eviction assertion.

### 2. Add the executable recipe

Use `example-spring-boot3/samples/cache-annotations/{java,test}` outside
frozen sources, following the [bounded read sample](../example-spring-boot3/samples/bounded-reads/README.md).
The sample should run through the Boot 3 test task with Java 17 and
no external cluster. Include the manager prerequisites, working proxy
boundary, expected load counts and cleanup instructions. Compile the
same Java sources as test-only inputs in Boot 3 and the staged JVM
consumers. No dependency from production code or the minimal classpath.

Boot 3 tests cover the no-advice control, internal invocation, implicit
versus explicit JCache selection, failure and retry after provisioning
a missing cache in a fresh context. Check the absent cache by name,
exception category and zero body calls, not exact exception text.
Use a failing source operation to test after-success eviction, not a
second exception thrown by cache resolution. Document the lack of
rollback guarantees for a backend failure after a successful write.

### 3. Qualify the same service on all nine JVM combinations

Add `SpringCacheAnnotationCompatibilityTest` beside the
[existing staged tests](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/HazelcastCompatibilityTest.java).
Use a real client and a separate member in one JVM, unique cluster names,
loopback ports allocated by the OS, no Near Cache, finite timeouts and
owned cleanup. Verify the selected client and read through independent
member-side map or JCache handles. Do not warm the native map by looking
it up before the first annotated call. Verify the unselected store
without implicitly creating the cache whose absence is under test.

| Exact XML method name | Required proof |
|---|---|
| `nativeBookLifecycle()` | Native starter selection, lazy name, hit and null veto, rename, failed and successful delete, self-invocation control, neighboring key. |
| `jcacheBookLifecycle()` | Default starter selection, missing-name failure before mutation, then the same lifecycle with both caches provisioned. |
| `nativeManagerPrecedence()` | Primary control, named native class default and method override. Preserve independent sentinels. |
| `jcacheManagerPrecedence()` | Same decisions with the named Spring JCache adapter and verified raw manager identity. |

Extend [qualifyConsumer](../gradle/consumer-compatibility.gradle) to
require each method exactly once in its class, rejecting missing,
duplicate, skipped, errored or failed cases. Exercise a copied duplicate
report in isolation. Keep all existing tests, origin checks, logging
probes and the [5.6.0 exclusion](compatibility-matrix.md#hazelcast-version-policy).
Four cases per cell add 36 to 228: **264 mandatory results** across
nine cells, **27 / 35 / 26** for Boot 2 / 3 / 4 per Hazelcast version.
Do not count sample-only controls toward the staged total.

### 4. Verification and stop conditions

Keep Boot-specific configuration imports outside shared sources. If
necessary use thin test-only adapters selected by each example source
set. Never replace starter selection with hand-built managers in the
two lifecycle cases. Use hand-built managers only in the explicit
precedence fixtures. Keep existing filtered-classpath controls for
[optional cache dependencies](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/OptionalCacheMetricsTestSupport.java)
and [Hibernate L2](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/HibernateL2OptionalJCacheTestSupport.java).

Proposed commands after implementation, in an isolated checkout with
Java 17, Bash, Docker and an empty stage:

```bash
set -euo pipefail
./gradlew :toolkit-spring-boot3:test --tests '*SpringCacheAnnotation*' --tests '*SpringCacheMode*' --tests '*MultiClusterIsolationTest' --rerun
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
./gradlew clean stageCompatibility "-PreleaseVersion=0.40.0-SNAPSHOT" --no-build-cache
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew metadataFixtures metadataReport apiCompatibilityReport \
  "-PexpectedManifestDigest=$digest" -PapiPython=python3
for boot in 2 3 4; do
  for hz in 5.7.0 5.6.0 5.5.0; do
    echo "$digest  build/consumer-manifest.json" | sha256sum --check
    args=()
    if [[ "$hz" != 5.7.0 ]]; then args+=("-PconsumerHazelcastVersion=$hz"); fi
    ./gradlew ":example-spring-boot$boot:qualifyConsumer" "-PreleaseVersion=0.40.0-SNAPSHOT" \
      -PusePublishedToolkit=true -PtoolkitStagingRepo=build/development-repo \
      -PverifyConsumer=true -PapiPython=python3 "${args[@]}" --rerun-tasks
    dest="build/cache-annotation-results/$boot/$hz"
    mkdir -p "$dest"
    cp -R "example-spring-boot$boot/build/test-results" "example-spring-boot$boot/build/logging" "$dest/"
  done
done
git diff --check
```

Preserve module reports before cleaning. Run with fresh class outputs
after changing fixtures. Compare the ten main JARs, class origins,
manifest, API and metadata findings against [the reviewed baseline](upgrade-guide.md#ci-confirmation-for-0390).
Verify the 28 frozen files and that the sample is absent from published
artifacts. Keep all existing Maven, upgrade, Docker, HTTP, lock, AOT
and Linux native checks. Require [Compatibility](../.github/workflows/hazelcast-compatibility.yml)
and [Integration Tests / all-tests](../.github/workflows/integration-tests.yml)
on the same reviewed head before merge.

Stop on a bypassed proxy in the positive path, unexpected target call,
changed neighbor, wrong store, silent fallback, new default, mixed
artifact set, missing evidence or leaked instance. Isolate any confirmed
toolkit defect in a failing test before proposing a narrowly scoped fix.
If the standard recipe passes, document that result. Update the README,
cache mode guide, compatibility matrix, upgrade guide and roadmap with
verified scope. No migration, tag, release or upload is part of this plan.

## Delegation

Planning used two read-only reviews of the same base: `gpt-6.3-astra`
high for API boundaries and `gpt-6.2-sol` medium for test design. The
coordinator resolved dependencies and ran the local adapter probes.
Token usage is unknown.

For implementation follow the [multi-agent plan](multi-agent-plan.md).
The coordinator owns the sample contract, Spring wiring, Gradle,
documentation and verification. After freezing the contract, assign
two disjoint test areas: Boot 3 proxy and failure controls, and the
shared staged suite. Prefer `gpt-6.2-sol` medium where writable and
record actual assignments. Have `gpt-6.3-astra` high independently
review proxy boundaries, failure ordering, routing and optional
dependencies. On a subsequent PR use one read-only `gpt-6.2-sol` low
monitor pinned to the head SHA.

Implementation used two `gpt-6.2-sol` high developers for the Boot 3
controls and staged tests. The coordinator owned the service, example
wiring, Gradle and verification. Independent `gpt-6.3-astra` high review
identified a Boot 3 report older than the final source edit. A forced
recompile and rerun passed all seven sample cases. Review confirmed
fresh outputs and the four required cases in each of the nine cells.
