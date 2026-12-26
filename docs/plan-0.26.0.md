# 0.26.0 plan: passive Actuator HTTP contracts

**Status: merged in PR #31, CI passed, not released.** Base: main `ba488ad` after
[PR #30](micrometer-compatibility.md#ci-confirmation-for-0250).
See the [local review](actuator-operations.md#0260-local-review).
This covers endpoint fields in the [1.0 criteria](roadmap-to-1.0.md#100--release-criteria).

## Decision

Can an operator still read the same diagnostic fields and distinguish an
unavailable cluster from a process that needs restarting? Test the
[documented configuration](actuator-operations.md) over loopback HTTP
with the actual Boot adapters, serializers and management mappings.

A successful GET of `/actuator/hazelcastToolkit` returns **200** even
when its document says `DOWN`. In the configured health group, the same
failure should produce **503** for readiness and **200** for liveness.
These are acceptance targets under explicit test settings, not a promise
about custom Boot status mappings, security policies or health groups.

No changes to production code, exposure, health policy, dependencies
shipped to consumers or supported versions. Do not invoke the active
`/actuator/hazelcastNearCache` probe or legacy `/hz-toolkit/hz/*` controller
in these tests. Entity reload, eviction and map lookup are not passive
operations. Keep their existing tests separate.

## Starting evidence

The three starter `HazelcastToolkitEndpointTest` suites exercise discovery,
GET registration, conditions and cleanup. Boot 3 already tests diagnostics
and health transitions in process. Its
[example HTTP test](../example-spring-boot3/src/test/java/io/github/javaquasar/hazelcast/toolkit/example/boot3/ExampleSpringBoot3HttpIntegrationTest.java)
checks selected connected fields, not the complete serialized contract.
Neither a direct Java map assertion nor a successful request alone
protects field types, error mapping or detail visibility.

Resolved example `testRuntimeClasspath` during planning (Java 17):

| Example | Actuator auto-configuration | Spring MVC | Embedded Tomcat |
|---|---|---|---|
| Boot 2 | 2.7.18 | absent | absent |
| Boot 3 | 3.5.7 | 6.2.12 | 10.1.48 |
| Boot 4 | 4.0.0 | absent | absent |

These are not the proposed HTTP test classpaths. Keep the existing
examples, including the minimal Boot 4 consumer, unchanged. Establish a
reviewed contract from the merged 0.25.0 sources. The
[latest confirmed publication](release-registry.md) is 0.17.0. Do not
claim HTTP equivalence to it from source, API or metadata comparisons.
That claim would require the same probes on separate verified artifact
sets with matching dependencies, settings and sibling modules.

## Work slices

### 1. Prove the assertions can fail

Capture a connected summary and a strict lite-only readiness response
using synthetic names. Mutate copies in memory, never the application or
reviewed expectations. Demonstrate that checking only HTTP success or the
number of keys misses a rename. Reject a missing or extra nested field,
a numeric string, a duplicate provider, unexpected routing, a leaked
marker in an allowed value, stale positive counts and a 200 response for
failed readiness. Accept reordered object keys and provider categories.
Report scenario, path and expected type or status, not response bodies.

### 2. Build an isolated HTTP harness

- Add a dedicated Gradle `httpTest` source set and JUnit task to each
  starter. Share test-only code under `gradle/`; keep Boot-specific setup
  local. Use the starter output and its required runtime dependencies,
  a matching Boot platform, Actuator and servlet MVC with an embedded
  server. Verify Boot 4 module names and its separate health API. Do not
  inherit the entire JPA test stack or add web dependencies to `test`.
- Start a minimal application using normal auto-configuration discovery
  (Boot 2 factories, Boot 3/4 imports), not a manually registered endpoint.
  Provide one borrowed Hazelcast double with controlled membership,
  lifecycle events and startup configuration. Disable unrelated built-in
  Hazelcast health checks in the fixture; prove the toolkit contributor
  is still present. Avoid classpath scanning of other test applications.
- Bind to `127.0.0.1` on port zero. Use the actual assigned port, Java 17
  HttpClient with finite timeouts, no redirects and a JSON media type.
  Parse JSON independently of the server's Jackson version. Check types
  before values, and reject duplicate keys. Use bounded waits for Boot
  readiness, not sleeps or live network outages. Close every context and
  verify listener removal without shutting down the borrowed instance.
- Resolve and record each new runtime: Boot, MVC, server, JSON mapper,
  health API and Hazelcast 5.7.0. Inspect staged JARs, POMs and Gradle
  metadata for fixture or dependency leakage. Do not change the consumer
  matrix to make the harness work.

### 3. Protect the passive summary

Test registration and exposure independently. With the opt-in absent
but the ID exposed, expect no endpoint bean and a missing route. With
`hazelcast.toolkit.actuator.toolkit-endpoint.enabled=true` alone, expect
a bean but no route. In both cases require 404 and a working management
control. With explicit web exposure of `health,hazelcastToolkit`, require
GET success even with toolkit health disabled. Retain the discovery
check for exactly one read operation and reject POST in the unsecured
fixture. Preserve missing-class, absent-instance and override controls.

Check the exact [summary](../toolkit-spring-common/src/main/java/io/github/javaquasar/hazelcast/toolkit/spring/actuator/HazelcastToolkitDiagnostics.java)
shape on all three lines. No additional keys at any level:

| Field | JSON contract |
|---|---|
| `status`, `mode` | Strings. Check the exact expected state and client/member mode for each fixture. |
| `memberCount`, `dataMemberCount`, `liteMemberCount` | Integers. Total equals data plus lite when available. All three are -1 when unavailable. |
| `routing` | String. Exact configured client enum name, e.g. `SINGLE_MEMBER`; `NOT_APPLICABLE` for a readable member, `UNKNOWN` for hidden configuration. |
| `cacheProviders` | Array of distinct strings from `JCACHE`, `HAZELCAST_NATIVE`, `SPRING_OTHER`. Assert the exact initialized subset, including empty. |
| `listeners` | Object with nonnegative integer `map`, `topic`, `reliableTopic` counts. |
| `compact` | Object with integer `registrations`: known startup count or -1 if unavailable. |

Exercise known and unavailable startup values separately. Never let a
fallback pass in a known-value case. Retain nonzero listener and provider
controls. Seed synthetic instance, cluster, cache, bean, type, address,
key, value and exception markers. Check repeated reads for disclosure,
lazy initialization, distributed-object creation, cache access or
mutation. Compare call counters after startup and before teardown.

### 4. Test health visibility and probe isolation

Use `hazelcast.toolkit.health.enabled=true` independently of the summary.
Verify `hazelcastToolkitHealthIndicator` maps to the `hazelcastToolkit`
component. Enable probes, include `readinessState,hazelcastToolkit` in
readiness and only `livenessState` in liveness. Wait for a healthy process
control. Use default HTTP status mapping. When the contributor is off,
remove its group reference. Check for an absent bean, no toolkit component
in a visible health response and a missing component route. Keep the
summary reachable in that context. Also check health without the summary.

Run these cases with both surfaces enabled. Counts are total/data/lite.
The health column applies to the visible component and readiness group;
liveness stays 200/UP and excludes the toolkit throughout.

| Controlled state | Summary (HTTP 200) | Health HTTP/status | Visible reason |
|---|---|---|---|
| Running client or member with one data member | UP, 1/1/0 | 200 UP | absent |
| Lite-only client, default policy | UP, 1/0/1 | 200 UP | absent |
| Same, `hazelcast.toolkit.health.require-data-member=true` | DOWN, 1/0/1 | 503 DOWN | `NO_DATA_MEMBERS` |
| Empty membership | DOWN, 0/0/0 | 503 DOWN | `NO_MEMBERS` |
| Membership read fails | DOWN, -1/-1/-1 | 503 DOWN | `MEMBERSHIP_UNAVAILABLE` |
| Disconnect event with cached members | DOWN, -1/-1/-1 | 503 DOWN | `CLIENT_DISCONNECTED` |
| Reconnect with restored socket and data member | UP, 1/1/0 | 200 UP | absent |
| Stopped lifecycle plus disconnect | DOWN, -1/-1/-1 | 503 DOWN | `LIFECYCLE_NOT_RUNNING` |

Deliver events to **both** registered monitors. Separately test a client
already offline at registration: only the summary checks for a missing
local socket before an event. Do not require identical results there.
Verify [snapshot precedence](../toolkit-spring-common/src/main/java/io/github/javaquasar/hazelcast/toolkit/spring/actuator/HazelcastHealthSnapshot.java)
and distinguish a failed inspection from a successful empty read.

- With `show-components=always` and `show-details=always` in tests only,
  check `/actuator/health/hazelcastToolkit` and its readiness component.
  Verify string `instanceName`, `clusterName`, `mode`, `clusterState`,
  boolean `lifecycleRunning`, the three integer counts and conditional
  `reason`. Require only `liteMember` for member mode or only `connected`
  for client mode as the mode-specific boolean. A strict lite-only client
  remains connected. Cluster state alone does not determine health.
- With components visible but details hidden, keep status and omit details
  on both aggregate and direct component reads. With both hidden, check
  aggregate health and probe routes for absence of component names,
  details and synthetic markers. Request the direct component and its
  readiness subpath too: neither may bypass the visibility policy. Record
  the observed status per Boot line for `never` and anonymous
  `when_authorized`. Repeat both with a synthetic marker in an exception
  from `getName()`: the adapter uses `Health.down(ex)`. Confirm the failure
  at the bean and no marker on any hidden route. Never snapshot exception
  text, unrelated indicators, discovery links or the entire Boot envelope.
  Record observed differences by Boot pin; do not weaken the toolkit schema.

## Verification and merge gates

Verification commands, Java 17 and Docker:

```sh
set -eu
python -B scripts/test_http_checks.py
./gradlew clean
for boot in 2 3 4; do
  ./gradlew ":toolkit-spring-boot${boot}:dependencies" --configuration httpTestRuntimeClasspath
  ./gradlew ":toolkit-spring-boot${boot}:httpTest" --rerun-tasks
done
python -B scripts/check_http_tests.py
./gradlew stageCompatibility
./gradlew apiCompatibilityFixtures metadataFixtures apiCompatibilityReport metadataReport
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
python -B scripts/check_meter_tests.py
git diff --check
```

The [5.7 baseline](../.github/workflows/hazelcast-compatibility.yml)
and `check` run all three tasks. Plain `test` does not prove execution. Start
with clean HTTP outputs and require fresh JUnit XML by Boot line, suite
and named scenario. In a negative control, seed a prior passing report
and simulate a failed first build. Require immediate nonzero exit before
the XML check; the old report must not survive the initial cleanup.
Use the [meter checker](../scripts/check_meter_tests.py) as a pattern.
Test the checker against missing, empty, skipped, duplicate and failing
results. Cover new script paths in CI filters. Archive sanitized results
and resolved versions. Require the exact PR head for CI and the separate
[all-tests workflow](../.github/workflows/integration-tests.yml).

Keep the [nine staged consumers](plan-0.19.0.md#execution-and-release-boundary),
including the 5.6.0 exclusion, API and configuration reports, meter
contracts and [AOT checks](../experiments/boot4-aot/README.md) independent.
Do not count the grid as HTTP coverage of 5.5 or 5.6. Document actual
results, skipped cases and retries in the operations guide or a linked
report. Block sign-off on exposure changes, leaks, unexplained drift or
missing evidence. Review any behavior fix and migration separately.

## Ownership and delivery

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator owns
shared fixtures, classpaths, CI, evidence and all Gradle invocations.
After fixture review, two `gpt-6.2-sol` workers at medium effort own
disjoint files: summary tests and health/probe tests respectively.
Use `gpt-6.3-astra` at high effort for independent review of false passes,
disclosure and lifecycle handling. For a later PR use one read-only
`gpt-6.2-sol` monitor at low effort, reporting changes at the exact SHA.

Keep the harness, summary, health and CI/documentation changes separately
reviewable. Only during implementation set `0.26.0-SNAPSHOT` and update
[unreleased notes](unreleased.md). Follow the [hybrid strategy](release-publishing.md#hybrid-release-strategy).
No tag, release branch, registry entry, signing or publication.
