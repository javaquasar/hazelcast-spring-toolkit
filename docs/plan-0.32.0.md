# 0.32.0 plan: startup without JCache and proof of Docker execution

**Status: merged in PR #37, not released.** See the
[local review](upgrade-guide.md#0320-local-review) and
[CI results](upgrade-guide.md#ci-confirmation-for-0320).
Base: [PR #36](upgrade-guide.md#ci-confirmation-for-0310),
`e5c90945c46b07fc1bc9db7601cfb6847ee344c4` on main. The candidate is
`0.32.0-SNAPSHOT`. This is a [development milestone](roadmap-to-1.0.md#0320--optional-jcache-and-docker-evidence),
not a release request.

## Decisions

1. **Primary:** an application using the toolkit client or native Spring
   Cache must not need a JCache manager just to start. Preserve the public
   diagnostics API, default cache selection and existing JCache users.
2. **Independent:** a Docker-enabled confidence run must not pass when
   the test kit's container routing case was skipped. This is a test
   execution requirement, not a change to the test kit API.
3. Review A and B independently. A public API regression blocks A.
   If a compatible solution cannot be demonstrated, retain the workaround
   and report the decision explicitly. Do not trade a failed check for a
   silently disabled feature or an unreviewed dependency.

## A. Optional JCache at startup

### Reproduction on 0.31.0

On that baseline, the [Maven fixture](../experiments/maven-consumer/pom.xml) always declared
`javax.cache:cache-api:1.1.1` and [StarterProbe](../experiments/maven-consumer/src/main/java/smoke/StarterProbe.java)
normally excluded toolkit JCache configuration. This masked a failure
outside the Hibernate L2 scenario covered in 0.31.0.

A disposable local copy of the fixture used the unchanged [local stage](upgrade-guide.md#0310-local-review)
(manifest SHA-256 `db843643aa84328bdb6107876c497353f053288a9846eaf9fc70611e1c52cde8`),
Java 17, Maven 3.9.11 and both Hazelcast artifacts at 5.7.0. This is
not the separate Linux CI stage. To reproduce:

1. Remove the fixture's direct cache API dependency and exclude that
   coordinate from the toolkit starter edge. Boot 2 and 4 declare it
   `compileOnly`. [Boot 3](../toolkit-spring-boot3/build.gradle) declares
   `implementation` and its staged POM includes a runtime dependency.
   The Boot 3 failure below concerns **explicit exclusion**, not an
   ordinary resolution. Keep `hazelcast-spring` for both modes.
2. Use normal auto-configuration discovery with no exclusions and the
   supplied Hazelcast instance. Leave L2, metrics and diagnostics unset.
   Build once without core and once with BOM-managed Micrometer core per
   Boot line. Use separate build directories and a private cache per line.
3. Reject the JCache coordinate in the graph and require both
   `javax.cache.Cache` and `javax.cache.CacheManager` to be absent in the
   child JVM. Verify staged toolkit hashes and actual class origins.
   Run one JVM with the Spring Cache mode unset and one with
   `hazelcast.toolkit.spring-cache.mode=native` per build. Check toolkit
   beans and bound cluster name; in native mode also check the named
   manager and its origin in `hazelcast-spring`.

| Boot | Runtime JARs without / with core | Default without / with core | Native without / with core |
|---|---:|---|---|
| 2.7.18 | 30 / 33 | Fail / Fail | Fail / Fail |
| 3.5.7, explicit exclusion | 32 / 35 | Fail / Fail | Fail / Fail |
| 4.0.0 | 33 / 36 | Pass / Pass | Pass / Pass |

All six builds compiled. Each of the eight failures reported failed
introspection of `HazelcastToolkitAutoConfiguration`, followed by
`NoClassDefFoundError: javax/cache/CacheManager` and the matching
`ClassNotFoundException`. Boot 4's four successful startups are controls,
not evidence of a live cache round trip. The experiment used a supplied
instance, not a connected client.

**Workaround for the affected snapshot:** keep JCache API 1.1.1 available
on Boot 2 and do not exclude it on Boot 3. Adding Micrometer did not help;
diagnostics were already off by default. Native Spring Cache
still requires `hazelcast-spring`. This is unrelated to Hibernate native
region factories or GraalVM native images.

### A1. Permanent consumer regression

Extend [verify.py](../experiments/maven-consumer/verify.py) and
[graph.py](../experiments/maven-consumer/graph.py) without weakening
the four existing builds per Boot line. Introduce two isolated no-JCache
variants per line, one per core setting. Prefer explicit POM profiles;
do not remove a JAR from a resolved classpath after compilation.

- Require absence on compile and runtime paths, including embedded and
  multi-release copies of the two JCache markers. Preserve checks for
  stage digest, JAR/POM hashes, toolchain, versions, observation libraries,
  providers and application origins. Reject hidden core and unexpected
  persistence libraries on the minimal graph. Keep existing with-JCache
  requirements, including all 21 L2 JVMs.
- Repeat the twelve startup cases on the unchanged base before the fix.
  Record exact causes by Boot, mode and core setting. A repository error,
  a compilation failure or a missing Spring class is not the expected red
  result. After the fix all twelve must pass, with a separate nonce and
  a mode-specific success marker. Reject stale, missing, duplicate,
  incorrectly attributed and swapped evidence in verifier tests.
- Require the supplied instance by identity, bound properties, one
  starter-owned client factory and no toolkit JCache manager, diagnostic
  controller or Near Cache binder. The unset mode must stay `JCACHE`
  without a silent native fallback. Do not forbid unrelated Spring
  infrastructure. Native mode must produce exactly one toolkit Spring
  cache manager of the expected type unless the application supplies it.
  No JCache auto-configuration exclusion in these tests.
- Verify at least one real native Spring Cache write, read and eviction
  per affected Boot line without JCache on the runtime path. Use an
  isolated loopback cluster and a unique key; check the corresponding
  IMap as well so a local fallback cannot pass. Assert ownership and
  clean shutdown. Keep this separate from proxy-only startup evidence.
- Add negative controls for missing `hazelcast-spring` in explicit native
  mode, original-name exclusion, user manager backoff and diagnostics
  opt-in without its prerequisites. Keep existing JCache-enabled
  diagnostics and metrics positive tests. Record which controls require a
  real classpath rather than a filtered loader.

### A2. Public API boundary

[Boot 2](../toolkit-spring-boot2/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot2/config/HazelcastToolkitAutoConfiguration.java)
and [Boot 3](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/HazelcastToolkitAutoConfiguration.java)
declare the public `hzToolkitMetricsController(CacheManager, HazelcastInstance)`
factory directly on the core configuration. Its method-level condition
does not protect class introspection. Boot 4 already separates diagnostics.
Do not assume that copying Boot 4's arrangement preserves the old API.

1. Prototype a path on which Spring can inspect core beans without
   resolving any JCache signature. Evaluate isolating shared bean logic
   behind a package-private configuration with mutually exclusive entry
   points. Avoid two copies of the core factories. Do not register, import
   or subclass a typed factory on a path missing its dependencies.
2. Preserve the original registration name and exclusions (annotation
   and property), direct imports with supported dependencies, bean names,
   ordering, ownership, application backoff and the public factory
   descriptors. Do not bypass the existing factory-origin assertions:
   if ownership moves in the new graph, check the exact permitted
   companion class and staged starter JAR only there.
3. Compile unchanged Boot 2 and 3 callers against 0.31.0 and invoke the
   public diagnostic factory on the candidate with dependencies installed.
   Review the Java API report against pinned 0.17.0, including annotation
   changes. Do not add a mandatory API dependency, change Boot 3 POM
   scope, switch the default cache mode or drop a public method.
4. Preserve client and member startup, customizers, listeners and scanner
   behavior, real JCache topology and the [0.31.0 L2 checks](plan-0.31.0.md).
   No claim about L2 enabled without JCache, live L2 without Micrometer,
   or missing JPA. Investigate these independently before widening scope.

## B. Docker test evidence

### Observed gap

[HazelcastTestClusterTest](../toolkit-test/src/test/java/io/github/javaquasar/hazelcast/toolkit/test/HazelcastTestClusterTest.java)
uses `@EnabledIfEnvironmentVariable` for
`containerUsesMappedAddressAndSingleMemberRouting`. The [test task](../toolkit-test/build.gradle)
tracks the image as an input. Checking `docker info` alone does not enable
the method. On the unchanged base, Java 17 and the same local Docker host,
both of these invocations returned **BUILD SUCCESSFUL**:

| Image variable | Tests | Passed | Skipped | Failures / errors |
|---|---:|---:|---:|---:|
| Unset | 5 | 4 | 1 | 0 / 0 |
| `hazelcast/hazelcast:5.7.0` | 5 | 5 | 0 | 0 / 0 |

Reproduce with `./gradlew :toolkit-test:test --offline --no-build-cache --rerun-tasks`
on a primed machine. Inspect the module's JUnit XML **between** runs.
Use the [checklist image](release-confidence-checklist.md) for the second
run. The earlier green GitHub result does not prove a specific skip:
the successful integration workflow did not upload individual reports.

### B1. Require an executed test

- Follow the XML-based [meter check](../scripts/check_meter_tests.py).
  Add a focused verifier and fixture tests for the exact module, suite
  and method. Require a fresh result, one matching case in one report,
  zero skips, errors or failures and consistent suite counts. Reject
  malformed or missing XML, duplicate methods or suites, a wrong class,
  a skipped case disguised by a zero summary, and stale successful XML.
  Check the image setting as well as the result. A suite total of five
  is observation, not an invariant.
- Ensure the test actually runs in the current job. Use a clean module
  output and disable build-cache reuse for the proof, or a dedicated
  forced module run. Test an unset image locally: ordinary Gradle tasks
  may still pass, but the verifier must reject the skipped result. Check
  a pinned-image pass and a failed image pull or unavailable Docker
  separately from a test assertion. Do not mask failures with retries.
- Keep local Docker-free use opt-in. Avoid changing toolkit dependencies,
  test kit API, routing defaults, Docker daemon settings or test thresholds.

### B2. Wire confidence checks

| Path | Expected behavior |
|---|---|
| [Compatibility PR baseline](../.github/workflows/hazelcast-compatibility.yml) | Set the pinned image for the existing test kit task, check its XML and include verifier/tests in path filters. Do not duplicate this across nine consumers. |
| [Manual integration](../.github/workflows/integration-tests.yml) | Enforce the same proof for `docker`, `release-confidence` and `all-tests`. Leave `published-consumer-smoke` separate. |
| [Current release workflow](../.github/workflows/release-central.yml) | For normal current candidates only, verify after module tests and **before** the signed bundle step cleans the build. Use the reviewed workflow's verification tools. Keep historical candidate selection and tests unchanged. |

Retain a small report on success and failure with workflow SHA, candidate
SHA, attempt, image, suite, method and outcome. Do not upload credentials
or raw environment dumps. Test the normal/historical branch decision
with local workflow fixtures, including an older candidate with no
`toolkit-test`. Do not infer the decision from an absent report, module
directory or version alone. No signing, dispatch of the release workflow,
real upload or historical ref manipulation is part of this milestone.

## Delivery and verification

Keep the consumer regression and starter fix together. Review the
confidence verifier and workflow wiring separately. See the [unreleased
notes](unreleased.md), [upgrade guidance](upgrade-guide.md#optional-jcache)
and [local evidence](upgrade-guide.md#0320-local-review).

Use Java 17, Maven 3.9.11, Python 3.11+, Node and Docker. Representative
candidate commands (Bash, repository root). Run release tooling checks with full history
and reviewed inputs committed, against local fixtures only.

```bash
set -euo pipefail
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
[[ "$version" == 0.32.0-SNAPSHOT ]]
python -B -m unittest discover -s experiments/maven-consumer -p 'test_*.py'
python -B -m unittest discover -s scripts -p 'test_testkit*.py'
python -B -m unittest discover -s scripts -p 'test_release_workflow.py'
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
python -B scripts/check_http_tests.py
python -B scripts/check_meter_tests.py
node --test scripts/*.test.mjs
node scripts/historical-release.mjs check
git diff --check
```

- Require the 45 original Maven process outcomes and 30 new outcomes
  across six new builds: 12 startup cases and 18 controls and live probes.
  Reuse only the job-private per-Boot cache. Measure wall time before
  changing the existing 25-minute Maven budget. Report repository rate
  limits and other infrastructure errors separately.
- Retain the [previous gates](plan-0.31.0.md#delivery-and-verification):
  one unsigned stage, nine Gradle combinations, frozen upgrades, logging,
  HTTP, meter execution, offline API and metadata repeat, Boot 4 JVM/AOT
  and Linux native checks. Do not overlap performance comparisons with
  other local builds. Record skips, failures and any reruns explicitly.
- On a later PR require the exact head SHA and same stage digest across
  consumer evidence, all PR checks and the separate `all-tests` run.
  Confirm the container case in both CI paths. A green job alone is
  insufficient. No tag, release registry entry or publication.

## Delegation

Follow the [multi-agent plan](multi-agent-plan.md). Planning used two
`gpt-6.2-sol` medium analyses: optional classpath and Docker evidence.
The coordinator reproduced both independently. Token usage is unknown.

Two `gpt-6.2-sol` medium workers implemented the Java probes and the
XML verifier with fixtures respectively. The coordinator integrated
the changes and owned the POM, graph, runner, starter configuration,
CI, version, docs and shared builds. Independent `gpt-6.3-astra` high
review prompted reflection tests for the original property annotations,
an annotation exclusion probe and local release-path fixtures. Give
one read-only `gpt-6.2-sol` low monitor the later PR and exact SHA.
