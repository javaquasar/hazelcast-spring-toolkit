# Hazelcast Toolkit: library audit for the 1.0 decision

**Audit record.** The maintainer subsequently approved the sequential
route A -> B -> C -> D, not every option below. Reviewed main
`ca3a37746793fad4931269283ac85f1bf19e813a` (0.47.0-SNAPSHOT).
[Approved stages](roadmap-to-1.0.md#approved-stages-to-100) |
[Approval rule](../AGENTS.md#roadmap-approval)

**Recommendation:** make existing Spring applications safe to start,
operate and upgrade before expanding the public API. The most serious
observed failure is not a missing feature: a context can obtain a member
from the wrong cluster and shut it down. A second failure can give an
operator a false positive while a client is offline. Treat both as
blockers for a stable contract. Neither is evidence of a production incident.

## What already works

| Consumer task | Evidence to keep | Boundary |
|---|---|---|
| Start with one starter, then configure a client or member | [First start](../README.md#first-run-without-a-cluster), typed properties, customizers, minimal classpaths | Minimal startup does not exercise JPA, Actuator or every optional dependency. |
| Share data across services | Compact serializers, scanner SPI, Spring-managed resolution, map and topic listeners; [development history](roadmap-to-1.0.md#delivery-order) | Serializer compatibility across rolling schema changes and application-level event processing need their own contracts. Do not promise exactly-once delivery. |
| Cache application data | Native Spring Cache, JCache, Hibernate L2 and client Near Cache; [tested rule selection](plan-0.47.0.md#local-implementation-evidence) | A local hit proves neither freshness after reconnect nor correctness of an application's keys. |
| Diagnose an outage | [Passive diagnostics](actuator-operations.md), meter and endpoint checks, tracing and [performance probes](performance.md) | Membership is not an operation on a specific map. A JMH smoke run is not a service-level objective. |
| Upgrade an existing application | [Staged consumers and rollback](upgrade-guide.md), [Java comparison](java-api-compatibility.md), Maven profiles and Gradle matrix | Build-tool coverage differs. A passing rebuilt example is not evidence that an unchanged application binary links. |

## Runtime findings

Priority describes impact and confidence, not a version assignment.
The following probes used local Java 17 and staged toolkit JARs, not
project class directories. They are diagnostic experiments, not committed
regression tests. Repeat each as a failing automated test before a fix.

### High: named member ownership

**Reproduced on Boot 2.7.18, 3.5.7 and 4.0.0 with Hazelcast 5.7.0.**
[HazelcastMemberFactory.startMember](../toolkit-runtime/src/main/java/io/github/javaquasar/hazelcast/toolkit/hazelcast/HazelcastMemberFactory.java)
uses get-or-create for a named member when the declarative map list is
empty. This was an [intentional legacy behavior](plan-0.36.0.md), not
a regression introduced by the last milestone.

1. In a fresh JVM create an external member with a unique name and
   cluster A, loopback only, port zero and discovery disabled. Do not
   register it as a Spring bean.
2. Start an annotation context with Boot auto-configuration, member mode,
   the same instance name, cluster B and no map declarations. Keep the
   same network isolation through a customizer.
3. The Spring instance was identical to the original and reported cluster A.
   The factory logs the requested cluster, not the instance's actual one.
   After closing the context the original lifecycle reported not running.

**Impact:** unexpected reads or writes to A and interruption of another
owner in the same JVM. No cross-process reproduction or data loss is
claimed. Until resolved, use distinct member names in a shared JVM and
do not rely on implicit adoption.

**Preferred decision:** require a fresh instance for starter-managed
creation, rejecting name collisions atomically. Do not silently change
direct factory callers. Intentional sharing needs an externally owned
bean with explicit destruction policy, or an opt-in non-owning path if
demand warrants it. Checking cluster name alone cannot establish ownership.
Test same and different clusters, two racing contexts, failed refresh,
normal close, customizer-renamed members and the existing maps path.
The owner stays live; a newly owned member still stops exactly once.

### High: health initialized offline

**Reproduced on Boot 3.5.7 and Hazelcast 5.7.0.** Connect an ASYNC
reconnecting client to one isolated member. Stop the member, wait for
`CLIENT_DISCONNECTED`, then install a new
[health monitor](../toolkit-spring-common/src/main/java/io/github/javaquasar/hazelcast/toolkit/spring/actuator/HazelcastHealthSnapshot.java).
With a null local socket, `capture(true)` returned `up=true`,
`connected=true` and one data member. The monitor missed the earlier
event. The diagnostics summary already checks the socket, but detailed
health uses a different path. This tests the shared snapshot, not an
HTTP request or every reconnect strategy.

Unify the passive decision, preserving the public fields. Verify both
views before and during disconnect, late installation, reconnection on
the same client, lite-only membership and shutdown. Test supported
provider lines before relying on any one socket signal. No distributed
operations or new connection attempts from health checks.

### Medium: a failed metrics bind suppresses a retry

**Reproduced with Boot 3.5.7, Hazelcast 5.7.0 and added Micrometer core
1.15.5.** Construct [HibernateL2MetricsBinder](../toolkit-metrics-spring/src/main/java/io/github/javaquasar/hazelcast/toolkit/metrics/spring/HibernateL2MetricsBinder.java)
with a plain object lacking `unwrap` and default toolkit properties.
Bind twice to one `SimpleMeterRegistry`. The first call threw
`IllegalStateException`; the second returned normally with zero meters.
The registry is marked before extraction. This failure injection proves
retry suppression, not how often real Hibernate factories fail.

Only record success after registration. Test a transient failure followed
by success, partial registration, repeated calls and concurrent registries.
Expect one set of seven meters per registry; preserve unrelated meters.
Review synchronization of the statistics identity set separately; no
concurrent failure was reproduced.

### Smaller finding and open questions

- **Reproduced, limited scope:** [a repeated port on a bracketed
  address](bracketed-address-candidate.md#baseline-experiment) passed
  configuration checks on nine classpaths. No network destination was
  tested. Group with startup validation only if approved.
- **Unverified:** in the [two-client experiment](multi-cluster-decision.md),
  combine failed listener removal with route detach, reconnect and a new
  event. Assert no callbacks on the detached route, a working peer and
  two live borrowed clients. A DOWN route alone is insufficient proof.
- **Unverified:** test a clean rolling restart separately from abrupt
  single-member loss. Use explicit backups, wait for replication, compare
  seeded keys and check recovery. Do not infer persistence from backups.

## Architecture and compatibility

Keep Java 17, the runtime and scanner SPI, separate Boot adapters and
the optional integrations. Wholesale starter consolidation would mix
different Spring, JPA and Hibernate contracts. The useful unit of reuse
is factory construction and mapping, not Boot conditions or bean names.

| Decision before freeze | Evidence and proposed policy | Acceptance |
|---|---|---|
| Public versus experimental | The local Java comparison against the 0.17.0 pins lists 77 findings across ten artifacts, including three overload reviews and no reported binary or source-only risks. Public Boot 3 types such as `MultiClientBindings` and `HazelcastClientRegistry` still expose an experiment. | Give each changed surface a disposition. Do not silently change record constructors or imply failover. Compile old callers, then run unchanged and recompiled consumers, including overload and null cases. |
| Configuration and operations | Local metadata reports 40 to 46, 52 to 54 and 50 to 51 keys for Boot 2, 3 and 4 respectively. These are IDE entries, not effective behavior. | Compare binding, defaults, precedence, failure text, metric names, tags and HTTP fields. Keep value-free diagnostics. Publish a migration or document why no change is needed. |
| Adapter maintenance | Boot 2 and 3 factories in `HazelcastToolkitBeans` and Boot 4 wiring in `HazelcastToolkitAutoConfiguration` repeat mapping. Boot 3 includes JCache at runtime unlike 2 and 4. Metrics compiles against runtime properties. | Test minimal, optional and standalone consumers first. Extract shared mapping only where behavior matches. Preserve bean names, back-off, customizer order, legacy overloads and intentional dependency differences. |
| Support and retirement | The [matrix](compatibility-matrix.md) is evidence for specific combinations. [Old scanner semantics](upgrade-guide.md#optional-scanner-migration) are not interchangeable with the replacement. | Keep Boot 2 as a tested legacy line unless a retirement decision includes notice and migration. Retain the deprecated scanner during that window. Explicitly classify C2 and C3 before promising stable support. |

### Stage C adapter review after PR #58

This follow-up describes main `0fc1be7`, not the original audit revision.
It records observed behavior, not a decision to consolidate starters.

**Repeated mapping.** Compare [Boot 2](../toolkit-spring-boot2/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot2/config/HazelcastToolkitBeans.java),
[Boot 3](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/HazelcastToolkitBeans.java) and
[Boot 4](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/HazelcastToolkitAutoConfiguration.java).
The client and member methods pass the same resolved names, addresses,
network settings and Compact package to the factories. Managed factory
methods preserve ordered customizers and Spring serializer lookup. Their
bean names, `hazelcastClientFactory` and `hazelcastMemberFactory`, also
name public methods retained for direct callers. Replacing the managed
methods with those overloads would lose the Spring resolver.

**Differences to preserve.**

| Boundary | Why the adapters differ |
|---|---|
| Member map binding | Boot 2 passes `false` to the shared empty-list handling flag; Boot 3 and 4 pass `true`. The [binding tests](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/MemberMapBindingTestSupport.java) distinguish retained YAML shapes from flattened values. |
| JCache absent | Boot 2 and 3 use a separate entry that checks exclusions of the original configuration. Boot 4 selects the IMap binder inside the main configuration. Excluding the original entry must not activate its replacement. |
| Boot 3 multi-client | [SingleClient](../toolkit-spring-boot3/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot3/config/SingleClient.java) gates single-client wiring. The experimental mode rejects the single-client diagnostic endpoint option. |
| Boot 4 listeners | [IndexedMapListeners](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/IndexedMapListeners.java) selects the listener index for the AOT experiment and otherwise retains the ordinary bean factory. |

**Observed startup difference on 0.53.0.** With the JCache API present but no
manager bean, enabling [manual diagnostics](actuator-operations.md#when-the-maps-route-is-missing)
prevented startup on Boot 2 and 3. Boot 4 started without the route.
Boot 2 and 3 declared the controller before JCache auto-configuration;
[Boot 4](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/HazelcastDiagnosticsAutoConfiguration.java)
checks for both beans after it. Adding a manager condition to the early
factory risks suppressing the controller even when the starter supplies
the manager later. An application-supplied manager alone cannot test
this case. The [direct binder classpath](micrometer-compatibility.md#using-binders-without-a-starter)
is a separate issue from controller registration.

The [0.54.0 change](plan-0.54.0.md#p1-controller-registration) moves
managed registration after JCache on Boot 2 and 3. It keeps the original
factory methods callable. The duplicated mapping and intentional
adapter differences above remain in place.

**Planning baseline (0.53.0).** On Java 17 the three starters' registration,
auto-configuration condition and member map binding suites passed,
as did Boot 3's `rejectsSingleClientOptions` and Boot 4's `ListenerAotTest`.
The 275 cases (90/92/93 by Boot line) had no failures or skips. This
focused run did not test HTTP or build a native image.

**0.54.0 local coverage.** All 18 new servlet cases passed. With diagnostics
enabled, all three starters returned 404 without a manager and 200 with
the seeded map for both manager sources. The no-API JVMs also verified
that toolkit configuration was present. See the [HTTP contract](actuator-operations.md#passive-http-contract-tests).

## Product options

These are hypotheses about developer needs, not user research. Ask for
an application, its failure mode and the desired outcome before expanding
scope. Start with a runnable application; add a library API only when
independent consumers need the same policy and existing hooks fall short.

**Recommended addition: a cache application under failure (medium).**

- Extend the [annotation example](../example-spring-boot3/samples/cache-annotations).
  On Spring 6.2.12, a direct `SimpleKeyGenerator.generateKey` probe for
  (tenant, id) versus (tenant, id, title) produced unequal keys. This is
  not a defect in the current scalar example. Use an explicit shared key
  compatible with the configured cache type. Verify two tenants with
  the same ID, delimiter collisions, update, targeted eviction and a
  typed-key mismatch in native and JCache modes. Never change existing
  key formats implicitly; demonstrate invalidation or a versioned cache.
- Turn the [bounded read work](plan-0.39.0.md) into a runnable service
  example. Separate missing data, overload, disconnection and expired
  wait. Bound queued work and demonstrate recovery without closing the
  shared client. Timing out does not prove a write was cancelled.
- Warm a Near Cache, disconnect the reader, update and delete through a
  second client, reconnect and compare against an uncached control.
  Agree a freshness budget with the application owner before testing.
  Report stale values and time to convergence; recommend bypass for
  strict reads if the budget cannot be met. No claim of strong consistency.

**Alternative: member data integration (large).** Use an existing member
customizer to wire a Spring-managed loader/store to a disposable backing
store. Exercise cold reads, writes, deletes, failure and restart from a
separate client. Start with write-through, explain where the code runs
and measure blocking cost. Defer write-behind, a new YAML mapping and
database dependencies until ownership and recovery requirements are known.
Hazelcast already defines the storage modes. [MapStore configuration](https://docs.hazelcast.com/hazelcast/5.7/mapstore/configuration-guide)

**Further option, not a prerequisite:** if consumers need conditional
updates, compare an application-owned single-entry command with a
read-modify-write loop under contention. Require serialization, duplicate
delivery and timeout tests; do not introduce transparent retries or a
distributed transaction API. Use the provider's existing operation.
[Hazelcast entry processors](https://docs.hazelcast.com/hazelcast/5.7/data-structures/entry-processor)

**Measurement across options:** capture reproducible p50/p95/p99, throughput,
allocations, error counts and recovery time on fixed hardware and data.
Compare tracing and Near Cache separately against disabled controls.
Separate loopback, network and reconnect runs. Record the workload,
warmup, forks and raw samples before proposing regression thresholds.
Do not gate on absolute timings from shared CI runners.

## Distribution

The [registry](release-registry.md) records 0.17.0 as the comparison
baseline. The 30 development milestones from 0.18.0 through 0.47.0
are not 30 required uploads. This is a repository observation, not a
live Maven Central or GitHub availability check.

| Gap in the checked-in process | Proposed gate before a stable release |
|---|---|
| [Version resolution](../scripts/resolve-release-version.mjs) accepts an ordinary dispatch by final version. The [workflow](../.github/workflows/release-central.yml) checks main explicitly for historical dispatch. Version equality alone does not establish reviewed main history. External environment protections were not inspected. | Prove ordinary dispatch uses the approved main revision; verify a release tag's target against reviewed main history. Test wrong branch, wrong SHA and a valid historical exception with local fixtures only. |
| [API input validation](../scripts/api_inputs.py) requires a snapshot. Rebuilding examples from the signed bundle does not establish unchanged-binary compatibility. | Compare the exact final payloads, or demonstrate equivalence to the qualified stage and account for versioned metadata. Run Java, configuration and three binary upgrade pairs before upload. Retain hashes and negative controls. |
| [Gradle](../experiments/upgrade/build.gradle) reads shared pins while the [upgrade harness](../experiments/upgrade/upgrade.py) also requires literal 0.17.0. | Keep the frozen long-jump fixture distinct from a rolling published baseline. Simulate rotation without replacing evidence or accidentally testing the old artifacts twice. |
| An ordinary USER_MANAGED upload can produce a GitHub Release marked latest before Central verification. | Keep notes draft or pending until all expected public POMs and JARs and published consumer checks pass. Test pending and rejected states. Never infer publication from an upload or retry an ambiguous upload. |

Prefer one reviewed cumulative inventory and a direct upgrade rehearsal.
Include [Boot 2 logging](upgrade-guide.md#boot-2-logging): an old caller
of `Logger.atInfo()` may need source changes and a rebuild despite the
clean toolkit binary-risk column. Exercise rollback of code, configuration
and cached data. Check cumulative notes against all included milestones.
The [packaging policy](release-publishing.md) expects 35 files per module
in an optimized ten-module ZIP. Neither the ZIP nor the 350-file local
development stage measures Portal quota. Compare actual usage separately
after any authorized publication.

## Evidence and limits

- Four independent read-only reviews, at most two at once:
  `gpt-6.3-astra` high for architecture/API and release engineering;
  `gpt-6.2-sol` medium for application workflows and lifecycle. The
  coordinator checked source, local reports and selected runtime cases.
  Token usage unknown. No savings estimate.
- Local stage manifest SHA-256:
  `a5841e5ebbc631d444cc70c6b972cce7bcd1f1675cb6e7cb1a9d68162173fd91`.
  Verify the 350 files and reconstruct JShell classpaths from the
  corresponding first-start runtime hashes. The added Micrometer core
  JAR is specific to the metrics probe. The probes did not run in CI.
- [Recorded local verification](plan-0.47.0.md#local-implementation-evidence):
  1,061 module/example tests, 357 staged Gradle tests and 29 Maven
  variants (135 launches). Do not combine these into a unique test count.
  Gradle covered three Boot lines against 5.5.0, 5.6.0 and 5.7.0.
  Apply the [5.6.0 exclusion](compatibility-matrix.md#hazelcast-version-policy)
  only with the affected Hazelcast Spring dependency. Maven tested 5.7.0.
  No mixed-version cluster or arbitrary patch guarantee follows.
- [Recorded PR checks](upgrade-guide.md#ci-confirmation-for-0470) include
  separate Docker evidence, tracing and native comparison. This audit
  did not rerun the full build, hosted workflows, native images or Docker.
  No live release actions, production workload, external demand study
  or comprehensive dependency review were performed.
