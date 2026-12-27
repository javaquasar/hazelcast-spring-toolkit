# 0.31.0 plan: Hibernate L2 startup and Boot 2 IDE metadata

**Status: merged in PR #36, not released.** See the
[local review](upgrade-guide.md#0310-local-review) and
[CI results](upgrade-guide.md#ci-confirmation-for-0310).
Base: [PR #35](upgrade-guide.md#ci-confirmation-for-0300),
`ac73cfaefc7cd38bc06aa801e8c76ad62967cbc6`. The build is
`0.31.0-SNAPSHOT`. This is a [development milestone](roadmap-to-1.0.md#0310--hibernate-l2-and-boot-2-metadata),
not a publication request.

## Decisions

1. Prioritize a reproducible startup failure on **all three** Boot lines.
   Keep the Hibernate L2 customizer usable without requiring a metrics
   library. Do not trade a linkage failure for silently disabled caching.
2. Independently supply five existing Boot 2 client settings to IDEs.
   This is a resource and verification change, not a binding migration.
3. Review the two changes separately. If no compatible L2 implementation
   passes the controls below, keep the workaround and the failing evidence
   in the investigation, defer that fix for an explicit API decision and
   proceed with metadata alone. Never weaken a check to claim both shipped.

## A. Hibernate L2

### Reproduction on 0.30.0

The [Near Cache regression tests](plan-0.30.0.md) intentionally left
Hibernate L2 off. A separate local experiment used the unchanged 350-file
[0.30.0 stage](upgrade-guide.md#0300-local-review), Java 17, Maven 3.9.11,
Hazelcast and hazelcast-spring 5.7.0 and JCache API 1.1.1. Each Boot
profile used a fresh repository and separate no-core and with-core builds.
The temporary applications extended [StarterProbe](../experiments/maven-consumer/src/main/java/smoke/StarterProbe.java)
with the dependencies below. Keep the supplied instance and exclude the
toolkit JCache auto-configuration. Leave extended configuration off.

| Boot | Added to both variants | Core version in positive control |
|---|---|---|
| 2.7.18 | javax.persistence:javax.persistence-api:2.2 | 1.9.17 |
| 3.5.7 | jakarta.persistence:jakarta.persistence-api:3.1.0 | 1.15.5 |
| 4.0.0 | org.springframework.boot:spring-boot-hibernate:4.0.0 | 1.16.0 |

Boot 4 selected Jakarta Persistence 3.2.0 and Hibernate ORM 7.1.8.Final.
Boot 2 and 3 supply the customizer interface in Boot auto-configuration;
their minimal probes did not need an ORM engine. All six builds compiled.

| Fresh JVM per case, on each Boot line | 2 | 3 | 4 |
|---|---|---|---|
| No core, L2 off, metrics unset | Pass | Pass | Pass |
| No core, L2 on, metrics unset | Fail | Fail | Fail |
| No core, L2 on, metrics false | Fail | Fail | Fail |
| No core, L2 on, metrics true | Fail | Fail | Fail |
| Core present, L2 on, metrics false | Pass | Pass | Pass |

All nine failures occurred during introspection of
`HazelcastHibernateL2AutoConfiguration`: `NoClassDefFoundError` on
`io/micrometer/core/instrument/binder/MeterBinder`. For the three positive
L2 controls, the probe obtained `hazelcastHibernateL2PropertiesCustomizer`,
invoked it on an empty map and checked that
`hibernate.cache.use_second_level_cache` became Boolean true without an
L2 metrics binder. This proves configuration, not a second-level cache hit.

**Workaround for 0.30.0-SNAPSHOT:** include BOM-managed
`io.micrometer:micrometer-core` even with metrics off when enabling
`hazelcast.toolkit.hibernate.l2.enabled`. Disabling metrics alone did not
help. Do not turn the workaround into a mandatory starter dependency.

### A1. Capture the failure before changing production code

- Add a dedicated optional L2 profile and a separate probe to the
  [Maven fixture](../experiments/maven-consumer/pom.xml). Do not add JPA
  to the existing six minimal builds. Use Boot-specific dependencies and
  the correct customizer namespace (`org.springframework.boot.autoconfigure.orm.jpa`
  on Boot 2/3, `org.springframework.boot.hibernate.autoconfigure` on Boot 4).
- Reproduce the table on the unchanged base with a verified stage. Reject
  missing JPA or customizer classes, a wrong boot line, download failures,
  compilation failures and unrelated exceptions as evidence. Verify tool
  versions, toolkit POM/JAR hashes, core absence including embedded copies,
  and the actual class origins. Keep observation and commons on Boot 3/4.
- Require distinct nonces and settings per case. Prove the expected L2
  and metrics properties bound, the factory is starter-owned, the
  customizer is present exactly once when enabled and absent when off.
  Invoke the customizer and check the map, including a pre-existing
  application value that must win. Check binder absence by name without
  loading its type. Missing, stale, swapped or incomplete evidence fails.
- On the candidate **all 15 cases must pass**, plus two no-core controls
  per Boot line: exclusion by the original configuration name and
  backoff for an application-supplied named customizer. Preserve the existing
  no-JPA, logging, binder and upgrade checks. Add the L2 results to the
  existing Maven job, with a separate report section per profile and
  variant. Reuse only the job-private per-Boot cache, never compiled
  classes. Measure time before changing the 25-minute job limit.

### A2. Preserve the compatibility boundary

The [Boot 2](../toolkit-spring-boot2/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot2/config/HazelcastHibernateL2AutoConfiguration.java),
[Boot 3](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/HazelcastHibernateL2AutoConfiguration.java)
and [Boot 4](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/HazelcastHibernateL2AutoConfiguration.java)
configurations expose **public** `hibernateL2MetricsBinder` methods.
Removing the annotation alone leaves a return type that Spring may resolve.
Moving or changing the method breaks callers. Guarding the entire class
without a replacement loses L2 even when users explicitly requested it.

Prototype a metrics-free customizer path that Spring can inspect without
loading, extending or importing the typed factory on a no-core classpath.
Keep the existing public factory callable with its original descriptor
when dependencies are installed. Compare the prototype against these
merge conditions before choosing a registration mechanism:

- Preserve existing auto-configuration exclusions, explicit imports with
  supported dependencies, bean names, ordering after toolkit and JCache,
  and backoff for application customizers and binders. Exercise Boot 2
  `spring.factories` and Boot 3/4 `AutoConfiguration.imports` through normal
  discovery; a hand-imported success is insufficient.
- Test metrics opt-in with core and the right entity manager factory, no
  registry bean at creation, L2 off, and an application-owned binder.
  Preserve the [meter contract](micrometer-compatibility.md), diagnostics,
  client/member behavior and minimal versus extended JCache configuration.
- Keep the existing Hibernate L2 integration suites and require a real
  cross-transaction L2 hit in the supported positive setup. Do not claim
  a no-core hit from the map probe. Test an unchanged caller compiled
  against the base factory on each line, and review the public API report
  against 0.17.0. An unreviewed compatibility loss blocks this change.

### Implementation choice

The original configuration keeps both public factories. Class-level
conditions prevent Spring from resolving the binder signature when core
is missing. In that case Boot discovers a package-private companion
through its normal starter registration. Both paths use the same
customization code within each Boot line, including native mode checks
and logging. The companion checks Boot's recorded exclusions before
registering the bean, so excluding the original configuration still
disables L2. No extra dependency or new public factory is needed.

## B. Boot 2 IDE metadata

### B1. Establish candidate ownership

Inspection of the 0.30.0 JARs confirmed that Boot 2 lacks the final
starter metadata resource. Boot 3 and 4 provide all five definitions
without `defaultValue`. Before this milestone, the [report](../scripts/metadata_report.py)
treated the five gaps as advisory on **both** sides. The settings already
bind via [HazelcastClientProperties](../toolkit-runtime/src/main/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/config/HazelcastClientProperties.java).
Keep bean defaults separate from IDE metadata and from effective values
after toolkit overrides.

| Key under `hazelcast.client.` | Metadata type | Omitted input: bean default |
|---|---|---|
| cluster-name | java.lang.String | `"dev"` |
| enterprise-license-key | java.lang.String | `""` |
| instance-name | java.lang.String | `""` |
| network.cluster-members | `java.util.List<java.lang.String>` | `[]` |
| network.smart-routing | java.lang.Boolean | `true` |

1. First change the [inventory](../gradle/configuration-contract.json)
   and [report tests](../scripts/test_metadata_report.py). Only the pinned
   0.17.0 previous Boot 2 side may report these five historical gaps as
   advisory. The unchanged candidate must fail. Never change baseline pins.
2. Require the candidate Boot 2 starter's own final resource and all five
   exact types. Reject additional-only metadata, coverage only through a
   dependency, incorrect explicit defaults, conflicting or duplicate
   definitions and missing keys. Keep removal and contradiction checks.
3. Add a narrow Boot 2 resource under
   `src/main/resources/META-INF/spring-configuration-metadata.json`.
   Match Boot 3/4 types, omit default fields and describe the settings
   without sample credentials. Do not enable broad annotation processing
   or copy the shared runtime metadata.
4. Extend [binding tests](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/ConfigurationCompatibilityBindingTestSupport.java)
   for omitted values and YAML overrides including false, a list and a
   synthetic license value. Preserve fallback and precedence. Assert the
   packaged resource separately; IDE definitions cannot prove binding.

### B2. Expected report

The [configuration comparison](configuration-compatibility.md) should
show Boot 2 going from 40 to 45 visible properties, Boot 3 unchanged at
52 and Boot 4 unchanged at 50. Require five previous-only gaps, five
Boot 2 additions in each of the JAR and starter views, no candidate
gaps and no blocking changes. Review any extra findings. Repeat offline
and compare the findings hashes.

## Delivery and verification

During implementation only, set `0.31.0-SNAPSHOT`. Suggested review units:
L2 reproduction and compatible fix together, metadata verifier and resource
together, then integrated evidence and documentation. Do not merge a
deliberately failing baseline. Use one unsigned candidate stage. Run the
following after implementing the agreed changes (Bash, Java 17, Maven
3.9.11, Python 3.11+, Docker):

```bash
set -euo pipefail
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
[[ "$version" == 0.31.0-SNAPSHOT ]]
python -B -m unittest discover -s experiments/maven-consumer -p 'test_*.py'
python -B -m unittest discover -s scripts -p 'test_metadata*.py'
./gradlew clean stageCompatibility
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
python -B experiments/maven-consumer/verify.py \
  --repo "$PWD/build/development-repo" --manifest "$PWD/build/consumer-manifest.json" \
  --digest "$digest" --version "$version" --revision "$(git rev-parse HEAD)"
./gradlew apiCompatibilityFixtures metadataFixtures apiCompatibilityReport metadataReport \
  "-PexpectedManifestDigest=$digest"
findings=build/reports/configuration-metadata/findings.json
before=$(sha256sum "$findings")
./gradlew metadataReport --offline --rerun-tasks "-PexpectedManifestDigest=$digest"
[[ "$before" == "$(sha256sum "$findings")" ]]
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
python -B scripts/check_meter_tests.py
git diff --check
```

Retain the [0.30.0 gates](plan-0.30.0.md#4-verification-and-delivery),
including HTTP, the nine Gradle combinations, frozen upgrades, logging
and Boot 4 AOT/native. Review PR checks and the separate `all-tests` run
on the same SHA. Report failures, skips, reruns and blocked environments
separately. Update the README, upgrade guide, configuration and Micrometer
guides, compatibility matrix and [unreleased notes](unreleased.md) only
for verified behavior. No release, tag, registry entry or upload.

## Ownership

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator owns
version, build files, Maven profiles, shared reports, CI, registration
decisions and all Gradle/Maven runs. Two `gpt-6.2-sol` medium workers
own disjoint changes: the L2 JVM probe and starter regression tests;
Boot 2 metadata, inventory checks and binding tests. After the red
baseline, integrate the L2 prototype separately. Ask `gpt-6.3-astra`
high to review linkage, exclusions, evidence and metadata policy before
merge. A later PR uses one read-only `gpt-6.2-sol` low GitHub monitor.
