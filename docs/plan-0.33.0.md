# 0.33.0 plan: Hibernate L2 configuration without the JCache API

**Status: merged in PR #38, not released.** See the
[CI results](upgrade-guide.md#ci-confirmation-for-0330).
Base: [PR #37](upgrade-guide.md#ci-confirmation-for-0320),
`9b0154078c2d07536ae710049cedc5571c6efc6d` on main. See the
[local review](upgrade-guide.md#0330-local-review) for `0.33.0-SNAPSHOT`.
This is a [development milestone](roadmap-to-1.0.md#0330--hibernate-l2-without-the-jcache-api),
not a release request.

## Decision

An application can own its Hibernate region factory and ask the toolkit
only to enable second-level caching. Spring must be able to construct
that customizer without resolving a JCache manager. Conversely, an
application asking the toolkit to configure **extended JCACHE** must get
an actionable error when there is no manager. Never silently turn off
L2 or substitute a different provider.

This is a Spring configuration contract. The minimal customizer does
not install a provider; a usable Hibernate cache still needs a compatible
provider and application configuration. Native Spring Cache, native
Hibernate region factories and a native executable are different things.

## Reproduction on 0.32.0

The [0.31 L2 tests](plan-0.31.0.md) supplied the JCache API even when
excluding the toolkit JCache configuration. The [0.32 no-JCache tests](plan-0.32.0.md)
left L2 off. Neither exercises the intersection. This is a gap in
coverage, not evidence that 0.32 introduced the failure.

The coordinator used the verified [CI stage](upgrade-guide.md#ci-confirmation-for-0320)
from the PR head, whose Git tree matches the merge. To reproduce without
changing that input:

1. Use Java 17, Maven 3.9.11 and the [consumer POM](../experiments/maven-consumer/pom.xml).
   For each N in 2, 3, 4 combine `bootN,l2-bootN,without-jcache` with
   and without `with-micrometer`. Use a private Maven repository per
   line and separate outputs. Keep the aligned Hazelcast 5.7.0 pair.
   Boot 3 needs an explicit exclusion; its ordinary runtime includes
   the API. Boot 2 and 3 use the JPA API, not a full Hibernate runtime.
   Boot 4 uses the Boot Hibernate module and Hibernate ORM.
2. Run [graph verification](../experiments/maven-consumer/graph.py)
   with `l2=True, jcache=False` on the resolved compile and runtime
   paths. Verify snapshot provenance, the persistence stack and the
   actual core setting. Check that neither `javax.cache.Cache` nor
   `javax.cache.CacheManager` loads. Do not delete JARs after compilation.
3. In a disposable probe use the [starter fixture](../experiments/maven-consumer/src/main/java/smoke/StarterProbe.java)
   application and supplied proxy instance. Use normal discovery, no
   JCache configuration exclusion and one fresh JVM per case. Leave
   metrics and Spring Cache mode unset. Vary only the L2 settings below.
   Verify instance identity; look up the named customizer and invoke
   it on an empty map if present. No database or cluster is required.

| Boot | Runtime JARs without / with core | L2 off | Minimal | Extended | Original L2 configuration excluded |
|---|---:|---|---|---|---|
| 2.7.18 | 31 / 34 | Pass / Pass | Fail / Fail | Fail / Fail | Pass / Pass |
| 3.5.7 | 33 / 36 | Pass / Pass | Fail / Fail | Fail / Fail | Pass / Pass |
| 4.0.0 | 58 / 61 | Pass / Pass | Fail / Fail | Fail / Fail | Pass / Pass |

All six graphs built. All 12 enabled, non-excluded JVMs failed with
`TypeNotPresentException: Type javax.cache.CacheManager not present`
caused by `ClassNotFoundException: javax.cache.CacheManager`. The 12
controls (L2 off or enabled with the original L2 configuration excluded
by property) started without a customizer. These are local results using
CI artifacts, not new GitHub Actions jobs.

The [default settings](../toolkit-runtime/src/main/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/config/HzToolkitProperties.java)
are `region-factory=JCACHE` and `extended-config=false`. Both the public
factory and the [no-core companion](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/HazelcastHibernateL2CustomizerAutoConfiguration.java)
declare `ObjectProvider<CacheManager>`. Spring can resolve the generic
type before the customizer chooses the branch that needs a manager.
Deferring only `getIfAvailable()` does not protect the signature.

**0.32 workaround:** retain `javax.cache:cache-api:1.1.1` when enabling
L2, and do not exclude it on Boot 3. Extended JCACHE also needs the
manager bean. Disabling Micrometer did not prevent the error.

## A. Permanent consumer regression

Extend [verify.py](../experiments/maven-consumer/verify.py) and the
Java probe first. Treat persistence, JCache and Micrometer as three
independent dimensions: today the runner infers them from variant names,
and `l2-*` startup unconditionally excludes JCache configuration.
Keep all existing 18 builds and 75 process outcomes. Add six builds
as above with six separately attributed outcomes each, targeting **24
builds and 111 JVM outcomes**. Do not mix the minimal client graph
with the persistence graph.

| Case on each new graph | Required evidence after the fix |
|---|---|
| L2 off | No toolkit L2 customizer or L2 binder. Core starter properties and factory still load. |
| Minimal JCACHE | Set only `hazelcast.toolkit.hibernate.l2.enabled=true`. One toolkit customizer. Empty map becomes exactly `{hibernate.cache.use_second_level_cache=true}`; preserve explicit false, a preexisting factory and unrelated values. No provider, query or statistics defaults. |
| Extended JCACHE | Also set `extended-config=true`. Require the specific missing-manager exception on customization, not a linkage, discovery, dependency resolution or unrelated startup failure. |
| Property exclusion | Enable minimal L2 and exclude the original public L2 configuration via `spring.autoconfigure.exclude`. No L2 customizer or binder; core beans remain. |
| Annotation exclusion | Repeat independently with `@EnableAutoConfiguration(exclude=...class)` naming the original L2 configuration. No property exclusion. |
| Application backoff | Supply a named `hazelcastHibernateL2PropertiesCustomizer`; verify identity, single ownership and the application's map effect. |

For every case check effective bound values, the application instance,
exact originating JARs, original or explicitly permitted companion bean
ownership and absence of unexpected managers and binders. Include the
Boot 4 customizer namespace. Use separate nonces and exact expected
outcomes. Test missing, duplicate, swapped, stale and false-positive
reports, including a generic exception mistaken for the expected error.
Verify graph rejection for direct, transitive, embedded and multi-release
JCache markers, wrong JPA namespace and hidden Micrometer core.
Keep the 25-minute Maven budget until measured CI evidence warrants a
change. Report infrastructure failures separately.

## B. Starter change and compatibility

1. Preserve the existing public
   [Boot 2](../toolkit-spring-boot2/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot2/config/HazelcastHibernateL2AutoConfiguration.java),
   [Boot 3](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/HazelcastHibernateL2AutoConfiguration.java)
   and [Boot 4](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/HazelcastHibernateL2AutoConfiguration.java)
   factory names, parameter types including generic arguments, return
   types, method annotations and direct invocation with supported
   dependencies. Compile callers against 0.32.0 and run unchanged on the
   candidate. Review class-level annotation changes separately from the
   pinned 0.17.0 API comparison.
2. Prototype mutually exclusive registration: guard the typed paths
   before Spring inspects their signatures. A package-private factory
   for the absent-API path must have no JCache types in Spring-visible
   signatures. Keep one property-writing implementation per Boot line.
   Resolve the manager only in extended JCACHE. Keep the existing
   `IllegalStateException` identifying `extended-config=true`,
   `region-factory=JCACHE` and the required `javax.cache.CacheManager`
   bean, including when the API exists but no bean does. Do not make
   JCache mandatory, catch arbitrary linkage errors or skip the whole
   L2 configuration.
3. Preserve ordering after the selected core configuration, original
   exclusion names, backoff and the independent L2 meter conditions.
   Guarding a class that also supplies the binder must not silently
   remove it. With an entity manager factory, core and metrics enabled,
   test binder creation and application override; test missing
   prerequisites and disabled metrics separately. Do not change the
   [meter inventory](micrometer-compatibility.md).
4. Retain the existing JCache-positive and native provider tests,
   including manager identity, missing native provider diagnostics,
   topology binding, application precedence and real transaction hits
   where already supported. Check both native factory selections for
   accidental JCache lookup before provider validation. Do not claim
   Hibernate 7 native provider support or require live L2 without JCache.
   Stop for review if a public signature, dependency scope, default,
   exclusion or documented provider behavior would have to change.

## Delivery and verification

Deliver the regression and fix together. See the [unreleased notes](unreleased.md)
and [upgrade guidance](upgrade-guide.md#hibernate-l2-without-jcache).

Run with Java 17, Maven 3.9.11, Python 3.11+ and Docker. Example candidate
commands in Bash after adding the new cases:

```bash
set -euo pipefail
version=0.33.0-SNAPSHOT
python -B -m unittest discover -s experiments/maven-consumer -p 'test_*.py'
./gradlew clean stageCompatibility
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
python -B experiments/maven-consumer/verify.py \
  --repo "$PWD/build/development-repo" --manifest "$PWD/build/consumer-manifest.json" \
  --digest "$digest" --version "$version" --revision "$(git rev-parse HEAD)"
./gradlew apiCompatibilityFixtures metadataFixtures apiCompatibilityReport metadataReport \
  "-PexpectedManifestDigest=$digest"
export HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0
marker=$(mktemp)
./gradlew :toolkit-test:clean test :toolkit-spring-boot{2,3,4}:httpTest --no-build-cache
python -B scripts/check_testkit_container.py --since "$marker" --report build/testkit-proof.json
python -B scripts/check_meter_tests.py
python -B scripts/check_http_tests.py
git diff --check
```

Retain [all previous gates](plan-0.32.0.md#delivery-and-verification):
repeat API and metadata offline; run nine Gradle combinations on one
stage, frozen upgrades, logging and Boot 4 JVM/AOT. Do not overlap
performance tests with other builds. Before merge require the same PR
head and stage digest across consumer reports, Linux native proof,
all PR checks and the separate `all-tests` run. Inspect both fresh
container proofs. Report skips, retries and blocked checks. No tag,
release branch, registry entry, signing or upload.

## Separate follow-up

Investigate **IMap Near Cache metrics without JCache** separately. The
[Boot 4 condition](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/HazelcastToolkitAutoConfiguration.java)
requires a manager type; Boot 2 and 3 select a different core configuration
without the API. The [binder](../toolkit-metrics-spring/src/main/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/HazelcastNearCacheMetricsBinder.java)
enumerates JCache names and references ICache. Passing null is not a
solution. The 0.32 no-JCache probes left metrics unset. Before accepting
this scope, reproduce explicit opt-in with a real client, warm a named
IMap and compare the `kind=imap` hit series with live Near Cache stats.
Review ownership, filtering, cleanup and public constructors separately.
This was a source-based hypothesis during 0.33 planning. The
[0.34 investigation](plan-0.34.0.md#baseline-experiment) reproduced it.

## Delegation

Planning used two `gpt-6.2-sol` medium analyses: Hibernate classpath
requirements and independent non-L2 candidates. The coordinator ran
the 24-process reproduction. Token usage is unknown.

Implementation followed the [multi-agent plan](multi-agent-plan.md).
Two `gpt-6.2-sol` medium workers covered the Java probes and starter
regressions respectively. The coordinator owned the graph checks, runner,
production changes, docs and shared builds. Independent `gpt-6.3-astra`
high review prompted separate override tests for the binder and
customizer. On a later PR use one read-only
`gpt-6.2-sol` low monitor for both runs. Keep handoffs to changed paths,
observed failures and report locations.
