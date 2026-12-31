# 0.53.0 plan: operational contracts across a reconnect

**Status: merged without release. Stage C remains open.** This is part of
[Stage C](roadmap-to-1.0.md#approved-stages-to-100), within the
[configuration and operations review](library-audit.md#architecture-and-compatibility).
Base: main `abddf01c913dbce3d2791a8ff6b2c90eaaca01bd` after
[PR #57](plan-0.52.0.md#merge-and-ci). The development version is
`0.53.0-SNAPSHOT`. See [unreleased notes](unreleased.md).

## Consumer outcome

A service must not be sent traffic because it returned a membership
view collected across a known disconnect. An operator must be able to
distinguish this case from stopped lifecycle, zero members and a failed
lookup, without adding a network probe or rewriting dashboards.

1. Correct the shared passive snapshot, with a failing regression first.
2. Check what operators see on the wire and in startup warnings.
3. Prove the existing Micrometer queries and the required tests survive
   the change. Do not redesign logging or metrics in this milestone.

## Interrupted membership read

The [operations guide](actuator-operations.md#passive-http-contract-tests)
already says a disconnect during inspection invalidates counts.
[Monitor](../toolkit-spring-common/src/main/java/io/github/javaquasar/hazelcast/toolkit/spring/actuator/HazelcastHealthSnapshot.java)
on the planning base stored a volatile boolean. A disconnect set it and
a reconnect cleared it. The final check could see the same value it saw
at entry. The original
[HTTP fixture](../gradle/http-contract/java/io/github/javaquasar/hazelcast/toolkit/http/HttpFixture.java)
tested a disconnect that persists, not both events within one lookup.

**Reproduced on the planning base.** A Java 17 JShell probe used the
0.52.0 Spring common JAR with Hazelcast 5.5.0, 5.6.0 and 5.7.0 in
separate runs. The JAR hashes matched the saved Boot 3 first-start
inventories for the [local stage](plan-0.52.0.md#local-verification).
Each run used a running lifecycle, a client with a non-null socket and
one cached data member. A proxy delivered events synchronously to the
registered listener inside `Cluster.getMembers()`, immediately before
returning that same member. The probe called `Monitor.capture(true)`.

| Events in that call, in order | Observed on all three | Required |
|---|---|---|
| None | UP, 1 member | Unchanged |
| CLIENT_DISCONNECTED, CLIENT_CONNECTED | **UP, 1 member** | DOWN, all three counts -1, CLIENT_DISCONNECTED |
| None on the next call | UP, 1 member | UP if the fresh view is usable |
| CLIENT_DISCONNECTED only | DOWN, -1, CLIENT_DISCONNECTED | Unchanged until recovery |

This demonstrates a lost transition in toolkit code, not the frequency
of an outage, provider misbehavior or an observed HTTP response. No real
network, Spring context or old-version equivalence was involved.

### Implementation decision

The monitor now holds a connection token in an `AtomicReference`.
A disconnect clears it. A reconnect installs a fresh token only if the
reference is empty, so a duplicate connected event leaves it unchanged.
Each capture saves the token before socket inspection and checks identity
after socket and membership inspection. It rejects a missing token, a
missing socket or a changed token, even if a newer read already succeeded.
A reconnect restores eligibility for a **new** observation, never the
old counts. Listener registration and close semantics are unchanged.
Unlike a resettable flag, a token lets overlapping readers check their
own observation independently. The monitor never retries the read,
sleeps, holds a lock across provider calls, adds a listener per request
or probes a map.

**Regression sequence.** Extend the existing shared fixture with a
one-shot event pair, keeping the cached member and socket intact. Prove
the failure on the old implementation before changing the monitor.
Use a fresh event injection for each endpoint: two independent monitors
receive lifecycle events, and the first request consumes the stub.
Use bounded latches, not sleeps, for a second control in which one
capture is paused inside membership, a disconnect and reconnect occur,
and a newer capture completes before the old one is released.

| Observation | Acceptance on Boot 2, 3 and 4 |
|---|---|
| Interrupted readiness, contributor explicitly included | HTTP 503 DOWN; client disconnected, lifecycle running, cluster state unknown and total, data and lite counts -1. No stale positive count. |
| Interrupted aggregate summary | HTTP 200 DOWN with the same unavailable counts and only the nine documented fields. No extra reason or connection flag. |
| Liveness and recovery | Liveness stays 200 UP. A new valid read recovers immediately; a missing socket, empty view or strict lite-only policy must still fail. |
| Other controls | A stopped lifecycle still wins. A lone CONNECTED event is not a disconnect. A socket inspection exception alone is not proof of disconnection. Members remain unaffected. |
| Overlap | The old read fails, the new read can succeed. No second membership lookup on behalf of the interrupted request; listener cleanup still works. |

The expected behavior change is one conservative DOWN result for each
interrupted read, possibly a transient readiness 503. It does not assert
that the connection is still down when the response arrives. Events not
delivered to the monitor and events after the final check are outside
this guarantee. No readiness group is added automatically.

## Operator-visible contracts

### Passive HTTP and startup warnings

- Extend [HealthHttpTest](../gradle/http-contract/java/io/github/javaquasar/hazelcast/toolkit/http/HealthHttpTest.java)
  and reuse the strict summary assertions. Check exact toolkit detail
  keys per scenario, not the entire Boot envelope. In the normal visible
  fixture require `instanceName`, `clusterName`, `mode`, `clusterState`,
  `lifecycleRunning`, three counts and the appropriate `connected` or
  `liteMember`; `reason` appears on the corresponding DOWN path.
  Keep the existing visible name-inspection failure control with
  `instanceName=unknown` and an error. Do not copy its exception text
  into the summary or hidden details. Reject an added address, an
  unexpected error and extra hidden toolkit fields. Preserve direct
  route 404s when components are hidden. Do not redefine Spring's
  authentication or error response.
- Apply a health-specific passivity check after startup. Allow the
  existing name and local configuration reads without relaxing the
  stricter summary check. Verify no cache initialization, entry access,
  distributed object creation or active checks. Include a deliberately
  forbidden call in a negative fixture to prove the assertion works.
- [Startup diagnostics](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/StartupPropertyDiagnosticsTestSupport.java)
  already check warning text, level, order, silence and an indexed
  validation failure. Extend the captured JUL record checks to reject
  attached throwables and nonempty parameters, even when the displayed
  text matches. Use synthetic records as negative controls. Check the
  three [documented corrections](../README.md#troubleshoot-first-startup),
  not arbitrary aliases. Preserve the existing NONE, supplied instance,
  member, Boot 3 opt-in and Boot 4 generated-definition tests. Do not
  turn the whole Spring startup log into a public text format.

### Meter compatibility

Keep the [15 reviewed raw names](plan-0.25.0.md#reviewed-meter-inventory),
types, readings and tags. Eight Near Cache IDs per target use `cache`
and `kind`; the tagged variant adds `client`. Seven Hibernate IDs per
factory use `regionFactory`. Reuse the [existing controls](micrometer-compatibility.md)
for exclusions, mixed schemas, retries and cleanup. No new meter or
automatic enablement. The two-client experiment stays experimental.

In [HazelcastNearCacheMetricsBinderTest](../toolkit-metrics-spring/src/test/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/HazelcastNearCacheMetricsBinderTest.java),
give the nine invalid logical ID inputs and both registration orders
stable case labels, independent of argument values or JUnit formatting.
Require the 32-character positive and 33-character negative boundaries
for both binder constructors. Verify same-name maps retain 16 distinct
IDs and independent readings in both orders. Do not change the accepted
syntax or use real endpoint names as tags.

## Evidence that the tests ran

The coordinator exercised the existing Python checkers against local
0.52.0 XML, replacing parsed elements **in memory only**. Correct
reports passed. Both checks rejected a skipped case. These are gaps
in test verification, not observed production changes.

| Mutation | Existing result | Required result |
|---|---|---|
| Change a testcase class in Boot 3 SummaryHttpTest or MeterContractTest | Both passed | Reject wrong class even with a valid method name |
| Duplicate a testcase and update the count | HTTP rejected it, meters passed | Reject duplicate required case |
| Change the suite package only | HTTP rejected it, meters passed | Require expected fully qualified suite, not a suffix |
| Remove all nine alias cases and both registration orders, adjusting the binder suite from 44 to 33 | Full meter checker passed | Reject each missing named case independently |

Strengthen [HTTP](../scripts/check_http_tests.py) and
[meter](../scripts/check_meter_tests.py) checks in place. Validate the
expected module, task, file, suite, testcase owner, counts and outcomes.
Require the new named cases once, retain all existing required cases
and allow unrelated passing additions. Preserve parameterized names.
Assert the specific rejection in [HTTP fixtures](../scripts/test_http_checks.py)
and [meter fixtures](../scripts/test_meter_checks.py). Use real-shaped
positive fixtures with class names and controls for missing, skipped,
duplicate and substituted evidence. Do not replace these with totals.

The current startup suites have 16/17/17 cases on Boot 2/3/4. Verify
their named coverage separately in the existing Compatibility baseline
after the starter tests. Include the inherited `CapturedOutput` method
and the two line-specific controls. Do not treat the optional metrics
gate as proof of startup coverage. Use the existing clean HTTP execution
and fresh starter reports; avoid new workflows or raw diagnostic uploads.

## Verification and handoff

The coordinator resolved these starter dependencies offline on Java 17.
Both classpaths select Hazelcast 5.7.0. Do not infer the meter test
runtime from the isolated servlet tests or from a published application.

| Boot | Micrometer core in httpTest | Micrometer core in test |
|---|---|---|
| 2.7.18 | 1.9.17 | 1.12.13 |
| 3.5.7 | 1.15.5 | 1.12.13 |
| 4.0.0 | 1.16.0 | 1.16.0 |

**Suggested change order.** Keep each regression with its fix.

1. Shared monitor and deterministic HTTP interruption/recovery tests.
   Require independent review of the concurrency boundary before merging.
2. HTTP schema, passivity and warning assertions with scenario checks.
3. Meter cases and evidence checks. Keep checker edits with their own
   negative controls. Update the [operations guide](actuator-operations.md),
   [meter guide](micrometer-compatibility.md), [upgrade guide](upgrade-guide.md)
   and milestone notes with the verified behavior and remaining limits.

Run from a disposable checkout, with Java 17 and a working Docker
engine. Use a single Gradle coordinator. Preserve earlier evidence
before cleaning. First run the new failing tests on the old code;
after the correction run all affected suites. For example (Bash):

```bash
set -euo pipefail
./gradlew clean
./gradlew :toolkit-spring-boot3:httpTest --tests '*HealthHttpTest'
./gradlew :toolkit-spring-boot{2,3,4}:httpTest --no-build-cache --rerun-tasks
python3 -B scripts/test_http_checks.py
python3 -B scripts/check_http_tests.py
./gradlew --parallel --max-workers=3 \
  :toolkit-spring-boot2:test --tests '*Boot2MapListenerIntegrationTest' --rerun \
  :toolkit-spring-boot3:test --tests '*Boot3MapListenerIntegrationTest' --rerun \
  :toolkit-spring-boot4:test --tests '*Boot4MapListenerIntegrationTest' --rerun
./gradlew :toolkit-metrics-spring:test --tests '*HazelcastNearCacheMetricsBinderTest'
for b in 2 3 4; do
  ./gradlew ":toolkit-spring-boot$b:test" --tests '*StartupPropertyDiagnosticsTest' --tests '*HazelcastToolkitHealthIndicatorTest'
done
mkdir -p build
touch build/container-start
export HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0
./gradlew build --rerun-tasks --no-build-cache
python3 -B scripts/check_testkit_container.py --since build/container-start
python3 -B scripts/test_operational_checks.py
python3 -B scripts/check_operational_tests.py
python3 -B scripts/test_meter_checks.py
python3 -B scripts/check_meter_tests.py
python3 -B scripts/check_http_tests.py
git diff --check
```

Run full starter suites **after** filtered tests.
No skipped Docker cases. The previous 90 HTTP and 50 startup cases
are controls, not sufficient pass counts. Recheck all three examples
against the same fresh staged artifacts. Use automatic
[Compatibility](../.github/workflows/hazelcast-compatibility.yml) and
Integration Tests at the reviewed PR head for nine packaged cells,
Maven, Java API and metadata review, upgrades, Docker, four tracing
reports, AOT/native and JMH. Confirm no public signature, default,
dependency or meter inventory change. Do not claim the HTTP harness
ran against older providers merely because the packaged consumers did.

**Delegation.** Planning used a passive HTTP reviewer
(`gpt-6.3-astra`, high) and a meter test designer (`gpt-6.2-sol`,
medium). The coordinator verified the race, resolved classpaths,
examined startup records and exercised the report checkers on copies.
No fresh full build, HTTP run, real outage or CI run was performed for
planning. Token usage unknown.

During implementation two independent writers (`gpt-6.2-sol`) covered
HTTP and meter tests and their checkers. The coordinator owned the monitor,
startup checks, shared contracts, workflow and final verification.
Independent review (`gpt-6.3-astra`, high) accepted the concurrency fix
and identified two gaps in CI: missing workflow paths and missing checks
for the Boot 3 concurrency tests. Both were corrected and reviewed again.
The read-only GitHub monitor (`gpt-6.2-sol`, low) checked the PR runs
and their tracing, Docker and benchmark evidence.

## Local verification

These are working-tree results based on `abddf01`, not CI or release
evidence. Before the fix, the interrupted readiness request returned
200, the summary missed DOWN and an overlapping older read returned UP.
The startup warning assertion also accepted hidden parameters. All four
regressions passed after the changes. The additional socket control
checks that the invalidated observation skips membership entirely.
All 18 report-checker tests passed, including independent substitutions
and skips of the two Boot 3 concurrency cases.

The local `0.53.0-SNAPSHOT` stage contained 350 files. Manifest SHA-256:
`d8207136153b39d58f1a0cde813dc85587b7f59709a3c000ddb468d972baa09a`.
Comparing the contents of all ten production JARs with the 0.52.0
stage confined changes to `HazelcastHealthSnapshot` and its nested
classes in Spring common.

All nine Gradle cells passed without skips on this stage: 52, 60 and
49 cases on Boot 2, 3 and 4 respectively for each Hazelcast version
(5.5.0, 5.6.0 and 5.7.0), 483 cases in total. The unbounded Near Cache
observation remained `NOT_CONVERGED` in every cell. Strict and TTL
controls passed. Readiness is not a [freshness guarantee](upgrade-guide.md#0500-read-freshness).
Maven passed all 29 variants (41, 53 and 41 launches respectively).
Of the separate Maven harness tests, 53 passed and one Windows symbolic
link test was skipped for lack of privilege. No consumer launch was skipped.

The first parallel build exposed an unrelated test isolation problem.
The Boot 4 listener test received zero entry-added events while Boot 2
was using the same cluster, map and key. Boot 4 logged two members;
the second write can update the first entry instead of adding one.
The [shared fixture](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/boot/EmbeddedHazelcastTestConfiguration.java)
now uses a unique cluster name, an ephemeral loopback port and no
discovery. The three listener tests passed in parallel without changing
the assertion or its timeout. This fixture is not published.

The repeat Java 17 build passed with all three starter suites forced
to rerun. Fresh XML across the build and reruns showed 1,160 tests,
no failures or skips. This includes 105 HTTP cases (14 summary and
21 health per Boot line), 53 startup diagnostics (17/18/18) and
213 cases in the 16 meter-checked suites. The operational checker
also verified both interrupted observations in the Boot 3 indicator
suite. The test kit proved mapped-address routing on
`hazelcast/hazelcast:5.7.0`. All 19 Docker cases in eight Boot 3
suites executed.

An older local metrics class (`HibernateL2MetricsBinder$Registration`)
survived a forced rebuild in the default output directory. It was
absent from the isolated stage. After cleaning the metrics compilation
output and rerunning that module's build and tests, all ten local JARs
matched the staged files entry by entry. Use a clean checkout or empty
staging outputs when comparing packages.

Two offline comparisons with different run IDs reproduced the
[0.52.0 normalized findings](plan-0.52.0.md#local-verification)
for both Java API and configuration metadata on Windows. The review
accepted the same 77 API findings against 0.17.0; none were added.
All 37 metadata findings remained advisory.

All three upgrade pairs from 0.17.0 passed on this manifest, including
unchanged and recompiled callers, negative compilation controls and the
Boot 3 scanner case. Both callers on each Boot line retained identical
class bytes after recompilation. The logging checks passed with Gradle
module metadata and with POM-only resolution.

## Merge and CI

[PR #58](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/58)
merged as `0fc1be7128552a75f90e31635d0d43fa4b4b8921`. Its Git tree
matched reviewed head `e78169439e9a99aba89a0899a0e234ed39d38061`.
All 32 checks passed on the first attempt, including
[CodeQL](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52883570779)
and [Release tooling](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52883573330).

[Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52883573274)
passed the 105 passive HTTP cases and the startup, interrupted-read
and meter checks. All nine Gradle cells (483 cases), Maven (29 variants,
135 launches), three upgrade pairs and both logging modes passed.
Java API and metadata findings matched the local results after newline
normalization. AOT, two native catalog builds, their comparison and
the 22-case JMH smoke passed.

Compatibility produced three tracing reports and
[Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52883573339)
produced a separate fourth. Each recorded ten passing tests on the PR
head. Both workflows confirmed Docker mapped-address routing. No tag
or publication followed the merge.

## Scope limits

This is a correction to the documented passive
contract, not a new availability policy or a 1.0 freeze. No active
probe, endpoint exposure, new public API, logging backend change,
exporter schema, multi-client promotion, support expansion or release.
Revisit optional dependencies, adapter duplication, support tiers,
deprecations and migration windows separately within Stage C. Do not
start Stage D or assign the next milestone here.
