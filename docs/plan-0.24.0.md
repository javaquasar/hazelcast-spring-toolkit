# 0.24.0 plan: Spring configuration compatibility

**Status: merged in PR #29, CI passed, not released.** Base: main `c38c801` after PR #28.
See the [operating procedure and reviewed gaps](configuration-compatibility.md).
This addresses the configuration part of the [1.0 criteria](roadmap-to-1.0.md#100--release-criteria).
The [Java API comparison](java-api-compatibility.md) cannot detect a lost
configuration key, an incorrect IDE hint or a different fallback value.

## Decision and scope

Can a consumer keep its existing YAML and get the same effective toolkit
settings when upgrading from the last published release? Answer in two
parts: compare the metadata shipped to the consumer, then test binding
and precedence on each Spring Boot line. Metadata alone cannot answer
what an omitted setting does at runtime.

Deliver a reproducible metadata report, a reviewed configuration inventory,
and targeted binding regressions. Preserve public Java APIs, property
prefixes, defaults, aliases, precedence and optional integration behavior.
Do not add a Boot 2 processor, change generated files by hand, promote
experimental native support or expand the Hazelcast support matrix.
Metric names, tag sets, endpoint payloads and a general compatibility
freeze remain separate decisions. No publishing or release workflow changes.

## Verified starting point

The [registry](release-registry.md) identifies 0.17.0, main `b219b94`, as
the latest confirmed publication. For planning, the ten binary JARs on
each side were checked against [the published pins](../gradle/api-baseline.json)
and the [0.23.0 staging manifest](java-api-compatibility.md#0230-review).
The following counts are observations, not fixed quotas for new versions.

| Library suffix | Groups | Properties | Explicit defaults | Hint blocks |
|---|---:|---:|---:|---:|
| runtime | 15 | 40 | 32 | 4 |
| spring-boot2 | No file | No file | No file | No file |
| spring-boot3 | 21 | 45 | 6 | 0 |
| spring-boot4 | 21 | 43 | 4 | 0 |

Parsed `META-INF/spring-configuration-metadata.json` matched between
versions for each producing module. No other toolkit JAR in either set
contained a matching metadata resource. Repeat the inventory during
implementation; these measurements are not evidence for 0.24.0.

- The [runtime resource](../toolkit-runtime/src/main/resources/META-INF/spring-configuration-metadata.json)
  is hand-maintained. Only Boot 3 and 4 declare the configuration processor.
  Boot 2 consumers still receive runtime metadata transitively.
- Each generated starter resource shares 33 property names with runtime.
  The five retry keys and two Near Cache keys are present in runtime
  but not in those starter files. The generated `hazelcast.toolkit.near-cache`
  parent does not replace its children.
- Both generated resources describe five `hazelcast.client.*` settings.
  Their absence from Boot 2 metadata is a baseline coverage gap, not proof
  that Boot 2 cannot bind them. Boot 3 also describes two deprecated
  `management.endpoint.*.enabled` keys absent in Boot 4. Compare each line
  with itself, never Boot 3 with Boot 4 as an upgrade baseline.
- Resolved compile controls for the staged development line were Boot
  2.7.18 / Spring 5.3.34, 3.5.7 / 6.2.12 and 4.0.0 / 7.0.1 with Hazelcast
  5.7.0. Record actual test classpaths separately; keep the existing nine
  staged consumer combinations for cross-version behavior.

## Work slices

### 1. Reproduce the missed hint

The [runtime test](../toolkit-runtime/src/test/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/config/SpringConfigurationMetadataTest.java)
searches from the start of one hint to the end of the document. Remove
`NONE` from the `hazelcast.toolkit.instance.mode` hint in a temporary
fixture but leave it in `hazelcast.toolkit.spring-cache.mode`. Demonstrate
the old check passes and the new check fails on the exact key and value.
Also require `hazelcast.toolkit.health.require-data-member`, present in
the resource but absent in the current expected list.

Use structured JSON, not text matching or regex. Keep tests independent
of layout, property order and descriptions. Preserve existing runtime
test coverage without adding a production JSON dependency. Cover missing
and duplicate entries, wrong types, malformed files, enum drift and a
default changing from absent to false, zero, empty string, null or a list.
Do not mutate published JARs or the shared staging tree for controls.

### 2. Compare the consumer-visible metadata

- Extract the reusable pin, staging and POM checks from
  [the API runner](../scripts/api_compatibility.py) and its
  [Gradle setup](../gradle/api-compatibility.gradle) only where needed.
  Keep both reports independently runnable. The metadata task needs
  neither japicmp nor a combined classpath of three Boot generations.
  Regression-test the Java report after extraction.
- Verify coordinates for all ten module pairs. For published inputs,
  check JAR and POM SHA-256 against the reviewed pins. For staged inputs,
  verify the inventory against the staging manifest, its digest against
  the upstream CI output and each binary against its Gradle `apiElements`
  variant. Add negative fixtures for a substituted baseline JAR, a damaged
  staged variant and an incorrect manifest digest.
- Derive the toolkit closure for each starter from **consumer** compile/runtime
  POM dependencies, not the Java comparator's compile-only supplements.
  Reject missing or cyclic edges, mixed versions and duplicate resources
  within a JAR. Read ZIP entries directly, never the first resource on
  a JVM classpath. Include additional metadata resources in the inventory;
  keep processor input distinct from the final IDE resource.
- Preserve artifact ID and resource path. Compare groups, property names,
  types including generic parameters, presence and typed value of defaults,
  deprecation level/reason/replacement, scoped hint values and providers.
  Distinguish boolean, numeric and string values. Reject duplicate JSON
  keys, malformed entries and duplicate definitions within one source.
  Preserve ordered list defaults; sort unordered inventories and hint sets.
- Produce per-JAR changes and a separate per-starter view. Keep all origins
  for overlapping keys. One source omitting a default is not an explicit
  disagreement. Report conflicting explicit values or types without picking
  a winner by classpath order. Report a move with retained coverage
  separately from loss of the last definition. Never infer new runtime
  behavior from IDE metadata or merge user keys with framework-generated
  endpoint settings.
- Check in a reviewed inventory of supported toolkit and client keys,
  including legacy fallbacks, owner, expected defaults, modes, known gaps
  and test references. Compare both sides with it. An unchanged omission
  must stay visible; two identically incomplete inputs are not a clean bill
  of health. Identify map-entry fields separately from named dynamic keys.

### 3. Verify binding and effective settings

Use shared Java 17 fixtures following [the retry tests](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/ClientRetryBindingTestSupport.java)
and small Boot-specific runners. Bind real YAML through each starter, not
just setters. Separate raw bound values, resolved settings, downstream
Hazelcast defaults and effects of a user customizer. Test current project
code against reviewed expectations; do not describe these as executions
of old binaries unless a separate published consumer actually ran.

| Case on Boot 2, 3 and 4 | Required evidence |
|---|---|
| Omitted settings | Raw shared cluster is empty; effective client and member fallback is `dev`. Client mode and smart routing are on by default, member port is 5701, Spring Cache mode is JCACHE. |
| Optional classes | With and without optional classes, verify that Near Cache, metrics, health, diagnostic and toolkit endpoints, Near Cache check and Hibernate L2 flags default to false. Check automatic JCache configuration separately with its prerequisites present and absent. Preserve automatic SpringManagedContext setup for members when available. |
| Shared vs legacy | Nonblank shared cluster and nonempty seeds win over mode-specific settings. Empty shared seeds fall back to client cluster members or member TCP/IP entries. Distinguish an empty list from an invalid element. Use synthetic license values only; assert precedence without printing them. |
| Invalid active address | Supply a shared seed with an out-of-range port and a valid legacy seed. Require the indexed shared path and redaction, no fallback and no started client. Separately retain existing customizer repair behavior. |
| Mode and ownership | Explicit MEMBER does not apply client-only setup. NONE starts neither client nor member, ignores inactive seeds and leaves a supplied instance usable and owned by its caller. |
| Nested and optional settings | Verify retry omission vs explicit overrides, bracketed Near Cache map names, Compact roots, health `require-data-member` and opt-in endpoint flags. Retain the existing retry and Near Cache ordering controls. |

Use the [connection resolver](../toolkit-runtime/src/main/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/config/HazelcastConnectionSettingsResolver.java)
and starter condition tests as behavior references. Stop before connections
in binding-only tests; use isolated real clusters only in existing integration
controls. No credentials, resolved environment values, hostnames or user
configuration in reports. Store examples and error expectations as synthetic
fixtures. Keep actual secret values out of diffs, logs and failure messages.

### 4. Report and review

Verification tasks: `metadataFixtures` and the snapshot-only `metadataReport`.
Write a status, normalized JSON, input provenance and Markdown summary
under `build/reports/configuration-metadata/`. Sort by Boot line, origin,
key and change category. Keep run-specific paths, hashes and timestamps
out of normalized findings. Start incomplete and never reuse stale success.

Fail verification for bad inputs, incomplete coverage of required resources,
new contradictions, unstable reports, unreviewed lost keys or changed
contracts. Keep additive information and already reviewed gaps visible.
An intentional incompatible change requires a separate migration decision
and regression test, not a bulk baseline refresh. If a mismatch already
exists in 0.17.0, document its precise scope and owner; do not silently
rewrite released defaults. Stop if fixing it requires a product change.

Add a read-only job to the [compatibility workflow](../.github/workflows/hazelcast-compatibility.yml)
with `needs: stage`, explicit PR head checkout, shared stage version and
digest, trigger paths for all input files and failure artifacts. Verify
the digest before and after, repeat offline and compare normalized output.
Keep the Java report, all nine consumers, native probe and manual
[integration all-tests](../.github/workflows/integration-tests.yml) as
separate merge gates. Generated reports stay out of version control.

## Verification and ownership

Run the focused checks first, then stage once and reuse that snapshot:

```sh
./gradlew :toolkit-runtime:test --tests '*SpringConfigurationMetadataTest'
for boot in 2 3 4; do
  ./gradlew ":toolkit-spring-boot${boot}:test" --tests '*BindingTest' --tests '*AutoConfigurationConditionTest'
done
./gradlew metadataFixtures apiCompatibilityFixtures
./gradlew clean stageCompatibility
./gradlew metadataReport apiCompatibilityReport
./gradlew metadataReport --offline --rerun-tasks
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
git diff --check
```

Run the [consumer grid](plan-0.19.0.md#execution-and-release-boundary) and
[AOT controls](../experiments/boot4-aot/README.md) on the same artifacts.
Record actual pass, failure, skip and blocked counts, report hashes, classpath
versions and the reviewed change list. Missing evidence is not a pass.

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator owns
shared input validation, schema, Gradle, workflow and final evidence.
After agreeing the schema, use two `gpt-6.2-sol` workers at medium effort:
one for binding fixtures and three starter runners, one for JSON comparison
and isolated artifact tests. Assign the runtime metadata test to the
coordinator. Use independent `gpt-6.3-astra` review at high effort for
precedence, redaction and false negatives. A read-only `gpt-6.2-sol`
monitor at low effort tracks the later PR by exact SHA.

The implementation uses `0.24.0-SNAPSHOT` and the
[unreleased notes](unreleased.md). Follow the [hybrid strategy](release-publishing.md#hybrid-release-strategy).
No tag, release branch, registry entry, signing or publication.
