# Spring configuration compatibility

This check answers two different questions: what keys does an IDE see
in toolkit JARs, and what does a starter do with a given YAML document?
It does not run the old starters or claim that all applications upgrade
unchanged. See also the [Java API check](java-api-compatibility.md).

## Reproduce

Use the wrapper, Java 17 and Python 3.10+ (the same `-PapiPython` override as
the Java comparison; no Python packages or japicmp needed for metadata).
From the repository root on a development snapshot:

```sh
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
version="${version%-SNAPSHOT}-SNAPSHOT"
./gradlew metadataFixtures "-PreleaseVersion=$version"
./gradlew clean stageCompatibility "-PreleaseVersion=$version"
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew metadataReport "-PreleaseVersion=$version" "-PexpectedManifestDigest=$digest"
sha256sum build/reports/configuration-metadata/findings.json > build/findings.sha256
./gradlew metadataReport "-PreleaseVersion=$version" "-PexpectedManifestDigest=$digest" --offline --rerun-tasks
sha256sum --check build/findings.sha256
./gradlew :toolkit-runtime:test --tests '*SpringConfigurationMetadataTest'
for boot in 2 3 4; do
  ./gradlew ":toolkit-spring-boot${boot}:test" --tests '*BindingTest' --tests '*AutoConfigurationConditionTest'
done
```

Reuse an existing stage by skipping the clean/stage command. For a copied
stage, set `-PapiCandidateRepo=/path/to/development-repo`, keep its
`consumer-manifest.json` alongside the directory and supply the trusted
`-PexpectedManifestDigest=<sha256>`. Do not use `toolkitStagingRepo` for
a report: this selects consumer resolution instead. The read-only
[CI job](../.github/workflows/hazelcast-compatibility.yml) uses the same
snapshot and upstream digest as the consumer jobs.

Inspect `build/reports/configuration-metadata/`:

- Require a successful task and `status.json` marked complete. A failed
  run can leave diagnostic files beside an incomplete status.
- `report.json` identifies the baseline (`revision`), candidate checkout
  (`candidateRevision`), run, hashes, resources, property names and POM
  dependency closure of each starter. CI checks the expected head and
  keeps the first result in `first/`. A local HEAD does not identify
  uncommitted changes. Match the stage digest as well.
- `findings.json` contains sorted findings, not paths or timestamps.
  Compare its SHA-256 across the two runs. `summary.md` lists the
  affected keys and counts distinct final properties per starter.
  Neither default values nor application configuration are logged.

## Reviewed inventory

[configuration-contract.json](../gradle/configuration-contract.json)
lists the public keys by owner and intended use. The review baseline
is [0.17.0](release-registry.md), with JAR and POM checksums shared
with the [API pins](../gradle/api-baseline.json). Do not regenerate the
inventory from a candidate. Review each new key and its binding test;
a changed contract requires an explicit migration decision.

| Owner / inventory | Scope and defaults | Behavioral evidence |
|---|---|---|
| Runtime, shared | Prefix `hazelcast.toolkit.`. CLIENT by default. Nonblank shared cluster and license and nonempty shared seeds take precedence. No seeds are used in NONE. | [YAML defaults, fallback, validation and ownership](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/ConfigurationCompatibilityBindingTestSupport.java) |
| Runtime, client | Retry and reconnect metadata describe downstream defaults. Omission does not force an override. Near Cache is opt-in. | [Retry](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/ClientRetryBindingTestSupport.java), [Near Cache](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/NearCacheBindingTestSupport.java) |
| Runtime, member | MEMBER uses `member.cluster-name` (dev) and TCP/IP entries as fallbacks. Port defaults to 5701. | Shared YAML suite, including a member with and without SpringManagedContext |
| Runtime, integration | Health, metrics, diagnostic and toolkit endpoints, Near Cache check and Hibernate L2 are opt-in. JCACHE is the Spring Cache default, conditional on available classes. | Shared YAML suite and each starter's auto-configuration condition tests |
| Starter, legacyClient | Prefix `hazelcast.client.`. Values in this section are Java defaults, not explicit metadata defaults. The legacy license is also a member fallback. | Shared YAML suite, client and member settings |

For runtime keys the JSON values are **metadata** defaults; `null` in the
inventory means the field must be absent, not a literal null. The map
entry fields describe `near-cache.maps.[<map-name>].<field>` below the
toolkit prefix; a dynamic map name is not a property definition. TTL,
idle time, invalidation and size inherit Hazelcast defaults; policy is LRU.
The generated Near Cache parent and framework `management.endpoint.*`
properties are compared separately from this supported key list.

## Interpreting changes

Each published JAR is compared with its staged counterpart. Then each
starter is compared with **the same Boot line** including non-optional
compile/runtime toolkit POM dependencies. An exclusion only affects paths
through its declaring dependency. The Java comparator's extra
compile edge is not a consumer dependency. Additional processor inputs do
not replace final metadata. Origin changes are distinct from loss of the
last definition. Conflicting explicit defaults or types are not resolved
by classpath order.

A missing required resource, unreviewed loss, changed type, default,
deprecation or hint, or a new contradiction blocks verification. An
additive definition is visible for review. Unclassified toolkit or legacy
client properties in a candidate block the check. Review findings even when CI
passes. Check the [runtime test](../toolkit-runtime/src/test/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/config/SpringConfigurationMetadataTest.java) for the full
property list and enum hints scoped to the individual property.

