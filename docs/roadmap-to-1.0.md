# Hazelcast Toolkit Roadmap Through 1.0

Milestone numbers describe an order of work, not a publication schedule.
Use [snapshot development](release-publishing.md#development-milestones)
and track merged work in [unreleased notes](unreleased.md). Check the
[compatibility matrix](compatibility-matrix.md) for the development branch.
For consumers, check the artifacts on Maven Central for the chosen version.
Use [main plus version tags](release-publishing.md#hybrid-release-strategy)
for ordinary releases. Register deferred standalone milestones in the
[release registry](release-registry.md). Use historical preparation only
to ship one of them without including later work.

**Approved route: A -> B -> C -> D.** The maintainer approved the
sequential route following the [library audit](library-audit.md) and
accepted [Stage B](plan-0.50.0.md#merge-and-stage-b-decision) after PR #55.
Stage C began with [Java API review and upgrade evidence](plan-0.51.0.md#merge-and-ci)
in PR #56. [PR #57](plan-0.52.0.md#merge-and-ci) checked configuration
metadata against effective settings. [PR #58](plan-0.53.0.md#merge-and-ci)
corrected passive health across reconnects. [PR #59](plan-0.54.0.md#merge-and-ci)
aligned manual diagnostics across starters, verified standalone metrics
and recorded adapter differences. The maintainer then approved the
[compatibility policy](#approved-compatibility-policy) in full.
The maintainer accepted [Stage C](#stage-c-exit-assessment) after
[PR #60](plan-0.55.0.md#merge-and-ci). The [combined 0.55.0 release](#combined-0550-release)
is available on Maven Central. Stage D began with
[direct upgrade and cold rollback](plan-0.56.0.md#merge-and-ci) in PR #63.
[PR #64](plan-0.57.0.md#merge-and-ci) added verification of the exact
Central bundle. Of the [two approved Stage D priorities](#approved-stage-d-priorities),
[PR #65](plan-0.58.0.md#merge-and-ci) added release provenance and
announcement checks. [PR #66](plan-0.59.0.md#merge-and-ci) added retained rollback.
The maintainer approved [six further Stage D milestones](#stage-d-follow-up)
in order, without publication. [PR #67](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/67)
merged them together. The [Stage D assessment](stage-d-assessment.md)
records the CI results and open decisions. [PR #68](plan-0.66.0.md#merge-and-ci)
completed the first two [completion decisions](#approved-stage-d-completion-path).
PRs #69 through #72 completed the contract review. The maintainer
[approved the 1.x boundary and internal candidate](#approved-1x-contract-and-internal-candidate).
Stage D remains open.
See the [decision and exit criteria](#approved-stages-to-100) and
[approval rule](../AGENTS.md#roadmap-approval).

## Delivery order

| Target | Main outcome | Evidence for completion |
|---|---|---|
| 0.12.3 | Reliable release checks, metrics and readiness | Complete test graph, bounded metric collection, lite-only cluster test |
| 0.13.0 | Verified Spring Boot 4 runtime | Standalone consumer with no Boot 3 artifacts |
| 0.14.0 | Declarative client Near Cache | YAML binding and two-client invalidation test |
| 0.15.0 | Predictable reconnect behavior | Bounded outage and recovery tests |
| 0.16.0 | Compact serialization and topic listeners | Cross-process round trips and listener lifecycle tests |
| 0.17.0 | Test starter and operational diagnostics | Consumer tests and a read-only Actuator endpoint |
| [0.18.0](plan-0.18.0.md) | Smaller Maven Central uploads with verified contents | 30 versioned files per module, all signatures retained, Boot 2/3/4 consumers pass |
| [0.19.0](plan-0.19.0.md) | Decide Hazelcast Java runtime compatibility (C1) | One staged build, verified Boot 2/3/4 classpaths and a decision per tested combination |
| [0.20.0](plan-0.20.0.md) | Evaluate two named clients in one Spring context (C2) | Isolation, outage and ownership evidence plus a go/no-go decision |
| [0.21.0](plan-0.21.0.md) | Evaluate Spring AOT and a native Boot 4 client (C3) | JVM controls, native CI evidence or a reproducible blocker, and a scoped decision |
| [0.22.0](plan-0.22.0.md) | Remove the Boot 4 AOT listener replacement (C3 follow-up) | One Spring-owned registrar, indexed delivery and cleanup on a borrowed client, unchanged JVM discovery |
| [0.23.0](plan-0.23.0.md) | Compare public Java APIs with the published baseline | Ten verified JAR pairs, reproducible binary and source findings, and reviewed exceptions |
| [0.24.0](plan-0.24.0.md) | Check Spring configuration compatibility | Per-starter metadata comparisons, reviewed defaults and binding tests on Boot 2/3/4 |
| [0.25.0](plan-0.25.0.md) | Protect Micrometer dashboard queries | Exact Near Cache and Hibernate meter IDs, tags, types, readings and lifecycle tests |
| [0.26.0](plan-0.26.0.md) | Verify passive Actuator HTTP contracts | Summary schema, health visibility and readiness vs liveness over HTTP on Boot 2/3/4 |
| [0.27.0](plan-0.27.0.md) | Rehearse an upgrade from published 0.17.0 | Three unchanged consumer binaries and configurations, paired runtime checks and a tested upgrade guide |
| [0.28.0](plan-0.28.0.md) | Restore default Boot 2 logging | A real toolkit event reaches the application logger; modern starters and standalone callers retain SLF4J 2 |
| [0.29.0](plan-0.29.0.md) | Verify Maven starter consumers | Three Boot applications compiled by Maven, staged JAR and POM provenance, auto-configuration and event delivery |
| [0.30.0](plan-0.30.0.md) | Make Near Cache metrics optional at startup | Boot 2 and 3 client startup without Micrometer core, Boot 4 parity and positive binder controls |
| [0.31.0](plan-0.31.0.md) | Hibernate L2 startup and Boot 2 IDE metadata | Protect the public L2 configuration contract and require five client property definitions on Boot 2 |
| [0.32.0](plan-0.32.0.md) | Start without JCache and verify Docker test execution | Default and native Spring Cache startup on three Boot lines without the JCache API; reject skipped test kit container checks in CI |
| [0.33.0](plan-0.33.0.md) | Configure minimal Hibernate L2 without the JCache API | Test all three Boot lines with and without Micrometer; preserve application settings and require a manager for extended JCACHE |
| [0.34.0](plan-0.34.0.md) | Separate Spring Cache and IMap metrics from optional JCache types | Start without the Spring JCache adapter and prove live IMap hits without the JCache API |
| [0.35.0](plan-0.35.0.md) | Explicitly bind two application-owned clients (C2) | Prove routing, 16 independent IMap meters, recovery and teardown in one Boot 3 context; preserve single-client defaults |
| [0.36.0](plan-0.36.0.md) | Configure member maps in YAML | Validate exact map names and ownership before startup; prove expiration and size-based eviction independently of client Near Cache |
| [0.37.0](plan-0.37.0.md) | Evaluate fenced locks for Spring applications | Verify Community refusal, then require licensed CP contention, session loss and stale-write rejection before a public API |
| [0.38.0](plan-0.38.0.md) | Publish and consume typed events declaratively | Pair application-defined Spring publishers with existing topic listeners; verify Compact payloads, reconnect, failure and cleanup |
| [0.39.0](plan-0.39.0.md) | Bound a caller's wait for a map read | One deadline, explicit offline retry, cancellation and a late-write control; no new global retry policy |
| [0.40.0](plan-0.40.0.md) | Simplify advanced caching with annotations | Verify standard Spring Cache reads, updates and targeted eviction on native maps and JCache, including proxy boundaries and manager precedence |
| [0.41.0](plan-0.41.0.md) | Trace an asynchronous map lookup with optional OpenTelemetry | Verify parentage, thread reuse, safe diagnostics and measured cost without adding tracing to starter classpaths |
| [0.42.0](plan-0.42.0.md) | Measure lookup cost with JMH and automate tracing checks | Separate local and loopback baselines, measure allocation, verify tracing on three Hazelcast lines, run all-tests automatically on PRs and retain tracing reports |
| [0.43.0](plan-0.43.0.md) | Qualify a Boot 4 Native Image client recipe (C3) | Independent application, two clean builds, live Compact and map events, explicit JVM fallback and a scoped decision |
| [0.44.0](plan-0.44.0.md) | Make the first startup reproducible and diagnose misplaced keys | Minimal Gradle and Maven apps, value-free warnings before connection and checked IDE metadata on Boot 2, 3 and 4 |
| [0.45.0](plan-0.45.0.md) | Stop fresh events reaching a closed Spring context after a transient removal failure | One bounded retry per eligible owned registration; prove close, failed refresh and safe replacement on a borrowed client |
| [0.46.0](plan-0.46.0.md) | Keep unrelated lazy Compact serializers in parent contexts dormant | Use the visible bean's own type metadata; verify both factories, proxy advice, shadowing and ambiguity across Boot 2, 3 and 4 |
| [0.47.0](plan-0.47.0.md) | Know when Near Cache rules bind and which maps actually cache reads | Separate conversion from validation; check YAML patterns, overrides and live hits on all nine JVM combinations |
| [0.48.0](plan-0.48.0.md) (A, merged) | Safe Spring startup and recovery | Reject implicit member adoption, detect an existing outage and retry failed Hibernate meter registration across the three starters |
| [0.49.0](plan-0.49.0.md) (B, merged) | Predictable cache reads | Exercise tenant keys, targeted updates and eviction in both Spring adapters, bounded IMap reads and a disconnected Near Cache reader against an uncached control |
| [0.50.0](plan-0.50.0.md) (B, merged) | Choose a read route after missed invalidations | Verified a separate bounded reader, compared local expiry and documented the limits of provider reconciliation. |
| [0.51.0](plan-0.51.0.md) (C, merged) | Know which Java API changes affect an upgrade from 0.17.0 | Reviewed the reported changes and verified constructor selection with unchanged bytecode and rebuilt callers. |
| [0.52.0](plan-0.52.0.md) (C, merged) | Know which settings an IDE advertises and what a starter actually applies | Reviewed metadata additions, corrected member eviction guidance and verified defaults and client precedence across nine packaged combinations. |
| [0.53.0](plan-0.53.0.md) (C, merged) | Avoid a false ready signal across a reconnect and preserve operator expectations | Rejected interrupted membership observations, verified recovery and checked passive HTTP fields, startup warnings and meter identities on all three Boot lines. |
| [0.54.0](plan-0.54.0.md) (C, merged) | Start without a JCache manager when only manual diagnostics are requested | Verified startup and the maps route with and without a manager, checked standalone binder dependencies and documented intentional adapter differences. |
| [0.55.0](plan-0.55.0.md) (C, merged) | Know which upgrades require migration and which combinations are tested | Checked the JVM matrix and scanner retention; rehearsed SemVer decisions and the removal window without changing runtime behavior. |
| [0.56.0](plan-0.56.0.md) (D, merged) | Rehearse a direct upgrade from published 0.55.0 and return to it | Verified unchanged binaries, configuration and runtime origins on each Boot line. Kept the 0.17.0 comparison independent. |
| [0.57.0](plan-0.57.0.md) (D, merged) | Know that the application ran against the bytes intended for upload | Bound Java, configuration metadata and both upgrade paths to one verified final ZIP. Rehearsed without signing on PRs. |
| [0.58.0](plan-0.58.0.md) (D, merged) | Trust the announced version and resolve it from Central | Added reviewed main checks and a finalizer requiring matching public artifacts and passing consumers before announcement. |
| [0.59.0](plan-0.59.0.md) (D, merged) | Know whether the previous client can read data left by its replacement | Keep one member alive per Boot line. Check both directions through Compact, JCache and Spring Cache without refill. Preserve cold rollback. |
| [0.60.0](java-api-compatibility.md#direct-published-comparison) (D, merged) | Identify API changes since published 0.55.0 | Compared ten modules and 102 types: no API differences. Retained the independent historical gate. |
| [0.61.0](upgrade-guide.md#compact-evolution) (D, merged) | Read data across Compact schema changes | Verified additive reads, loss of the unknown field on old-writer replacement and rejection of the wrong field type. |
| [0.62.0](upgrade-guide.md#member-upgrade-boundary) (D, merged) | Know the limits of mixed-version cluster upgrades | Verified Community rejection of two adjacent minor joins and same-version recovery. |
| [0.63.0](upgrade-guide.md#independent-reconnect-control) (D, merged) | Select a read path after Near Cache reconnect | The uncached control passed. Cached updates and deletions did not converge in the observed window. |
| [0.64.0](upgrade-guide.md#application-migration-drill) (D, merged) | Rehearse an application migration end to end | Verified configuration rejection, shutdown and restoration on all three starter lines. |
| [0.65.0](stage-d-assessment.md) (D, merged) | Decide whether to proceed toward 1.0 | Reconciled the unsigned rehearsal and PR evidence. Signed qualification and maintainer decisions remain open. |
| [0.66.0](plan-0.66.0.md#merge-and-ci) (D, merged) | Know when local expiry evidence is trustworthy | Verified reader continuity independently of TCP opening counts and documented when to bypass Near Cache. |
| [0.67.0](plan-0.67.0.md) (D, merged) | Know which Java entry points to rely on | Review all ten modules, including unchanged declarations and retained scanners. |
| [0.68.0](plan-0.68.0.md) (D, merged) | Predict what Spring creates and closes | Tie settings, effective defaults, bean selection and ownership to positive and negative tests. |
| [0.69.0](plan-0.69.0.md) (D, merged) | Know what operators and data consumers can rely on | Map health, HTTP, meters, cache reads and serialization to tested guarantees and limits. |
| [0.70.0](plan-0.70.0.md) (D, merged) | Review the 1.x boundary | [Contract approved](#approved-1x-contract-and-internal-candidate); no publication. |
| [1.0.0](releases/v1.0.0.md) (D, internal candidate) | Qualify the approved contract | Fresh API, consumer, migration and unsigned payload checks. Not a published release. |

Keep each change independently testable. Move changes that alter defaults or require migration
to a minor release. Use the [multi-agent plan](multi-agent-plan.md) to divide
larger investigations and assign independent verification.

## 0.12.3 | Operational reliability

### R1. Cover the full release test graph

The release command in [release-central.yml](../.github/workflows/release-central.yml)
omits the tests in `toolkit-spring-common`, `toolkit-metrics-spring` and
`example-spring-boot2`. Building a dependent starter can compile a shared
module without running its tests. The manual `release-confidence` suite also
omits the two shared test tasks.

- Use the root Gradle `test` task or one shared aggregate for release and
  release-confidence runs. Keep a focused PR job for fast feedback.
- Compare the selected tasks with `./gradlew test --dry-run`. Include every
  module with tests and report the task names and skipped integration tests.
- Run the suite with Docker available. Retain reports on failure and stop
  publication on a failing test. Exercise this with a temporary failing test
  in an isolated CI rehearsal. Keep publication disabled during the rehearsal.
- Align the [release checklist](release-confidence-checklist.md) and workflow
  commands. Verify the staged consumer examples before publishing and repeat
  the published-consumer smoke checks after the artifacts become available.

### R2. Bound Near Cache metric collection

`HazelcastNearCacheMetricsBinder.findMapNearCacheStats` enumerates distributed
objects for each meter read. Eight reads per map across 100 maps can trigger
800 enumerations per registry per scrape. This is a call-count estimate.
Measure elapsed time separately. The destroy callback currently retains meters
and targets, so unique short-lived names can keep accumulating.

1. Instrument the existing binder with a counting test double. Measure 100
   and 1,000 maps, with one and two registries. Record enumerations, meter
   counts and scrape duration under the same JVM settings.
2. Keep the listener-before-scan ordering. Retain a live map reference per
   target and read local statistics directly. Resolve JCache handles safely
   across close and recreation. Never create a map while collecting metrics.
3. Track the meters owned by the binder in each registry. Remove them and
   release references on destroy or shutdown. Test duplicate events, an old
   destroy event racing with recreation, and rebinding the same registry.
4. Offer optional include and exclude patterns for map and cache names.
   Define exclusion precedence and preserve existing names, tags and default
   coverage. Document how removed series affect dashboards.

**Acceptance.** A steady-state scrape performs zero distributed-object
enumerations. Distinct-name create/destroy cycles return target and meter
counts to baseline. A recreated map exports fresh statistics exactly once in
each registry. Compare timings with the original measurements and report
the results in the change description.

### R3. Separate cluster membership from data readiness

All three health indicators currently consider a running instance with any
member healthy. A cluster containing only lite members has no data owner.

- Compute a shared snapshot from one membership view. Report `memberCount`,
  `dataMemberCount`, `liteMemberCount` and local `liteMember` when applicable.
  Keep client connectivity distinct from the ability to serve data.
- Offer an opt-in readiness check requiring at least one data member. Report
  `DOWN` with `NO_DATA_MEMBERS` for a known lite-only view. Distinguish an
  unavailable membership view from a known empty view. Preserve existing
  default health behavior and keep liveness independent of cluster outages.
- Test a standalone lite member, a data member joining and leaving, a
  disconnected client and a stopped instance. Verify recovery without
  restarting the application. Avoid map reads and writes in the health path.

### R4. Validate configuration before connecting

Validate effective settings after resolving shared and legacy properties.
Start with blank seed entries, invalid ports, incompatible discovery options
and conflicting Hibernate topology keys. Check only active settings. Preserve
customizer-based discovery and externally provided instances in `NONE` mode.

Use the property path and expected range in each error. Redact license keys,
credentials and sensitive connection values. Test precedence, defaults,
missing optional providers and filtered classpaths across all starters.
Verify that invalid input fails before opening a connection. Introduce stricter
checks for previously accepted inputs with migration guidance in a minor release.

## 0.13.0 | Spring Boot 4 and shared integration code

### B1. Test the actual Boot 4 runtime

At the baseline, [the Boot 4 build](../toolkit-spring-boot4/build.gradle)
uses Boot 3 stubs and resolves `spring-boot:3.5.7` on its test runtime.
Reproduce the dependency selection with

```bash
./gradlew :toolkit-spring-boot4:dependencyInsight --configuration testRuntimeClasspath --dependency org.springframework.boot:spring-boot
```

1. Introduce `example-spring-boot4` using the Boot 4 dependency platform.
   Run it as a consumer of locally staged artifacts as well as project modules.
   Assert the running Boot version and inspect the resolved runtime graph.
2. Replace `boot3Stubs` with the Boot 4 modules owning the required types.
   Adapt Hibernate customization, health and Actuator endpoint registration.
   Align Spring, Hibernate, JPA, Micrometer and test dependencies with the
   selected platform. Check shared fixtures for accidental Boot 3 dependencies.
3. Test minimal startup, client, full member, lite member and an external
   instance. Cover JCache, native Spring Cache, Hibernate L2 and Actuator
   with the relevant optional libraries present and absent. Assert actual
   bean activation and cache operations to catch silent backoff.
4. Add the example to release checks and published-consumer smoke tests.
   Fail the Boot 4 job if Boot 3 jars enter the runtime or a task injects
   them directly. Update the compatibility matrix from resolved versions.

### B2. Reduce starter duplication incrementally

Put configuration resolution, validation and topology rules in
`toolkit-runtime` where they can remain Spring-independent. Share health
snapshots, diagnostic formatting and Hibernate property translation in
`toolkit-spring-common`. Keep Boot annotations, conditions, bean lifecycle
and version-specific framework types in each starter.

Extract one behavior per change after adding characterization tests. Reuse
the same input cases across starters and assert bean counts, property maps,
customizer ordering and user bean precedence. Check that the common artifact
still loads in Boot 2 without pulling in newer Spring or Jakarta-only types.

## 0.14.0 | Declarative Near Cache

Start with client `IMap` configuration. See the [binding reference](../README.md#declarative-client-near-cache)
for defaults, reserved names and the shared Hazelcast name matcher.
Explicit JCache region mapping and member Near Cache remain separate decisions.

```yaml
hazelcast:
  toolkit:
    near-cache:
      enabled: true
      maps:
        users:
          time-to-live-seconds: 300
          max-idle-seconds: 60
          invalidate-on-change: true
          eviction:
            size: 10000
            policy: LRU
```

- Translate entries to Hazelcast configuration before applying user
  customizers. Define duplicate and wildcard precedence, time units, zero
  semantics and supported eviction policies. Leave existing customizers
  untouched when the feature is disabled.
- Add IDE metadata and examples for exact names, wildcard names and disabled
  caching. Verify invalid values identify the offending map and property.
- Warm one client's cache and mutate through a second client. Assert a
  near-cache hit, eventual invalidation, updated value, TTL and idle expiry.
  Check metrics against the same objects. Verify that member and external
  instance modes do not silently acquire client settings.

Run the focused checks before the full suite:

```bash
./gradlew :toolkit-runtime:test --tests '*NearCacheConfigurationTest' --tests '*SpringConfigurationMetadataTest'
./gradlew :toolkit-spring-boot2:test --tests '*NearCacheBindingTest'
./gradlew :toolkit-spring-boot3:test --tests '*NearCacheBindingTest' --tests '*DeclarativeNearCacheIntegrationTest'
./gradlew :toolkit-spring-boot4:test --tests '*NearCacheBindingTest'
```

## 0.15.0 | Connection resilience

Expose client reconnect mode, startup connection timeout, initial and maximum
backoff, multiplier and jitter. Document units, ranges, retry exhaustion and
how startup differs from losing an established connection. Preserve Hazelcast
defaults when properties are absent and keep programmatic customization last.

Use bounded tests for an unavailable cluster at startup, loss of one member,
total outage, recovery and shutdown during retries. Observe readiness and
connection transitions. Check that listeners receive one event after recovery,
old cache entries are invalidated as configured and no extra client remains.
Use deterministic configuration tests for backoff values and generous
deadlines for real network tests. Record elapsed recovery time on failure.

## 0.16.0 | Serialization and messaging

### S1. Multiple Compact packages and managed serializers

Support a list of base packages alongside the existing single package.
Specify merge order and deduplicate overlapping scans by class. Detect
duplicate Compact type names and incompatible or null `getCompactClass()`
results before registration. Include both types in collision diagnostics.

Allow a Spring adapter to supply a unique serializer bean with injected
dependencies. Fall back to the existing no-argument constructor when no bean
exists. Report ambiguity explicitly and preserve the standalone runtime path.
Test overlapping packages, constructor injection, missing constructors,
ambiguous beans and reflective types. Exchange values between separately
started clients and members using both old and new configurations.

### S2. Topic listeners

Design `@HzTopicListener` and `@HzReliableTopicListener` alongside
`@HzIMapListener`. Define topic name resolution, supported listener types,
ordering expectations, error handling and reliable-topic loss policy.
Record registration IDs per instance, topic and bean. Unregister only owned
registrations during context shutdown.

Test proxied beans, duplicate discovery, invalid signatures, reconnect,
context restart and reliable-topic sequence loss. Verify delivery through a
real cluster. Document delivery guarantees and provide an idempotent consumer
example without promising exactly-once processing.

## 0.17.0 | Consumer testing and diagnostics

### T1. Publish an opt-in test starter

Review `toolkit-testcontainers` and shared fixtures. Extract a minimal public
test API for an isolated embedded cluster and an optional container-backed
cluster. Provide unique names, dynamic ports, property injection and cleanup
on failed startup. Leave internal JPA fixtures private.

Exercise two contexts concurrently, restart one and verify data isolation.
Run a staged consumer using test scope only. Inspect the production runtime
graph for leaked test dependencies and verify embedded tests work without
Docker. Document explicit container prerequisites and teardown behavior.

### T2. Add a read-only toolkit endpoint

Propose an opt-in `/actuator/hazelcastToolkit` endpoint summarizing effective
mode, membership, routing, cache providers, listener counts and Compact
registrations. Use an allowlist of safe fields. Bound large collections and
avoid raw configuration, secrets, cache keys, values and seed addresses.

Reuse the health snapshot. Keep the existing active Near Cache probe separate.
Verify disabled and unexposed defaults, redaction using sentinel values,
degraded responses during disconnection and absence of cache reads, writes,
evictions or object creation. Include a sample response in the operations guide.

## 0.18.0 | Maven Central publication efficiency

Follow the [implementation and verification plan](plan-0.18.0.md). Remove
only checksums of signatures from both Central ZIP paths. Check the actual
archive before upload and compare public file counts after publication.
Keep all ten modules, their metadata and the existing consumer contract.

The [member JCache investigation](compatibility-matrix.md#jcache-instance-binding)
verified the public provider on 5.7.0. Older runtimes remain a separate C1
decision.

## 0.19.0 | Hazelcast runtime compatibility

Follow the [qualification plan](plan-0.19.0.md) for C1. Test the same
toolkit binaries with Hazelcast 5.7.0, 5.6.0 and 5.5.0. Keep 5.7.0 as
the default. Check routing and diagnostics together, verify JCache instance
ownership and document only demonstrated combinations. Connecting a newer
client to an older server is a separate question.

## 0.20.0 | Two named clients in one Spring context

The [C2 prototype](plan-0.20.0.md) uses one Boot 3 context and two
independent clusters with identical object names. The [decision](multi-cluster-decision.md)
is **no-go** for public support: starter selection is ambiguous and a
shared registry conflates Near Cache metrics. Keep single-instance support.

## 0.21.0 | Spring AOT and a native client

The [C3 experiment](plan-0.21.0.md) verified Compact exchange and a
remote map event on the JVM, AOT JVM and a Linux native Boot 4 client.
The [decision and CI evidence](aot-native-decision.md) justify a narrow
follow-up. Keep the existing JVM matrix; the experiment
does not reopen C2 or establish native support.

## 0.22.0 | One Spring-owned listener registrar

The [listener integration](plan-0.22.0.md) verified delivery, rollback and
teardown with the original registrar. [CI passed](aot-native-decision.md#ci-confirmation-for-0220).
Keep generation, Compact indexing and native metadata in the fixture.

## 0.23.0 | Java API compatibility report

The [API comparison plan](plan-0.23.0.md) compares each staged library
with its published 0.17.0 counterpart. Report changes for review and
reject incomplete comparisons. Do not remove deprecated APIs or impose
a compatibility freeze in this milestone. See the [reviewed comparison
and baseline update procedure](java-api-compatibility.md).

## 0.24.0 | Spring configuration compatibility

The [Java comparison](java-api-compatibility.md#ci-confirmation-for-0230)
does not check property names, defaults or precedence. The
[configuration checks](configuration-compatibility.md) compare metadata in
verified JARs and test binding separately on each Boot line. Keep existing
metadata gaps visible without changing application defaults. Metric
names, tags and endpoint response schemas remain separate 1.0 work.

## 0.25.0 | Micrometer compatibility

After the [configuration checks](configuration-compatibility.md#ci-confirmation-for-0240),
verify the [Micrometer contract](micrometer-compatibility.md)
against isolated registries and real starter contexts. Preserve names,
tags, types, readings and ownership without adding dimensions or
changing application defaults. Keep HTTP response contracts and health
detail visibility for a separate milestone before 1.0.

## 0.26.0 | Passive Actuator HTTP compatibility

After the [Micrometer checks](micrometer-compatibility.md#ci-confirmation-for-0250),
test the [passive endpoints](plan-0.26.0.md) over real HTTP. Distinguish
a successful diagnostic read reporting `DOWN` from failed readiness.
Verify which fields operators can see and that hidden details stay hidden.
Keep liveness independent of cluster availability in the documented
probe configuration. Do not change exposure or invoke active diagnostics.

## 0.27.0 | Consumer upgrade rehearsal

After the [HTTP checks](actuator-operations.md#ci-confirmation-for-0260),
run [the same compiled applications](plan-0.27.0.md) against the verified
0.17.0 artifacts and the staged candidate. Hold Java, Boot, Hazelcast
and application settings constant. Explain which steps existing users
need, which scanner migrations are optional and what to do if a check
fails. Keep the nine rebuilt consumers as a separate compatibility test.

## 0.28.0 | Application logging

The [0.27.0 rehearsal](upgrade-guide.md#ci-confirmation-for-0270) passed
even though both Boot 2 runs used a no-op logger. Verify
[event delivery](plan-0.28.0.md) on the default staged starter classpaths.
Keep the fix local to Boot 2, test existing SLF4J 2 callers and preserve
the strict comparison of unchanged external dependencies. Treat an
application that declares additional toolkit modules as a separate case.

## 0.29.0 | Maven starter consumers

The [0.28.0 POM-only check](upgrade-guide.md#ci-confirmation-for-0280)
still used Gradle. [Run Maven itself](plan-0.29.0.md) with the Boot 2,
3 and 4 BOMs, Java 17 and aligned Hazelcast 5.7.0. Test the documented
dependencies against the same stage as the Gradle matrix. Verify which
classes load, which toolkit beans start and whether a real toolkit event
reaches the application. Keep publication and native CI fixes separate.

## 0.30.0 | Optional Micrometer core

The [0.29.0 Maven checks](upgrade-guide.md#ci-confirmation-for-0290)
included Micrometer core. Without it, Boot 2 and 3 inspect an optional
binder type even when metrics are off. [Guard the nested configuration](plan-0.30.0.md)
before Spring loads that type. Keep the starter usable in client mode
without metrics, and preserve the [meter contract](micrometer-compatibility.md)
when the dependency is present. Do not make Micrometer core mandatory.

## 0.31.0 | Hibernate L2 and Boot 2 metadata

The [0.30.0 checks](upgrade-guide.md#ci-confirmation-for-0300) left
Hibernate L2 off. [Test the enabled path](plan-0.31.0.md) separately
without Micrometer core. Preserve the L2 customizer, public factory
signatures, ordering and application exclusions. Independently close
the five Boot 2 IDE gaps without changing binding or runtime defaults.
Keep the historical 0.17.0 metadata omissions visible.

## 0.32.0 | Optional JCache and Docker evidence

The [0.31.0 Maven checks](upgrade-guide.md#ci-confirmation-for-0310)
always supplied JCache. The [0.32.0 changes](plan-0.32.0.md) protect
Boot 2 and 3 startup without it, keeping the default cache mode and
public diagnostic factory. Boot 4 remains the control. Docker-enabled
confidence checks now require the test kit's mapped-port case to run.
Ordinary local tests remain opt-in and historical builds are unchanged.
See the [CI results](upgrade-guide.md#ci-confirmation-for-0320).

## 0.33.0 | Hibernate L2 without the JCache API

The [0.32.0 reproduction](plan-0.33.0.md#reproduction-on-0320)
shows that Spring resolves the manager type even for a minimal L2
customizer. Isolate that dependency on Boot 2, 3 and 4 while keeping
the public factories, binder conditions and application overrides.
Test the missing-manager error for extended JCACHE independently.
A property map is not evidence of a live cache hit. See the
[local results](upgrade-guide.md#0330-local-review) and
[CI confirmation](upgrade-guide.md#ci-confirmation-for-0330).

## 0.34.0 | Optional Spring adapter and IMap metrics

The [0.33 baseline](plan-0.34.0.md#baseline-experiment) exposed two
different classpath problems. First, let Boot 2 and 3 start with a
JCache manager but without Spring's JCache adapter, as Boot 4 does.
Then prove that explicitly enabled IMap Near Cache metrics track a live
client even when the JCache API itself is absent. Preserve the existing
manager, meter identities, exclusions and application overrides. Review
each change independently; neither requires a new runtime dependency.

## 0.35.0 | Two application-owned clients

The [0.34 baseline](multi-cluster-decision.md#0340-baseline) confirms
the original selection and meter collisions. The [0.35 plan](plan-0.35.0.md)
reopened C2 for [explicit bindings on Boot 3](multi-cluster-decision.md#0350-experiment).
[Three staged consumers](upgrade-guide.md#ci-confirmation-for-0350)
confirmed this experiment on Hazelcast 5.7.0 only. This is not a
promise of automatic failover, dual Hibernate L2 or fleet-wide support.

## 0.36.0 | Member map configuration

The [0.36 implementation](plan-0.36.0.md) adds an opt-in list of named
maps for toolkit-created data members. [PR #41](upgrade-guide.md#ci-confirmation-for-0360)
verified TTL, idle and capacity on all nine Boot and Hazelcast combinations.
Review the [base-name and profile rules](upgrade-guide.md#member-map-configuration-in-0360)
before enabling removal.

## 0.37.0 | Fenced locks for Spring applications

The [merged 0.37 experiment](upgrade-guide.md#ci-confirmation-for-0370)
tests synchronous callbacks and conditional writes in isolation.
All three Community versions reject lock lookup.
Keep the public starters unchanged unless a licensed, majority-backed
CP group proves contention, ownership loss and rejection of stale writes.
An unavailable Enterprise environment is a documented deferral, not
permission to substitute a weaker lock.

## 0.38.0 | Typed topic events

The [order example](../example-spring-boot3/samples/topic-events/README.md)
pairs application-owned Spring publishers with the existing ordinary
and reliable topic annotations. The [0.38 verification plan](plan-0.38.0.md)
separates wire type, projection updates, reconnect and subscription
ownership. No second registrar or automatic Spring event bridge is added.

## 0.39.0 | Bounded reads and safe retries

The [bounded lookup](../example-spring-boot3/samples/bounded-reads/README.md)
separates startup and reconnect settings from a caller's time budget.
The [0.39 verification plan](plan-0.39.0.md) covers expiry before
dispatch, an optional second offline read and a late increment after
the caller stops waiting. Retry decisions remain outside the starters.

## 0.40.0 | Spring Cache annotations

The [catalog example](../example-spring-boot3/samples/cache-annotations/README.md)
follows one book through a read, rename and removal from two caches.
The [0.40 verification plan](plan-0.40.0.md) covers proxy boundaries,
manager selection and missing JCache names. Existing Spring annotations
meet the use case without a new toolkit interceptor or automatic cache
creation.

## 0.41.0 | Optional OpenTelemetry tracing

The [traced lookup](../example-spring-boot3/samples/traced-reads/README.md)
follows one asynchronous read through a worker and a callback. It
distinguishes a missing book, a failed read and an expired wait without
recording book data. The [0.41 verification plan](plan-0.41.0.md)
separates ten tracing cases under the Boot 3 platform from the nine
ordinary JVM combinations, which remain free of OpenTelemetry.
Existing meters, HTTP diagnostics and starter defaults are unchanged.

## 0.42.0 | JMH and tracing CI

The [lookup experiment](../experiments/lookup-jmh/README.md) separates
local timing and allocation measurements from real client/member
latency. The [0.42 plan](plan-0.42.0.md) requires PR evidence for three changes:
run the same ten tracing cases on Hazelcast 5.5.0, 5.6.0 and 5.7.0,
run `all-tests` automatically on the PR head, and retain a dedicated
tracing report even on success. Keep the nine ordinary JVM combinations
free of tracing and benchmark dependencies.

[PR #47](upgrade-guide.md#ci-confirmation-for-0420) confirmed the CI
changes. The controlled full JMH baseline is still outstanding. Schedule
it on an idle host separately from Native Image compilation.

## 0.43.0 | Boot 4 Native Image client

The [catalog client recipe](../experiments/boot4-native-client/README.md)
exercises a Compact lookup and map event without the internal probe and
documents an ordinary JVM fallback. [PR #48](upgrade-guide.md#ci-confirmation-for-0430)
passed both independent builds and their comparison. [C3](aot-native-decision.md#0420-evidence-and-0430-scope)
remains experimental; no general starter support is implied.

## 0.44.0 | First startup and configuration diagnostics

The [0.44 implementation](plan-0.44.0.md#local-implementation-evidence)
warns about three misplaced keys before creating a managed instance,
without echoing supplied values. Gradle and Maven run the same
[local member example](../README.md#first-run-without-a-cluster).
Metadata checks cover descriptions in the final starter classpath.
Connection precedence, defaults and dependency scopes are unchanged.

## 0.45.0 | Listener cleanup on borrowed clients

The [planning probe](plan-0.45.0.md#baseline-experiment) reproduced delivery
to a closed context when the first listener removal threw before reaching
Hazelcast. The registrar now retries newly failed removals once after
processing their siblings. [Staged tests](plan-0.45.0.md#local-implementation-evidence)
cover maps, ordinary topics and reliable topics, including a failed
refresh and context replacement. Persistent failures can still leave
subscriptions active, and removal cannot recall in-flight callbacks.
No new public API or retry setting.

## 0.46.0 | Compact serializers in Spring context hierarchies

The [baseline experiment](plan-0.46.0.md#baseline-experiment) reproduced
an unrelated lazy bean failing serializer lookup in all nine consumer
classpaths. The resolver now reads generic metadata from the visible
bean's owning factory, preserving compatible proxies and local shadowing.
[Packaged tests](plan-0.46.0.md#local-implementation-evidence) verify
client and member configuration separately on all nine combinations.
No wire format or public API change.

## 0.47.0 | Near Cache binding and map selection

The [baseline experiment](plan-0.47.0.md#baseline-experiment) showed
that disabling rules does not disable type conversion. An unbracketed
wildcard also lost its star during binding on every tested classpath.
The [packaged tests](plan-0.47.0.md#local-implementation-evidence) load
the README example, verify effective TTLs and demonstrate a local IMap
hit alongside an uncached control. Strict binding, Hazelcast's matcher
and the public API are unchanged.

## 0.48.0 | Safe Spring startup and recovery

**Stage A complete, merged without release.** [PR #53 and CI](plan-0.48.0.md#merge-and-stage-a-review)
covered ownership on close and failed refresh, late health monitoring
and recovery, and explicit Hibernate registration retry on all three
starters. All 32 checks passed. Remaining constraints: intentional
sharing needs an external owner, health is passive, and a partial bind
can expose some meters until retry. See the [migration notes](upgrade-guide.md#0480-member-ownership-and-recovery).

## 0.49.0 | Predictable cache reads

**Stage B, merged without release.** The [plan](plan-0.49.0.md) turns the
[cache application proposal](library-audit.md#product-options) into
a runnable tenant catalog and a failure exercise. Demonstrate two
Spring adapters separately from the IMap read policy. Keep one member
alive during reader isolation and verify the same keys through a client
without Near Cache. No inferred freshness guarantee, new public API or
changed default. [Local observations](plan-0.49.0.md#local-stage)
showed stale values for both keys throughout the 15-second window on
all nine combinations. The direct client returned the correct values.
[Hosted checks](plan-0.49.0.md#merge-and-stage-b-review) reproduced
the finding. The direct control was the writer, not a separate bounded
reader. [0.50.0](#0500--read-freshness-after-missed-invalidations) addressed that gap.

## 0.50.0 | Read freshness after missed invalidations

**Stage B complete, merged without release.** The maintainer accepted
the results of 0.49 and 0.50. [PR #55 and CI](plan-0.50.0.md#merge-and-stage-b-decision)
passed all 32 checks, including 438 staged tests across nine cells.
The [catalog](../example-spring-boot3/samples/cache-catalog/README.md#choose-a-read-route)
demonstrates tenant isolation in both Spring adapters and a separate
bounded IMap reader that sees updates, deletion and reinsertion and
returns offline without falling back to a warm cache.

Use the uncached route from the first request when stale values are
unacceptable. Budget a remote read and handle unavailability explicitly.
For tolerant reads, local TTL plus invalidation refreshed both keys in
18/18 [local outage trials](plan-0.50.0.md#packaged-checks); without TTL
both remained stale in 18/18 controls. Expiry ages a local entry, not a
write. Refill cost and acceptable staleness remain application decisions.
None of the twelve [diagnostic trials](plan-0.50.0.md#provider-experiment)
refreshed either key in 130 seconds. Do not infer a repair deadline,
recommend tuning for strict reads or replace shared clients. No runtime
defaults changed.

## 0.51.0 | Java API upgrade review

**Stage C, merged without release.** [PR #56](plan-0.51.0.md#merge-and-ci)
reviewed 77 findings across ten module pairs against the pinned 0.17.0
baseline. Legacy metrics binder calls retained their targets after a JAR
swap and after rebuilding. Spring conditions were verified separately.
Public visibility alone does not promote an experiment or freeze a contract.

## 0.52.0 | Configuration metadata and effective settings

**Stage C, merged without release.** [PR #57](plan-0.52.0.md#merge-and-ci)
checked the Boot 3 opt-in type, ownership and default, separated member
size from eviction policy and tested which destination receives a read.
Runtime defaults and the experimental status of multi-client are unchanged.

## 0.53.0 | Operational contracts

**Stage C, merged without release.** [PR #58](plan-0.53.0.md#merge-and-ci)
invalidates a passive observation interrupted by a disconnect even if
the client reconnects before the call returns. A fresh observation can
recover immediately. Exposure, logging and meter defaults did not change.

## 0.54.0 | Optional diagnostics and direct metrics

**Stage C, merged without release.** [PR #59](plan-0.54.0.md#merge-and-ci)
completed all four items approved after the
[adapter review](library-audit.md#stage-c-adapter-review-after-pr-58).
The [local checks](plan-0.54.0.md#local-verification) confirm that Boot
2, 3 and 4 omit the controller without a JCache manager and list maps
with either a supplied or starter-created manager. Boot 2/3 public
factory methods remain callable; [manual imports](upgrade-guide.md#manual-diagnostics-in-0540)
need review. Standalone binder checks cover both Gradle metadata and
POMs without new direct dependencies. The adapter differences remain
documented without consolidating starters. The support decision below
followed this merge.

## Approved compatibility policy

**Stage C decision after PR #59.** The maintainer approved all points
of the [support and migration policy](support-policy.md). It governs
support expectations now and the compatibility rules for the future
stable contract. It does not declare the current snapshot stable.

- **JVM support:** Boot 2 is Legacy (regression coverage and compatibility
  fixes); Boot 3 and 4 are Primary. Keep the Java 17 Gradle grid of Boot
  2.7.18, 3.5.7 and 4.0.0 against aligned Hazelcast 5.5.0, 5.6.0 and
  5.7.0. Maven covers 5.7.0. Preserve the [conditional 5.6.0 exclusion](compatibility-matrix.md#hazelcast-version-policy).
  No new patch range, mixed-version qualification, retirement date or
  backport commitment follows.
- **Legacy scanner:** retain `CompactClassesScanner` and `CompactScanResult`
  throughout 1.x. There is no removal notice or running migration clock.
- **Experiments:** keep Multi-client and AOT/Native Image experimental.
  Their tests remain required; they do not certify general starter support.
- **SemVer:** compatible fixes are patch changes, compatible additions and
  deprecations are minor changes, and incompatible stable changes require a
  major release. Check Java APIs and observable behavior. Keep the existing
  blocking API review and automate checks for the approved rules.
- **Removal:** require a working replacement and public notice in a
  published release, at least six calendar months from that publication
  **and** a subsequent published minor with the replacement before a
  separately approved major removal. Merges, tags, snapshots and patches
  do not count as intervening minor releases.

## 0.55.0 | Compatibility policy verification

**Stage C, merged without release.** The [PR #60 checks](plan-0.55.0.md#merge-and-ci)
bind a reviewed no-change decision to the API, configuration, behavior
and consumer reports for the same candidate. Synthetic controls reject
an insufficient version bump, a changed default presented as compatible
and premature scanner removal. Neither a passing policy check nor a
merge closes Stage C or authorizes Stage D or publication.

## Stage C exit assessment

**Complete.** The maintainer accepted the results of milestones
0.51.0 through 0.55.0 after PR #60 and approved preparing a single
combined 0.55.0 release without publication.
The assessment covers main `60c43761ad5a627f7a50edf5d0ab97bc66d1013b`.
The independent contract review and release-readiness review considered
different questions: the exit criteria below are met, but this commit
is a development snapshot, not a publishable candidate.

| Exit criterion | Evidence and limits |
|---|---|
| Java API, unchanged binaries and rebuilds | [API review](java-api-compatibility.md) covered 79 cumulative findings across ten modules relative to 0.17.0. [Upgrade rehearsals](plan-0.55.0.md#merge-and-ci) passed on all three starters. Caller probes cover selected entry points, not all downstream applications. |
| Configuration and operations | [Metadata review](configuration-compatibility.md) distinguished 37 advisory differences from runtime behavior. [Operational tests](plan-0.53.0.md#merge-and-ci) cover reconnects, passive HTTP and meter identity. |
| Optional dependencies and adapter duplication | [Adapter review](library-audit.md#stage-c-adapter-review-after-pr-58) explains the retained differences. [Direct binder tests](plan-0.54.0.md#merge-and-ci) passed with module metadata and POMs. Boot 2/3 manual imports require a migration review even when the Java factory still links. |
| Support, exclusions and deprecation | The [support policy](support-policy.md) names the JVM combinations, conditional Hazelcast Spring 5.6.0 exclusion, experimental recipes and scanner retention through 1.x. There is no removal clock. |

**Consumer risk.** Importing only `HazelcastToolkitAutoConfiguration`
on Boot 2/3 no longer registers the diagnostic controller. Without a
JCache manager, enabled diagnostics no longer fail startup. Use normal
Boot discovery or follow the [manual migration](upgrade-guide.md#manual-diagnostics-in-0540).
Both changes belong in the [cumulative release notes](releases/v0.55.0.md).

**Decision boundaries.** Completing C does not freeze the public API.
Before a freeze, designate the protected promises explicitly. The
snapshot fingerprints and synthetic stable-version cases do not prove
exhaustive compatibility. Final signed payloads, direct upgrade and
rollback remain separate distribution checks. No Stage D work or
publication is authorized by this assessment.

### Combined 0.55.0 release

The [combined release](releases/v0.55.0.md) shipped 38 development milestones
from 0.18.0 through 0.55.0 in one upgrade from 0.17.0. The release tag
points to the reviewed [PR #61](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/61)
merge on `main`. On 2027-01-01 the [publication checks](release-registry.md)
confirmed all 20 public POMs and main JARs and the Boot 2, 3 and 4 consumers.

The [optimized bundle](release-publishing.md#central-zip-inventory) contained
300 versioned files and 50 repository metadata files. The 0.17.0 public
version directories contained 500 files. These counts do not measure
[Portal usage](https://central.sonatype.org/publish/maven-central-publishing-limits/).

## 0.56.0 | Direct upgrade and cold rollback

**Stage D, merged without release.** [PR #63](plan-0.56.0.md#merge-and-ci)
verified the published 0.55.0 runtime, one staged snapshot and the
restored 0.55.0 runtime in that order on Boot 2, 3 and 4, Java 17 and
Hazelcast 5.7.0. All three separate 0.17.0 upgrade checks passed.

Cold restart with disposable data does not establish recovery of
retained data, qualify signed release artifacts or close Stage D.
No freeze, release candidate, tag or publication is authorized.

## 0.57.0 | Verify the exact Central bundle

**Stage D, merged without release.** The maintainer requested implementation under
the approved [final payload criterion](library-audit.md#distribution).
The [plan](plan-0.57.0.md) extends the previous rehearsal to final
coordinates. Run the Java API review, configuration metadata checks and
both unchanged-binary comparisons on the verified bundle before an
ordinary upload. Rebuilding examples remains a separate requirement.
An unsigned rehearsal tests the mechanism, not a release candidate.

[PR #64](plan-0.57.0.md#merge-and-ci) passed the unsigned rehearsal and
the snapshot checks. The first signed run still requires explicit approval.

## Approved Stage D priorities

After PR #64 the maintainer approved these two outcomes, in order:

1. **Release provenance and announcement timing together.** Require a
   reviewed main revision for ordinary dispatch and release tags. Keep
   historical releases pinned. Announce a release only after checking
   the public Maven Central files and published consumers. A pending
   upload must not displace the last verified GitHub release.
2. **Rollback with retained cache data.** Keep one isolated Hazelcast
   cluster alive while a published client writes, the candidate reads
   and writes, and the restored published client reads the new values.
   Exercise Compact serialization, JCache and Spring Cache. Verify
   the same member, keys and values without clearing or refilling the
   cache. Include a control that detects loss of state or an incompatible
   value. Record failures and any required migration before making a
   compatibility claim. Keep the existing cold restart test. This is
   not a rolling member upgrade, persistence guarantee or permission
   to change data formats. Schedule separately after the first outcome.

Neither approval closes Stage D, freezes contracts or authorizes a
release candidate, tag, upload, publication or 1.0 decision.

## 0.58.0 | Release provenance and announcement timing

**Stage D, merged without release.** [PR #65](plan-0.58.0.md#merge-and-ci)
added checks for the tested PR tree before ordinary signing and kept
historical verification separate. Both paths require public bytes and
published consumers before announcement. A maintainer can resume
verification after manual Portal publication without repeating the
upload. No live release was attempted.

## 0.59.0 | Rollback with retained cache data

**Stage D, merged without release.** The [plan](plan-0.59.0.md) addresses the
second approved outcome. For each starter, keep a single isolated member
alive through three client JVMs: published 0.55.0 writes, the candidate
reads both keys and updates one, then restored 0.55.0 reads without
refilling. Require member identity, exact values and a loss-of-state
control. Keep the cold restart and historical upgrade gates separate.
This tests client compatibility, not a member upgrade or persistence.

## Stage D follow-up

The maintainer approved these six directions after the 0.59.0 local
implementation review. Implement them sequentially after the reviewed
0.59.0 merge. Each is a development milestone, not a publication.
Keep existing checks mandatory and record the actual tested scope.

- **0.60.0: public API since 0.55.0.** Match pinned published artifacts
  to the staged candidate. Identify removals, descriptor and overload
  changes, and require review of differences. Prove a broken API cannot
  silently pass. Keep the 0.17.0 register and long upgrade intact.
- **0.61.0: Compact evolution.** Use distinct writer and reader schemas
  on a live member. Check an additive field, old-record defaults, known
  field preservation on rollback and detection of incompatible types.
  Document unknown-field loss and migration requirements.
- **0.62.0: mixed-version cluster upgrades.** Identify supported server
  combinations and edition restrictions first. Verify member identities,
  versions, membership, data continuity and recovery or expected rejection
  in an isolated cluster. Never infer rolling support from client tests.
- **0.63.0: Near Cache reconnect.** Prime a reader, isolate it, update and
  delete through a different connection and observe recovery with bounded
  waits. Check an uncached path and distinguish unavailable, stale and
  fresh results. Do not promise immediate convergence or change defaults.
- **0.64.0: application migration.** Combine unchanged binaries and rebuilt
  consumers with configuration, cache and lifecycle checks across Boot
  2/3/4. Verify the migration procedure and recovery after a failed step.
  Separate required application changes from toolkit-only upgrades.
- **0.65.0: Stage D assessment.** Cross-check the inventory since the last
  published version against API, configuration, migration, rollback and
  distribution evidence. Distinguish passed, blocked and untested cases.
  Present a go/no-go recommendation and explicit exclusions to the
  maintainer. Stage closure, a contract freeze and publication each
  require a separate decision.

## Approved Stage D completion path

After reviewing [PR #67](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/67)
and the [Stage D assessment](stage-d-assessment.md), the maintainer
approved all four decisions below. They supersede the choice of a
separate public checkpoint for this work.

1. **Stabilize the Near Cache TTL test.** Distinguish an additional TCP
   channel from loss of the original reader connection. Preserve the
   negative controls, expiry attribution and failure diagnostics. A
   successful retry alone does not resolve the second opening seen in CI.
2. **Accept the documented freshness limits without changing behavior.**
   Keep Near Cache opt-in. Strict reads use a genuinely uncached client
   from the first request with no cached fallback. For tolerant reads,
   local TTL measures age since insertion, not time since a remote write.
   Neither readiness nor reconnect guarantees freshness. No automatic
   clearing, rerouting or new defaults.
3. **Prepare the 1.x stable contract for review.** Inventory protected
   Java entry points, settings and defaults, bean selection and lifecycle,
   health and HTTP fields, meter names and tags, cache and serialization
   semantics. Associate promises with tests, owners, migration paths and
   explicit exclusions under the [approved policy](support-policy.md).
   Preserve the exact support matrix and scanner retention through 1.x.
   Preparing the inventory is not approval of the final freeze.
4. **Go directly to an internal 1.0.0 candidate.** No intermediate Central
   publication or public RC. Keep the 0.55.0 direct and 0.17.0 historical
   baselines. After contract review, prepare cumulative notes and final
   coordinates in a reviewed PR. Recheck the full matrix and the exact
   merged tree. Use the [signed dry run](release-confidence-checklist.md#manual-dry-run)
   on the reviewed main SHA with `dry_run=true`, `USER_MANAGED` and an
   empty `historical_version`. Require verification of the signed payload,
   rebuilt examples and both rollback modes without upload.

Stage D remains open. Review the [exit criteria](#100--release-criteria)
before requesting closure. Signing a specific candidate, approving the
freeze, closing Stage D and publishing require separate explicit decisions.
No release workflow, tag or upload is authorized by this roadmap.

## 0.66.0 | Reliable Near Cache evidence

**Stage D, merged, not published.** The [plan](plan-0.66.0.md) covers the first two
[completion decisions](#approved-stage-d-completion-path) together.
An extra socket must not invalidate an otherwise proven connected
control. A lost or unidentifiable original reader connection must not
pass, even after recovery. Keep per-key expiry, strict offline behavior
and bounded reconnect observations independent. This is a test and
documentation milestone, not a change to the client or its defaults.
Contract inventory and signed candidate qualification follow separately.

## Stage D contract review sequence

These four development plans divide [decisions 3 and 4](#approved-stage-d-completion-path).
They do not expand the supported surface. The planning base is
`34da08bb0f71918f44c562277ae63879c9db36db` after [PR #68](plan-0.66.0.md#merge-and-ci).
The coordinator and the Astra architect (`gpt-6.3-astra`, xhigh) chose
one proposed contract index with three review passes and a final
decision. A Java diff alone misses unchanged entry points and behavioral
breaks. Four separate inventories would make conflicting promises harder
to find. Reuse existing checks and add focused tests only for proven gaps.

1. [0.67.0](plan-0.67.0.md) defines the index and Java coverage.
2. [0.68.0](plan-0.68.0.md) adds configuration and lifecycle behavior
   using those IDs. A callable factory does not guarantee a managed bean.
3. [0.69.0](plan-0.69.0.md) adds observable behavior and data semantics
   under the applicable settings. A successful reconnect does not prove freshness.
4. [0.70.0](plan-0.70.0.md) reconciles the whole index with a single
   candidate revision and asks the maintainer to review the boundary.
   The internal 1.0.0 candidate is a later action, not the 0.70.0 build.

### Common checks for the four plans

- Implement sequentially from the latest reviewed main, one milestone
  branch at a time. Do not start the next on an unreviewed predecessor.
  At implementation only, the coordinator updates `gradle.properties`,
  [unreleased notes](unreleased.md), [policy](../gradle/compatibility-policy.json),
  [validator](../scripts/api_policy.py) and [pinned tests](../scripts/api_policy_test.py).
  Advance the reviewed snapshot pair from 0.66.0 to 0.67.0, then one
  step per milestone. Never refresh fingerprints to silence drift or
  replace the published 0.55.0 direct and 0.17.0 historical baselines.
- Keep a single writer for the shared index. Assign at most two
  independent investigations or disjoint test changes. An independent
  reviewer challenges false passes and compatibility claims before
  handoff. The coordinator runs Gradle and owns the final diff.
- Use Java 17 and the [exact support policy](support-policy.md#jvm-support):
  Boot 2.7.18 Legacy, 3.5.7 and 4.0.0 Primary; nine aligned Gradle
  combinations on Hazelcast 5.5.0, 5.6.0 and 5.7.0. Apply the documented
  exclusion only with `hazelcast-spring:5.6.0`. Run the three Maven
  profiles on 5.7.0 only. Test the modules and all three examples
  against the same staged snapshot. Keep the unsigned final-coordinate
  rehearsal separate and verify its own manifest.
- Require automatic Integration Tests (`all-tests`) and Compatibility
  on the same PR head. The [GitHub Monitor](multi-agent-plan.md#github-monitor)
  checks revision, attempts, Docker, four tracing reports, 22 JMH smoke
  cases, expiry controls and nine replays, upgrade/rollback reports,
  policy and rehearsal. Retain links, resolved versions, input hashes,
  counts and limitations. Missing, stale, skipped or conflicting required
  evidence blocks acceptance. A retry does not explain an earlier failure.
- No production behavior, dependency or support change is implicit.
  Stop for a decision on material changes. No milestone authorizes a
  freeze, stage closure, final version, signing, tag, upload or publication.

## Approved stages to 1.0.0

**Decision:** following the audit of main at [PR #52](upgrade-guide.md#ci-confirmation-for-0470),
the maintainer selected A -> B -> C -> D in the request to plan 0.48.0.
Complete and review each stage before starting the next. Record evidence
and remaining risks here at each transition. A stage is an outcome, not
a promise of a separate release. Assign new versions only after approval.

| Stage | Consumer outcome | Exit criteria |
|---|---|---|
| A. Safe startup and operation (complete) | A Spring context owns only its own member. An offline client cannot appear ready just because monitoring started late. Failed metrics registration is retriable. | Prove collision handling, close and failed refresh, offline startup and recovery, and retry without missing or duplicate meters across starters. Document migration for intentional sharing. |
| B. Predictable cache reads (complete) | A runnable application demonstrates tenant-safe keys, updates and eviction, bounded reads and when to bypass Near Cache. | Verify native and JCache modes, tenant isolation, a disconnected reader and an uncached control. Document freshness limits. Distinguish absence, timeout and offline without implicit write replay or new defaults. |
| C. Stable contracts (complete) | Consumers know which Java types, settings, diagnostics and integrations are stable and how to upgrade. | Review API and metadata differences, optional dependencies, adapter duplication, support tiers and deprecations. Rehearse unchanged binaries and rebuilds. Document supported versions, exclusions and migration windows before freezing contracts. |
| D. Release candidate and 1.0 decision (in progress) | Consumers can reproduce the direct upgrade and rollback with the intended artifacts. | Meet the [release criteria](#100--release-criteria) and [distribution checks](library-audit.md#distribution). Review the cumulative changes, final payloads, upgrade evidence and rollback. Stop on unresolved ownership, readiness or upgrade failures. |

Keep regression tests, runnable examples and upgrade notes with each
change. Decide on a public checkpoint separately. No tag, upload or
publication follows from approval of this route.

### Outside the approved route

The [address validation candidate](bracketed-address-candidate.md),
[member storage and conditional update pilots](library-audit.md#product-options),
new public abstractions, changes to supported Boot lines and promotion
of multiple clients or Native Image require a separate decision. Do not
assign them to a version as part of these stages.

## Compatibility decisions before 1.0

### C1. Hazelcast 5.5, 5.6 and 5.7

See the [development results and 5.6.0 condition](compatibility-matrix.md#hazelcast-version-policy).
Keep these gates for future upgrades; the public
`com.hazelcast.client.config.RoutingMode` is absent from the `5.5.0` JAR.

1. Identify consumers needing older Java libraries separately from consumers
   connecting a 5.7 client to older servers. Record the required combinations.
2. Compare public routing and JCache APIs in all three jars. Prototype a
   narrow adapter if needed. Preserve both routing modes, the supplied
   instance and client/member provider selection. Isolate any unavoidable
   internal dependency and document its failure mode.
3. Build the candidate once. Run isolated consumers against that same
   artifact with aligned `hazelcast` and optional `hazelcast-spring` versions
   of `5.5.0`, `5.6.0` and `5.7.0`. Assert resolved versions, record artifact
   checksums and test routing, Compact, JCache, listeners and Hibernate L2.
   Run separate client/server combinations where required.
4. Publish only verified combinations. If maintaining a single artifact
   requires fragile fallbacks, retain the 5.7 baseline and document options
   for legacy consumers. Record the decision in the compatibility matrix.

### C2. Multiple clusters

The [two-client experiment](multi-cluster-decision.md#0350-experiment)
exists on Boot 3.5.7 and Hazelcast 5.7.0. Review the
[C2 conditions](multi-cluster-decision.md#conditions-to-reopen) and
partial detach failures before considering promotion. This is not failover
or a reason to extend the single-instance compatibility grid.

### C3. Spring AOT and native images

The [0.21.0 client experiment](plan-0.21.0.md) passed for one fixture.
[0.22.0](plan-0.22.0.md) verified listener lifecycle integration. Keep
[C3 experimental](aot-native-decision.md#0420-evidence-and-0430-scope).
[0.43.0](plan-0.43.0.md) verified one consumer-owned recipe, not starter-wide support.
The following starter-wide work is conditional on a separate decision.

Inventory runtime scanning, reflective constructors, proxies and resource
lookups. Prototype build-time Compact and listener registration plus runtime
hints in the modern starter. Keep a JVM fallback. Build and launch a native
consumer in CI, perform a Compact round trip and receive a listener event.
Record build cost, startup, unsupported optional integrations and dependency
limitations. Scope support to the combinations actually exercised.

## Approved 1.x contract and internal candidate

After [PR #72](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/72)
merged as `9c7831b1e32140e3b77fb94f32f698f9a1ad3831`, the maintainer
approved the [1.x contract](stable-contract.md), including the exclusions
and migration costs in the [review](stage-d-contract-review.md), and
authorized preparation of an internal 1.0.0 candidate. This decision
supersedes the earlier pending-review status. The protected boundary is
fixed for candidate review; changes require a new maintainer decision.

Protect only the stated Java operations and retained scanners, Spring
behavior, HTTP and meter observations. Preserve the documented data
recipe limits: strict IMap reads require an uncached client. Neither
reconnect nor TTL promises freshness by a deadline. Internal wiring,
paired clients and native recipes do not become supported APIs.
The [support and migration policy](support-policy.md) still applies.

Prepare final coordinates and cumulative notes in a separate PR. Compare
the 1.0.0-SNAPSHOT policy candidate to 0.70.0-SNAPSHOT without treating
0.x as stable. Keep the 0.55.0 direct and 0.17.0 historical checks.
Require a fresh matrix and separate unsigned 1.0.0 rehearsal on the same
head. After review and merge, verify tree equality and revalidate the
exact main revision. Do not reuse 0.70.0 results as candidate evidence.

Stage D remains open. This approval does not authorize signing, a tag,
a release workflow, a GitHub Release or any upload. A signed dry run
requires explicit approval for the reviewed main SHA.

## 1.0.0 | Release criteria

- Compare public Java APIs with the previous published artifacts using an
  API compatibility report. Review removals, overloads and deprecated scanner
  APIs. Document replacements and migration windows.
- Snapshot configuration keys, defaults, metadata, metric names, tags and
  endpoint fields. Verify existing example configurations still start.
- Run consumer tests on each supported Boot and Hazelcast combination.
  Record the actual runtime versions and distinguish skipped tests from passes.
- Publish an upgrade guide, support matrix and release evidence. Record any
  deferred prototype explicitly so experimental integrations stay outside
  the stable contract until verified.
