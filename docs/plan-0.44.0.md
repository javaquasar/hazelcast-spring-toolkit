# 0.44.0 plan: first startup and configuration diagnostics

**Status: merged without release.** [CI results](upgrade-guide.md#ci-confirmation-for-0440). Base:
[PR #48](upgrade-guide.md#ci-confirmation-for-0430), main
`6ff2a2b15550efa8002a1c130d9bd11fd75ee7ed`.
[Roadmap](roadmap-to-1.0.md#0440--first-startup-and-configuration-diagnostics)
| [JVM matrix](compatibility-matrix.md)
| [Current quick start](../README.md#quick-start)

## Outcome and boundaries

A developer with Java 17 and a matching Boot application can choose a
starter, run a small example **without an existing cluster**, then switch
to a client with an explicit cluster and seed. If a familiar key is in
the wrong namespace, the first useful message should identify the key
and its correction before a connection attempt.

Ship one JVM recipe, a narrow diagnostic and checked IDE metadata, not
another starter, BOM, configuration namespace, strict binding mode or
general-purpose linter. Preserve client-first startup, relaxed binding,
legacy fallbacks, supplied instances, customizers, logging providers and
all current dependency scopes. No alias, public Java API, new runtime
dependency, changed default or automatic retry. Keep multi-client support,
C3 promotion and performance work outside this milestone.

## Evidence at the planning revision

- The README Gradle snippet names just the toolkit starter. The Maven
  snippet also declares Hazelcast Spring and JCache, even though neither
  integration is the goal of the first client example. The example expects
  a running member. The [Maven fixture](../experiments/maven-consumer/pom.xml)
  declares Hazelcast Spring even in its no-JCache builds. Removing a JAR
  for a negative launch does not prove a minimal build.
- The coordinator verified all 350 files against the **local** 0.43
  development manifest (`beac613ef539274e6489783b79662b71d53e8cf004da4f80363452ea32756c57`).
  The [Boot 4 minimal test](../example-spring-boot4/build.gradle) passed
  again with six staged toolkit JARs at compile time and seven at runtime.
  Its Boot platform constrained Hazelcast to 5.5.0 but Gradle selected
  5.7.0. Do not infer the result of Maven dependency management from this.
  Boot 3 declares JCache at runtime; minimal does not mean excluding it.
- A Java 17 JShell probe used the three staged consumer runtime graphs
  (Boot 2.7.18, 3.5.7, 4.0.0; Hazelcast 5.7.0). With the three misplaced
  keys below, Spring Binder left `CLIENT` and two empty seed lists on all
  three lines. The correct keys gave `MEMBER` and one entry in each list.
  This proves binding behavior, not a connection failure or an incident.
  Reproduce with `MapConfigurationPropertySource`, `Binder.bind` and
  `Bindable.ofInstance` on fresh `HzToolkitProperties` and
  `HazelcastClientProperties`, then test real auto-configuration.
- The staged runtime JAR contains 41 property records and four hints.
  Final Boot 2/3/4 starter files contain 5/46/44 properties respectively.
  Boot 2 describes its five client keys; the generated Boot 3/4 entries
  for `hazelcast.client.network.smart-routing` lack a description.
  Runtime and starter definitions can overlap. A count alone is not
  proof of useful completion, and missing text is not a missing binding.

## 1. Diagnose misplaced keys

Start with failing assertions for each mistake **individually**, then
together. Use a test factory that records invocation order and prevents
a real connection. A network timeout is not a passing regression test.

| Misplaced input | Fixed correction to show | Scope |
|---|---|---|
| `hazelcast.toolkit.instance-mode=member` | `hazelcast.toolkit.instance.mode` (client, member or none) | Managed client or member |
| `hazelcast.toolkit.network.cluster-members[0]` | `hazelcast.toolkit.network.seed-members` (shared) | Managed client or member |
| `hazelcast.client.network.seed-members[0]` | `hazelcast.client.network.cluster-members` (client only) or `hazelcast.toolkit.network.seed-members` (shared) | Managed client only |

Use a fixed list of name checks before the selected starter calls its
factory. Inspect the Boot 2/3 `HazelcastToolkitBeans` paths, including
the no-JCache configurations, and Boot 4's `HazelcastToolkitAutoConfiguration`.
Prefer shared logic on the existing Spring 5-compatible surface. Preserve
public factory signatures, direct callers and existing condition ordering.
The member method does not receive an Environment: verify a lifecycle-safe
hook before wiring it. Do not register an extra application bean merely
to observe properties; Boot 4's generated catalog validates the bean set.

- Emit one WARN per offending key per managed startup, before the first
  factory call, regardless of list length, repeated property sources or
  the presence of the correct key. Only the valid key binds. Show a fixed
  name and correction, never user values, addresses, license keys, raw
  property names, source dumps or exception messages. Verify captured
  messages with synthetic sentinel values and a throwing factory.
- Cover scalar/comma-separated values and contiguous YAML lists starting
  at index zero. Test the actual YAML loader as well as a property map.
  Detect presence without parsing or resolving user placeholders. Avoid
  enumerating property sources. Do not guess if environment normalization
  makes a spelling ambiguous. No global typo search or sparse-list promise.
- No new warning for valid canonical, camel-case or environment forms,
  omitted inputs, unrelated unknown keys, valid legacy fallbacks, inactive
  client settings in member mode, `NONE`, a supplied instance or Boot 3's
  explicit two-client path. No new required logging backend. Keep the
  existing error and indexed path for an invalid **effective** seed;
  don't validate shadowed values or replace an existing exception.
- Confirm the original default and shared-over-legacy precedence at
  the factory boundary. If the hook cannot preserve backoff, generated
  startup or value safety, stop that change and document the failing
  case. Do not hide a regression by weakening the catalog guard.

## 2. Prove a minimal first run

Use one small Java source and an application configuration consumed by
both tools, with thin test adapters where necessary. Keep it outside
published source sets. Boot auto-configuration must find the starter;
do not import it explicitly, hand-build a member or inject a test client.
Use an isolated, non-web member with a unique cluster, loopback, OS-assigned
port, no discovery and bounded startup and shutdown. Assert exactly one
live member, perform a small map put/get, close the context even on error
and verify the instance stopped. Run twice to catch stale state.

| Path | Required proof |
|---|---|
| Gradle | Extend the existing isolated `minimalTest` pattern to Boot 2/3 and retain Boot 4's absence assertions. Exercise all three via [qualifyConsumer](../gradle/consumer-compatibility.gradle) on 5.5.0, 5.6.0 and 5.7.0. Require the exact case and origin test in each minimal suite, not just a combined count. |
| Maven | Extend [verify.py](../experiments/maven-consumer/verify.py) with a genuine minimal POM or profile per Boot line on 5.7.0. Preserve all 26 existing variants; require three additional reports within the existing runner. No compile-then-filter shortcut. |

Start from the Boot BOM, Boot base starter and matching toolkit starter.
Pin Hazelcast explicitly where mediation or a compile-time API requires
it. Verify before documenting each snippet. No direct Hazelcast Spring,
JCache, metrics, persistence, web or Actuator dependencies in the recipe.
Keep build/test dependencies separate. Record actual transitive JCache
and logging differences per line; test for unexpected optional libraries
on compile and runtime graphs. Do not infer an absence from a disabled bean.

Resolve all toolkit modules exclusively from one manifest-checked stage.
Verify loaded origins, Boot and Hazelcast versions, and dependency hashes.
Reject a wrong starter, mixed stage, project substitution, injected JAR,
unexecuted test or stale report with negative verifier fixtures. Isolate
work directories and Maven settings. Keep the existing rich examples,
logging checks and the documented 5.6.0 exception scoped to the affected
classpath. Do not add a blanket exclusion to a minimal application.

## 3. Complete the IDE and documentation path

Audit final `META-INF/spring-configuration-metadata.json` resources in the
verified starter closures. Focus on the mode, shared cluster and seeds,
legacy client cluster, cluster members and smart routing. Point shared
and fallback descriptions to one another and state the actual precedence.
Keep the five legacy definitions on Boot 2. On Boot 3/4 first test a
narrow supplement to the generated metadata, preserving the existing
Boot 3 multi-client entry. Do not copy the full runtime inventory into
the starters or add completion entries for wrong spellings.

Extend [metadata checks](../scripts/metadata_report.py) and their fixtures:
require nonblank descriptions from the proper final owner for the
selected keys, types, enum options and existing defaults where specified.
Check the **candidate**, not historical descriptions. Fail on missing,
contradictory or additional-only coverage. A matching generated duplicate
of a runtime key need not repeat the description. Keep legacy default
omission distinct from bean defaults and effective values. Preserve
[the contract](../gradle/configuration-contract.json), baseline hashes,
and existing conflict rules. Test invalid metadata fixtures and repeat
the report offline. JAR checks verify metadata, not a particular IDE UI.

Replace the competing quick starts with a Boot 2/3/4 dependency table,
a tested Gradle and Maven command from a clean checkout, the isolated
member recipe and a separate external-client example. Label which
settings are demo-only and which require a running cluster. Show one
minimal correct YAML file and a symptom / wrong key / correction table.
Check snippets against the executed source or extract and test them;
a documentation-only typo must fail a test. Keep optional integration
dependencies and historical workarounds in a separate section.
Link the compatibility matrix, upgrade guide and unreleased notes.
Never present an unpublished snapshot as available from Central.

## Verification and closeout

At implementation time set `0.44.0-SNAPSHOT` and update unreleased notes.
First run the new failing cases against the base; keep the reproduction
separate from the green run. Suggested commands after implementation,
with Java 17, Docker, Python, Bash and Maven 3.9.11 in a fresh checkout:

```bash
set -euo pipefail
version=0.44.0-SNAPSHOT
for n in 2 3 4; do
  ./gradlew ":toolkit-spring-boot$n:test" --tests '*StartupPropertyDiagnosticsTest' --rerun
done
./gradlew :toolkit-runtime:test --tests '*SpringConfigurationMetadataTest' --rerun
python3 -B -m unittest discover -s scripts -p 'test_metadata*.py'
python3 -B -m unittest discover -s experiments/maven-consumer -p 'test_*.py'
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
python3 -B scripts/check_meter_tests.py
python3 -B scripts/check_http_tests.py
# Archive module evidence outside build directories before cleaning.
./gradlew clean stageCompatibility "-PreleaseVersion=$version" --no-build-cache
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
./gradlew metadataFixtures metadataReport apiCompatibilityReport \
  "-PexpectedManifestDigest=$digest" -PapiPython=python3
python3 -B experiments/maven-consumer/verify.py \
  --repo build/development-repo --manifest build/consumer-manifest.json \
  --digest "$digest" --version "$version" --revision "$(git rev-parse HEAD)"
git diff --check
```

Use the [nine-cell loop](plan-0.40.0.md#4-verification-and-stop-conditions)
with `0.44.0-SNAPSHOT` and separate report directories per cell. Preserve
the prior 264 cases and report the new named cases separately. Compare
the ten main JARs and 28 frozen inputs to the reviewed baseline; explain
each class or metadata change. Keep API and dependency changes out.
Require the three additional Maven variants (29 total), no skipped or
duplicate cases, and no credentials in logs or reports.

Reuse [Compatibility](../.github/workflows/hazelcast-compatibility.yml)
and [automatic all-tests](../.github/workflows/integration-tests.yml) on
the same reviewed head. Cover new fixture paths in PR filters. If editing
workflows, run the [workflow checks](plan-0.42.0.md#delivery-and-review).
Keep Docker, upgrade, logging, lock, HTTP, tracing (three plus one),
22 JMH smoke cases, the existing AOT probe and both catalog builds with
their comparison. No performance claim from smoke tests. Stop on a
changed valid start, warning on a supported spelling, leaked value or
instance, unexpected classpath, or missing evidence. Record any unmet
gate explicitly. No release, tag or Central upload.

## Delegation

Planning used two independent read-only `gpt-6.2-sol` medium reviews at
the base SHA: first-run classpaths and binding/metadata gaps. The
coordinator checked staged JARs, reproduced binding on three Boot lines
and reran the minimal Boot 4 test. Token usage is unknown.

Two `gpt-6.2-sol` high workers handled Spring diagnostics and Maven
verification separately. The coordinator integrated the shared example,
Gradle, metadata, CI and documentation. An independent `gpt-6.3-astra`
high review covered startup backoff, value safety and isolation. Follow-up
checks cover opaque property sources, inherited environment settings and
unexpected files and modules. Use one read-only GitHub Monitor at PR
time per the [multi-agent plan](multi-agent-plan.md).

## Local implementation evidence

The reviewed local stage (manifest SHA-256
`255798018d8ed265c9172c15d1bab807e65f20f748d0fa59e8d21655c7b5c934`)
passed API and metadata reporting. Compared with the local 0.43 stage,
the ten main JARs contain 163 instead of 161 classes: only
`MemberMapConfiguration` changed, adding the installation hook for
package-private `StartupPropertyDiagnostics` and its anonymous processor.
The runtime and three starters carry the updated property descriptions.
All 28 frozen example files matched their pins.

The three isolated Gradle launches passed with both a conflicting mode
variable and Spring application JSON. On Boot 3 the verifier rejected
an injected compile file and a runtime module at the expected graph
checks. All 29 Node tests and the read-only registry check passed.

- The three starter suites passed 50 focused diagnostic cases (16/17/17)
  and the runtime passed four metadata tests. The nine staged Gradle
  cells passed 285 cases without skips: 30/38/27 per Hazelcast version.
  The increase from 264 is six extra Boot 2/3 first-start and origin
  cases plus one Boot 4 isolation guard per version. Boot 4's original
  minimal check is now part of the shared example.
- Maven passed 29 variants (135 launches) on the intermediate stage
  `a84b88d772a691f57aa12dea22fa70540c8dc7be42d7f8ed8f88b2f5b2366f8d`.
  After restricting source inspection, all three minimal variants passed
  again on the reviewed stage. The verifier passed 54 tests on Linux;
  Windows skipped the symbolic-link test due to local permissions.
- The Boot 4 catalog passed 19 tests, JVM and generated JVM exchanges,
  negative controls, fallback and image input verification. This is not
  a native executable result.
- Follow-up Gradle checks restored Boot 4's historical minimal task
  (three tests passed against cached 0.17.0). Switching from staged to
  local without cleaning exposed a stale origin test. Separate class
  directories gave the expected 2/3/2 cases in a local/staged/local
  sequence on Boot 3. CI archives staged evidence before the local run.

The [PR checks](upgrade-guide.md#ci-confirmation-for-0440) subsequently
confirmed the final revision, including all Maven variants, integration
gates and independent native builds. No publication is implied.