Only the pinned 0.17.0 baseline may lack the five Boot 2 client keys.
From 0.31.0 the Boot 2 starter must ship its own final metadata for
`hazelcast.client.cluster-name`, `enterprise-license-key`, `instance-name`,
`network.cluster-members` and `network.smart-routing` under that prefix.
The [inventory](../gradle/configuration-contract.json) checks types,
ownership and duplicates. The resource omits defaults: the Java bean's
initial state, YAML binding and effective overrides are separate checks.
Boot 3 and 4 get five retry and two nested Near Cache properties from
runtime, not the generated resource. Boot 3 includes two deprecated
endpoint flags not present in Boot 4. None of these observations calls
for an application default change.

## 0.52.0 configuration review

The [contract](../gradle/configuration-contract.json) distinguishes
final definitions visible to an IDE from additional processor inputs.
Against the pinned 0.17.0 baseline the final key counts change from
40 to 46, 52 to 54 and 50 to 51 on Boot 2, 3 and 4 respectively.
The same property can appear in both resources and in several starters.

| Property group | Required candidate definition | Application decision |
|---|---|---|
| Five legacy client properties above | Final on each starter, no explicit default. Boot 3 and 4 also supply additional definitions for cluster, members and smart routing. | Keep working keys. Only the old Boot 2 omissions are exempt. |
| `hazelcast.toolkit.member.maps` | Typed list on runtime, visible on all three lines. Generated copies must agree. No advertised default. | Opt in on data members only. Check [size and eviction](upgrade-guide.md#configuration-in-0520) separately. |
| `hazelcast.toolkit.multi-client.enabled` | Boot 3 starter only, final Boolean with explicit false. Additional input cannot replace final metadata. | Experimental. Leave absent or false for one client; enabling it requires valid bindings. No Boot 2 or 4 equivalent. |

[ClientDefaultsCompatibilityTest](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/ClientDefaultsCompatibilityTest.java)
compares the packaged runtime metadata with a fresh Hazelcast client
configuration and the starter output. With no override, reconnect is ON,
cluster connect timeout is -1 ms, backoff starts at 1000 ms and tops out
at 30000 ms, multiplier is 1.05 and jitter is 0. Changing only initial
backoff must leave the other fields alone. These are provider defaults,
not new toolkit overrides. Near Cache is off. An enabled map entry
defaults to zero TTL and idle time, invalidation on change, size 10000
and LRU. The probes vary TTL and idle time independently.

[ClientSelectionCompatibilityTest](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/ClientSelectionCompatibilityTest.java)
checks both the selected cluster and seeds and a read from that member.
It exercises an explicit blank/empty overlay and verifies rejection of
an invalid winning seed without retrying the legacy destination. The
invalid case stops at configuration creation and checks the indexed
cause and captured diagnostics. Spring's YAML loader runs at INFO:
framework DEBUG dumps can expose the whole document independently of
toolkit validation. These are candidate checks, not a live cluster upgrade.

## 0.24.0 local review

Ten published/staged JAR pairs were checked against 0.17.0. No Java API
or metadata differences were found. Final consumer property counts were
40, 52 and 50 on Boot 2, 3 and 4 respectively, unchanged on both sides.
The ten inventory observations are the five Boot 2 gaps on each side.
The inventory test also checks the five Java client defaults and writable
Near Cache map fields. Explicit legacy metadata defaults must agree with
the Java defaults even when the key is newly documented.

Local SHA-256 evidence (Windows, same staged inputs, not CI pins):

- Manifest: `ee0ef5d875078bbed8242f4a5e87de26cef3120163d7586e5f6d278645e406fe`.
- Metadata findings, including the offline repeat: `751be4113ec674e268ffebad36706f998a24970c1923165a743111519cb666c4`.
- Java findings: `c90c8773d04317ab3ae5f17498636d9c8abe954543618f411a65878f53ec5719`.

The first local Boot 4 / Hazelcast 5.6.0 consumer run failed in
`memberAndClientShareCachesOnBoot4` with a null pointer in Spring's
`AbstractBeanFactory.isTypeMatch` while creating `hazelcastClientFactory`.
All 12 tests passed on the same staged input with
`-XX:-OmitStackTraceInFastThrow` for diagnosis. Cause unconfirmed; keep
the unmodified CI combination as a required check.

The completed local Gradle suite reported 455 tests with no failures or
skips, including 24 new YAML cases. The initial full run was interrupted
under memory pressure; the completed run used one worker and two active
JVM processors. All nine staged consumer combinations passed after the
retry above (13, 21 and 12 checks per Hazelcast version on Boot 2, 3 and
4 respectively; 138 total, no skips). The Boot 4 JVM, AOT JVM, negative
controls and image input checks passed. Native compilation and execution
on Linux remain CI checks; this is not evidence of a native build.

## CI confirmation for 0.24.0

[PR #29](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/29)
merged as `f68c0ffa11798c4e86b5f3d934964827f446340c`. All 20 PR checks
passed on the first attempt for head `a42e07c787e0248ba3534cc756098eff5e0e1203`.
The [compatibility run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51935511681)
passed both reports, the baseline and all nine consumers, including
[Boot 4 with Hazelcast 5.6.0](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51935511681/job/160574540058).
The [native probe](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51935511681/job/160574539868)
compiled and ran twice. The separate [all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51935536106)
also passed at the same head. This did not publish a release or change
the 0.17.0 comparison baseline. See the [Micrometer plan](plan-0.25.0.md)
for the next compatibility check.
