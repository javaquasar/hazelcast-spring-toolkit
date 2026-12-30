# 0.48.0 plan: safe Spring startup and recovery

**Status: [merged in PR #53](#merge-and-stage-a-review), not released.** The maintainer approved
[Stage A before B, C and D](roadmap-to-1.0.md#approved-stages-to-100)
and requested implementation. No publication or change of support
policy is implied. Base: [PR #52](upgrade-guide.md#ci-confirmation-for-0470),
main `ca3a37746793fad4931269283ac85f1bf19e813a`, 0.47.0-SNAPSHOT.
[Roadmap](roadmap-to-1.0.md#0480--safe-spring-startup-and-recovery) |
[Audit](library-audit.md#runtime-findings) |
[Compatibility matrix](compatibility-matrix.md)

## Consumer outcome

A service must not adopt a member from another Spring context, report
readiness from stale membership or silently lose Hibernate meters after
a failed bind. Deliver the three fixes as independently reviewable changes
in one milestone. A successful health check is still a passive observation,
not proof that a particular map, cache or persistence backend works.

**Non-goals:** no change to direct factory reuse, new ownership switch,
automatic retry loop, active health probes, new metrics, changes to client
routing or dependencies. No address grammar change, multi-client expansion,
MapStore or Stage B work. Escalate a required public API addition or a
broader compatibility change before implementing it.

## Baseline and evidence limits

Planning rechecked the local 0.47 stage: all 350 files matched the manifest
with SHA-256 `a5841e5ebbc631d444cc70c6b972cce7bcd1f1675cb6e7cb1a9d68162173fd91`.
The nine saved Gradle reports contain 357 passing cases. These are previous
results, not a new build or evidence for a fix.

| Problem | Reproduction before implementation | What remains to prove |
|---|---|---|
| Ownership | The [audit](library-audit.md#high-named-member-ownership) found the same external instance from cluster A when Spring requested cluster B with the same name and no maps. Closing Spring stopped A on Boot 2.7.18, 3.5.7 and 4.0.0 with Hazelcast 5.7.0. | Same-cluster and renamed collisions, concurrent refresh, optional classpaths, owner survival and correct cleanup across versions. |
| Health | New planning probe on Boot 3.5.7 with each of Hazelcast 5.5.0, 5.6.0 and 5.7.0: connected socket present and UP initially; after disconnect a late monitor returned UP, connected and one data member despite a null socket in all three runs. | Same-monitor recovery, indicator and HTTP behavior, listener disposal, member and shutdown controls. |
| Metrics | [Failure injection](library-audit.md#medium-a-failed-metrics-bind-suppresses-a-retry) with a missing unwrap method: the first bind threw and the second returned with zero meters. | Real retry success after a transient fault, partial registration and concurrency; the original observation alone proves none of these. |

To repeat the health probe, reconstruct the first-start classpath from
the recorded JAR hashes. On Java 17 use a unique cluster, loopback and
port zero, disable discovery, start one member and an ASYNC reconnecting
client, and close the initial monitor. Register a disconnect latch before
stopping the member. Wait for the event before constructing a new
`HazelcastHealthSnapshot.Monitor`. Read the local socket and `capture(true)`.
Bound all waits; close the monitor and test-owned instances in finally
blocks. The probe did not exercise a live HTTP endpoint.

## Implementation sequence

Start each change with a failing regression on the base, and retain a
passing control. At implementation time set `0.48.0-SNAPSHOT` and update
[unreleased notes](unreleased.md). Preserve unrelated changes, existing
bean names, published notes, pinned example inputs and default properties.

### A1. Member ownership

**Boundary:** only the default starter-created member factory. The current
[runtime factory](../toolkit-runtime/src/main/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/HazelcastMemberFactory.java)
uses get-or-create for a named instance without declarative maps. The
[direct caller test](../toolkit-runtime/src/test/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/HazelcastMemberFactoryTest.java)
deliberately relies on this behavior. An unconditional replacement in
the runtime factory is not acceptable.

1. Add a shared starter regression beside `MemberMapBindingTestSupport`.
   Prestart an external member, put a sentinel in a map and request the
   same name from a second context. Verify the failure is a name collision,
   not a missing dependency. Confirm the original identity, cluster,
   sentinel and running state after the failed refresh and cleanup.
2. Select atomic fresh creation for the starter-managed path after
   Compact registration, map validation and ordered customizers resolve
   the final configuration. Prefer the provider's new-instance operation.
   Do not look up a name and then create, compare cluster names to infer
   ownership, silently rename, or disable destruction for all members.
   Do not log requested configuration as proof of the actual instance.
3. Inspect `managedMemberFactory` in Boot 2/3 `HazelcastToolkitBeans`
   (regular and without JCache) and Boot 4
   `HazelcastToolkitAutoConfiguration`. Preserve the existing
   `createMember` override path for application factories and back off
   for supplied instances. Keep direct constructors, `withMaps`, factory
   method descriptors and explicit imports compatible. Review the
   cross-module creation boundary first; stop if it requires a public
   entry point rather than changing the public surface silently.
4. Cover empty and omitted maps, configured maps, same and different
   clusters, a customizer changing the name, unnamed creation and two
   racing contexts synchronized before creation. Require one winner,
   one rejection and no shutdown of the winner by the loser. In a separate
   test trigger a failure *after* successful creation. An owned member
   stops exactly once on normal close or failed refresh. No global
   shutdown or unchecked sleeps.
5. Document the intentional startup change in the member guide and
   upgrade guide. Show distinct names for independent members and an
   application-supplied `@Bean(destroyMethod = "")` for explicitly borrowed
   instances whose external owner handles shutdown. Test that example
   on close and failed refresh. A replacement factory remains responsible
   for the instances it returns; it is not the borrowing recipe.

### A2. Health during an existing outage

- Extend Boot 3's `HazelcastToolkitHealthIndicatorIntegrationTest`.
  Keep the existing early-monitor test. Add late installation after a
  real disconnect, with a stale membership view. Require DOWN,
  `connected=false` and `CLIENT_DISCONNECTED`, then restart the member on
  its original port. The same client and monitors must recover to UP.
- In [HazelcastHealthSnapshot](../toolkit-spring-common/src/main/java/io/github/javaquasar/hazelcast/toolkit/spring/actuator/HazelcastHealthSnapshot.java)
  share the passive offline decision between detailed capture and
  summary. Combine observed lifecycle events and the local client
  socket signal. Do not equate an unknown endpoint with a disconnected
  client without evidence. Preserve reason precedence, including
  `LIFECYCLE_NOT_RUNNING`, existing fields, redaction and member semantics.
  No map calls, distributed object enumeration or waiting for reconnect.
- Exercise all three indicators, lite-only strict and default policies,
  membership errors, disposal and reconnect races. In `HealthHttpTest`
  use `HttpFixture.offline()` with retained membership and no preceding
  disconnect event. In the configured readiness group expect 503 while
  liveness remains 200. Compare diagnostics and health decisions without
  requiring identical payloads. Keep existing detail-visibility tests.

### A3. Retriable Hibernate metrics registration

- Extend `HibernateMetricsTestSupport` and the three starter
  `HibernateMetricsContractTest` suites against their own Hibernate
  versions. Make unwrap fail once, then return valid statistics. The
  first error remains visible; the next explicit bind on that same
  registry must publish six counters and one gauge with current values.
- In [HibernateL2MetricsBinder](../toolkit-metrics-spring/src/main/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/HibernateL2MetricsBinder.java)
  coordinate identity-based state for both registries and statistics.
  Mark a registry complete only after successful registration. Do not
  leave a failed attempt permanently marked or let a concurrent caller
  mistake an in-progress bind for success. Avoid lock ordering with
  registry callbacks; use bounded concurrency tests.
- Fail partway through registration, then retry with distinguishable
  statistics. Assert live readings, not just meter counts. Reuse partial
  registrations only if they still observe the correct source; otherwise
  undo only owned additions. Never remove unrelated or pre-existing
  meters. Check repeated and concurrent calls on one and two registries,
  each region factory label, and startup without Micrometer or Hibernate.
  No new mandatory runtime dependency or automatic background retry.

## Packaged acceptance

Add three named tests in a shared `RuntimeRecoveryCompatibilityTest`
under [consumer tests](../gradle/consumer-tests/java). Run against staged
JARs, not test fixtures from another project or project classes:

- `managedMemberRejectsAnExistingOwner()`: two cluster names, one instance
  name, no map declarations, original sentinel and lifecycle intact.
- `lateHealthTracksDisconnectAndRecovery()`: a real local client, new
  monitor after disconnect and recovery without replacing either.
- `failedHibernateBindCanBeRetried()`: a controlled first failure,
  valid second bind and changing readings on the consumer's own stack.

Use [qualifyConsumer](../gradle/consumer-compatibility.gradle) to require
the exact class, test names, counters and one current
`RUNTIME_RECOVERY_RUN=` marker per cell. Reject missing, duplicate,
skipped, failed, stale and mixed-run evidence. Keep existing checks.
With exactly three new tests per cell the expected counts are:

| Boot | 5.5.0 | 5.6.0 | 5.7.0 | Total |
|---|---:|---:|---:|---:|
| 2.7.18 | 41 | 41 | 41 | 123 |
| 3.5.7 | 49 | 49 | 49 | 147 |
| 4.0.0 | 38 | 38 | 38 | 114 |
| Total | 128 | 128 | 128 | 384 |

Keep matching provider versions and the documented
[5.6.0 exclusion](compatibility-matrix.md#hazelcast-version-policy)
only where applicable. These are targets, not results. A count alone
does not qualify a cell. Keep Maven's 29 variants on 5.7.0 separate.

## Verification and handoff

Proposed focused commands for implementation, Java 17 and Bash:

```bash
set -euo pipefail
./gradlew :toolkit-runtime:test --tests '*HazelcastMemberFactoryTest' --rerun
for boot in 2 3 4; do
  ./gradlew ":toolkit-spring-boot$boot:test" --rerun \
    --tests '*MemberMapBindingTest' --tests '*MemberOwnership*Test' \
    --tests '*AutoConfigurationConditionTest' --tests '*HealthIndicator*Test' \
    --tests '*HibernateMetricsContractTest' --tests '*MetricsIntegrationTest'
  ./gradlew ":toolkit-spring-boot$boot:httpTest" --tests '*HealthHttpTest' --rerun
done
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
python3 -B scripts/check_meter_tests.py
python3 -B scripts/check_http_tests.py
git diff --check
```

Update the HTTP and meter report checkers for newly named tests without
weakening their existing requirements. Archive reports before cleaning.
Follow the [staging loop](plan-0.40.0.md#4-verification-and-stop-conditions)
with `0.48.0-SNAPSHOT` and a dedicated output directory. Freeze one
manifest, verify origins, all nine Gradle cells, 28 unchanged example
inputs and all Maven variants. Compare API and metadata reports against
the published pins and review deltas from 0.47. Update the matrix,
README, member and operations guides, upgrade notes and this plan with
actual scope, migration and evidence.

Require automatic [Compatibility](../.github/workflows/hazelcast-compatibility.yml)
and [Integration Tests](../.github/workflows/integration-tests.yml) on
the same reviewed PR head, including Docker proof, four tracing reports,
JMH smoke, binary upgrades and native comparison. Do not dispatch
duplicates. Stop on ownership leaks, false readiness, missing or stale
meters, unverifiable reports or unexplained compatibility changes. Report
failed, skipped and blocked cases separately. Review Stage A against the
[exit criteria](roadmap-to-1.0.md#approved-stages-to-100) before B.
No tag, GitHub Release or Maven Central action.

## Delegation

Planning used two read-only reviews on the base above: `gpt-6.3-astra`
high for ownership and API compatibility and `gpt-6.2-sol` medium for
health, metrics and test design. The coordinator checked the local stage
and repeated the health probe on three Hazelcast lines. Token usage unknown.

For implementation, the coordinator handled A1, shared contracts, Gradle,
the staged suite, documentation and all Gradle runs. Two independent
`gpt-6.2-sol` medium workers handled A2 and A3. A `gpt-6.3-astra` high
review identified callback contention, duplicate meter IDs, disconnection
during membership inspection and gaps in the packaged assertions.
Use one read-only [GitHub monitor](multi-agent-plan.md#github-monitor)
when a PR is requested. Workers do not commit, publish or spawn agents.

## Implementation decisions

- The starters specialize the no-map creation path only, using the
  existing configuration factory and fresh instance creation. Declarative
  maps already require fresh creation. No new public cross-module hook,
  configuration key or change to the runtime factory was needed.
- The same offline decision is used by detailed and aggregate health.
  A disconnect observed during membership inspection discards those
  counts without querying membership a second time. An inspection
  exception is not interpreted as a known missing socket.
- A Hibernate binding keeps the source behind partially registered
  meters so a retry can update live readings without removing application
  meters. A conflicting external meter fails explicitly. Do not wait
  inside a registry callback: overlapping binds to the same registry
  are rejected while other registries can progress. Partial meters can
  be visible before a retry; there is no automatic replay.
- The baseline Boot 3 regression run exposed implicit member adoption,
  false readiness in a real outage, suppressed retries and early return
  on overlap. Follow-up tests reproduced a callback timeout and a
  same-ID conflict, plus stale results in both HTTP views on a disconnect
  inside the membership read. These tests are separate from CI evidence.

## Local verification

The final Java 17 stage contained 350 files. Manifest SHA-256:
`88400b2f671f65f9379f079c7f7392b9a8365496aad919da01eb758bba3677ea`.
The sources were checked against the working tree; the 28 pinned
example inputs are unchanged. Compared with 0.47, class changes are
confined to the three starters, Spring common and metrics. The Java API
and configuration metadata findings against the 0.17.0 pins were
byte-identical to the 0.47 reports. No new overloads or binary risks
were reported. The member collision behavior still requires the
[migration review](upgrade-guide.md#0480-member-ownership-and-recovery).

All 384 staged Gradle tests passed across the nine cells above, with
no skips. Each cell reported all three recovery cases against the same
stage with a matching logging run ID. The Boot 3 / Hazelcast 5.7.0
verifier rejected twelve report mutations, including a mixed marker.
The Docker test was forced to run against `hazelcast/hazelcast:5.7.0`
and verified mapped-address access and single-member routing.

The final Java 17 build passed 1,101 module and example tests without
skips, including 90 HTTP and ten tracing cases. The HTTP and meter
report checks passed on all three starters.

All three Maven reports matched the final stage and shared one run ID.
All 29 variants passed on Hazelcast 5.7.0: 41 application launches on
Boot 2, 53 on Boot 3 and 41 on Boot 4 (135 total). These results cover
the working tree above the base commit, not a released version.

The HTTP and meter verifier unit tests passed. Of 54 Maven verifier
unit tests, 53 passed and the directory symlink test was skipped
because Windows did not permit creating the link. This is separate
from the Maven consumer application runs. Hosted CI and publication
are not part of this local verification.

## Merge and Stage A review

[PR #53](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/53)
merged as `327241338cedd3495794290a37f6c1fd7fad7ed3`. Its tree matches
tested head `e8a1bdaebcb51fc4a9d5c442d9bc7911ac29bb2f`. All 32 checks
passed on the first attempt. [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52742272583)
verified all 384 Gradle cases without skips, 22 JMH smoke cases, Boot 4
AOT and [native comparison](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52742272583/job/163242117132).
The baseline and [Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52742272695)
provided independent Docker proof. Four tracing reports each passed
ten tests on the same head.

The starter lifecycle tests cover close, failed refresh and explicit
borrowing. All nine consumer cells exercised collision rejection,
disconnect and recovery, and live metrics after retry. Together with
the [migration guide](upgrade-guide.md#0480-member-ownership-and-recovery)
this satisfies [Stage A](roadmap-to-1.0.md#approved-stages-to-100).
No tag, GitHub Release or Maven Central publication followed.
