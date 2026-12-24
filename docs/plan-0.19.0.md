# 0.19.0 plan: one toolkit build across Hazelcast runtimes

**Status:** implemented on `0.19.0-SNAPSHOT`, based on main `a07b925`. This
addresses [roadmap C1](roadmap-to-1.0.md#c1-hazelcast-55-56-and-57).
The [current policy](compatibility-matrix.md#hazelcast-version-policy)
remains in force until the evidence below is reviewed.

## Decision and scope

Can a consumer use an older Hazelcast Java library without rebuilding
the toolkit or changing routing, cache ownership or diagnostics? Keep Java
17, the 5.7.0 compile and default dependency baseline, existing coordinates
and ten published modules. Qualify these exact combinations independently:

| Consumer | 5.7.0 (control) | 5.6.0 | 5.5.0 |
|---|---|---|---|
| Boot 2.7.18 | Required | Probe | Probe |
| Boot 3.5.7 | Required | Probe | Probe |
| Boot 4.0.0 | Required | Probe | Probe |

For results and the 5.6.0 exclusion, see the
[compatibility matrix](compatibility-matrix.md#hazelcast-version-policy).
Each cell uses the same Hazelcast
version for client and member. Record whether adopters need an older
Java dependency, a 5.7 client against older servers, or both. The latter
needs separate server-image tests; never infer protocol compatibility
from this grid. Defer mixed clusters, multi-cluster APIs, AOT, new artifact
variants and changes to [Central packaging](plan-0.18.0.md).

## Local qualification evidence

Java 17, working tree based on `a07b925`, one unsigned `0.19.0-SNAPSHOT`
repository. SHA-256 of the local manifest:
`aed57736e199b100f3fa2b13e27fc26b3446f17d47ca1c773da7e8ea68caffc8`.
This identifies the local run only. Timestamped snapshots change on
restaging; the PR run must record its own head SHA and manifest.

| Resolved Hazelcast | Boot 2 | Boot 3 | Boot 4 including minimal | Failed / skipped |
|---|---:|---:|---:|---:|
| 5.7.0 default | 13 | 21 | 12 | 0 / 0 |
| 5.6.0 with Spring exclusion | 13 | 21 | 12 | 0 / 0 |
| 5.5.0 | 13 | 21 | 12 | 0 / 0 |

Before adaptation, 5.5.0 raised `NoClassDefFoundError` on single-member
configuration and `NoSuchMethodError` on diagnostic reads. The 5.6.0
Spring exporter prevented client startup independently of routing.
Only the documented exclusion qualified that combination. The verifier
rejected an unpinned lower request, mismatched Spring dependency, extra
spring-common JAR, changed repository payload and a skipped suite with
old reports. The staged grid also verifies that a linkage failure raised
by the routing getter is not reported as an unknown mode.

## Evidence at the planning revision

- Gradle `dependencyInsight` on the examples' `testRuntimeClasspath` selected
  5.7.0 even for 5.5.0 requests in Boot 3 and 4. Core, runtime and test
  modules expose Hazelcast through `api`. A lower dependency request can
  therefore run the wrong library. Changing the producer's
  `-PhazelcastVersion` between builds answers a different question.
- `javap -public` on the three core JARs shows that
  `ClusterRoutingConfig.getRoutingMode()` returns a type under
  `client.impl.connection.tcp` in 5.5.0 and `client.config` in 5.6.0
  and 5.7.0. Both the single-member setter in `HazelcastClientFactory`
  and the getter in `HazelcastToolkitDiagnostics.Configuration.inspect`
  need linkage tests. All three expose `ClientNetworkConfig.setSmartRouting(boolean)`,
  but `javap -v` on 5.7.0 shows `@Deprecated(since="5.5", forRemoval=true)`.
- Both public JCache providers have no-argument constructors and
  `HazelcastCachingProvider.propertiesByInstanceItself` exists in each
  JAR. Only the [5.7.0 binding behavior](compatibility-matrix.md#jcache-instance-binding)
  has been verified here. Matching signatures do not establish ownership.

## Work in reviewable commits

### P1. Prove what the consumer loads

**Coordinator, build and CI files.** Start with a negative control: ask
for 5.5.0 but leave 5.7.0 selected. The verifier must reject it before
counting any functional results. Then add a consumer-only version input,
valid only in staged artifact mode. Leave normal dependency resolution
untouched and verify the default control without an override.

1. Stage once per candidate SHA using the [development workflow](release-publishing.md#development-milestones).
   Freeze the entire `build/development-repo`, including timestamped
   snapshots and metadata. Record relative paths and SHA-256 digests in
   a separate manifest. Use the same verified copy in each isolated job.
   Never clean, rebuild or republish inside a consumer job.
2. Resolve the toolkit group exclusively from that repository. Pin
   `com.hazelcast:hazelcast` and, **only where present**, `hazelcast-spring`
   to the requested version in each probe. Verify compile, runtime,
   test compile/runtime and Boot 4 minimal classpaths. Reject project
   substitution, version drift, duplicate core JARs and toolkit bytes
   not matching the manifest. Check loaded class origins in the test JVM.
3. Prove a mismatched Spring module and a changed toolkit JAR fail the
   gate. Keep Boot 3's test-only Spring integration out of the production
   probe. A missing optional dependency must stay absent in minimal tests.
4. Run one job per cell with matrix fail-fast disabled and collect each
   report even on failure. Inject a Boot 2 failure and verify that Boot 3
   and 4 still report their own results for the same manifest.

**Exit:** reproduce a wrong-version failure and a clean default run.
If isolation fails, revert the matrix wiring and stop qualification.

### P2. Exercise behavior before adapting code

**Test designer, consumer fixtures; depends on P1 for execution.** Use
public APIs common to the tested versions in fixtures. Separate fixture
compilation errors from toolkit linkage failures. Run shared probes on
each starter plus the relevant example-specific regressions:

- Exercise default and single-member routing with real clients. Check
  customizer precedence and effective diagnostics after customization,
  including a non-default mode where available. Do not equate every
  non-all-members mode with single-member routing.
- Bind JCache to a supplied client and member despite conflicting configured
  mode. Write different values to same-named caches on independent clusters.
  Assert identity, isolation, no extra member and survival of caller-owned
  instances after closing the manager.
- Check Compact round trips across endpoints and listener delivery and removal.
  Use Boot 3 to test embedded startup and cleanup via the staged test module.
  Retain Boot 3's book flow and Boot 4's shared-cache and `minimalTest` cases.
- Require a fresh-session Hibernate L2 hit-count increase in every cell.
  Boot 2's example lacks Hibernate. Add a test-only Hibernate 5.6.15.Final
  JCache and H2 fixture against the staged Boot 2 starter, following
  `Boot2JpaL2CacheIntegrationTest` without importing project fixtures.
  Confirm that disabling L2 prevents the probe from passing.

Use unique clusters, dynamically allocated ports, bounded waits and
cleanup on failure. **Exit:** capture the smallest failing case per older
runtime and passing controls. Isolate or revert a broken fixture; classify
its results as blocked, not evidence against the runtime.

### P3. Resolve demonstrated incompatibilities only

**Runtime owner, then independent reviewer; depends on P2.** Try 5.6.0
before 5.5.0. Prefer unchanged code when it passes. Keep the public enum
path on 5.6.0 and 5.7.0. If 5.5.0 fails, probe the deprecated setter for
`false` only behind an isolated legacy path. Require an explicit removal
condition and a test proving newer runtimes do not need that method.
Leave `true` at Hazelcast's default. Preserve
customizer order. Read the actual mode name through a narrow compatibility
boundary if necessary; keep `UNKNOWN` for unavailable diagnostics only.
Never mask a linkage failure with a blanket catch or silently change routing.

Keep public JCache providers and exact instance binding. Reject a solution
requiring internal provider construction, default-instance lookup or a
different build per line. **Exit:** rerun the failing probe and the full
grid on one freshly staged candidate after any fix. Revert an unsafe
adapter independently and document the unsupported combination.

### P4. Record the support decision

**Coordinator, after independent review.** For all nine cells record SHA,
manifest, resolved versions, loaded JARs, command, executed case counts
and first failure or blocker. Distinguish passed, failed, skipped and
blocked. Missing, skipped or zero required tests never qualify a cell.

- All 5.7.0 controls and existing checks must pass. Any regression blocks
  the change. Require the staged grid on the exact PR head for C1 review.
- Extend the [matrix](compatibility-matrix.md) only for passing combinations
  with a reproducible consumer override and recurring CI coverage. Explain
  limitations and migration options for the rest. A reproduced incompatibility
  can justify retaining 5.7; an unavailable runner leaves the decision open.
  Withdraw a claim if its regression coverage cannot be maintained.

## Execution and release boundary

Use the [multi-agent plan](multi-agent-plan.md): one analyst for routing
and binding, one for consumer isolation, then an independent API reviewer.
At most two concurrent workers, one writer per file. Only the coordinator
runs Gradle. A read-only GitHub monitor checks subsequent CI by head SHA.

Keep `0.19.0-SNAPSHOT` on a separate implementation branch, preserving
the 0.18.0 [unreleased notes](unreleased.md)
for a combined release. If 0.18.0 must ship separately, first review
its versioned notes and register source merge
`a07b9254a519d087dc7c302f953c91ca172bc929` under the
[historical procedure](release-publishing.md#historical-releases).

Run focused regressions first, then the Java 17 controls below. Use
`HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0` with Docker for the
full suite. Stage once, then run the example command separately for
`BOOT=2`, `3` and `4` on each runtime. Omit the override for 5.7.0.
For older versions append `-PconsumerHazelcastVersion=5.6.0` or
`-PconsumerHazelcastVersion=5.5.0`. The harness applies the documented
5.6.0 Spring exclusion only to full example tests. Quote dotted Gradle
arguments in PowerShell.

```bash
./gradlew clean stageCompatibility
BOOT=2
./gradlew ":example-spring-boot${BOOT}:qualifyConsumer" -PusePublishedToolkit=true -PtoolkitStagingRepo=build/development-repo -PverifyConsumer=true
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
git diff --check
```

Keep `build/consumer-manifest.json` next to `build/development-repo`.
The [workflow](../.github/workflows/hazelcast-compatibility.yml) checks out
the PR head, transfers the manifest digest separately and archives each
cell's JUnit XML with the manifest. See `ConsumerOriginTest` output for
loaded class locations and `verifyConsumerClasspath` for resolution details.
Run `qualifyConsumer` without test filters; the gate rejects missing,
skipped and stale suites. For individual regressions use `:test --tests`
with the same properties. Never reuse results after changing producer code.

Check compatibility and manual integration CI before merge. No release
refs, signing, upload or publication are part of this milestone.
