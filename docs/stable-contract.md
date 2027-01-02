# Approved 1.x contract

[Maintainer decision](roadmap-to-1.0.md#approved-1x-contract-and-internal-candidate): approved for 1.x. This index covers the ten modules.
It does not grant support to every public declaration. The [support policy](support-policy.md)
and [tested matrix](compatibility-matrix.md#hazelcast-version-policy)
apply unless a row is narrower. A module owner reviews the promise with
an independent API reviewer; starter owners review their own Boot line.
All dispositions remain subject to the existing compatibility checks.

## Java inventory

The key is permanent. Owner is the artifact suffix after
`hazelcast-toolkit-`. Names are exact binary names relative to
`io.github.javaquasar.hazelcast.toolkit.`; dollar signs identify nested
types. Each selector covers all declared public and protected members
in the direct report's `modules[artifact].declarations[type]` including
constructors, overloads, enum and record members. The protected guarantee
is the stated operation, not implementation details or subclassing.
Only identified SPIs are offered for implementation. Synthetic and bridge
members remain linkage checks, not independent source APIs.

- **protected:** preserve the stated consumer use. No migration for an
  unchanged call unless specified.
- **retained:** deprecated since 0.9.0 with `forRemoval=false` for all
  of 1.x. No removal notice or clock starts here.
- **internal:** exposed implementation or framework wiring; avoid new
  direct use. Existing callers remain in compatibility review.
- **experimental:** tested recipe only. No promotion or general support.
  An unresolved disposition blocks review rather than defaulting to internal.

| ID | Owner | Disposition | Binary selectors | Operation and boundary | Evidence | Migration |
|---|---|---|---|---|---|---|
| J01 | core | protected | `annotation.HzCompact`, `annotation.HzCompact$NoopCompactSerializer`, `annotation.HzIMapListener`, `annotation.HzReliableTopicListener`, `annotation.HzTopicListener` | Declare Compact and map/topic listeners. Noop is the annotation sentinel, not a serializer to install. | [CompactHierarchyCompatibilityTest][hierarchy], [ListenerCleanupCompatibilityTest][cleanup], [TopicEventCompatibilityTest][consumers] | Keep annotations; supply real serializers explicitly. |
| J02 | scan-api | protected | `scan.api.ClassScanner` | Implement findAnnotated and findSubTypes; discovery is not registration. | [CompactHierarchyCompatibilityTest.FixtureScanner][hierarchy] | Keep SPI implementations. |
| J03 | scan-reflections | protected | `scan.reflections.ReflectionsClassScanner` | Construct the Reflections adapter. | [ScannerExample.verify][scanner] | Register discovered types separately. |
| J04 | scan-reflections | retained | `scan.reflections.compat.CompactClassesScanner`, `scan.reflections.compat.CompactScanResult` | Link old scan and scanCompactSchemas callers and results. | [ScannerCaller][callers], [retention check][retention] | Optional [migration][scanner]; no removal in 1.x. |
| J05 | runtime | protected | `hazelcast.HazelcastClientConfigCustomizer`, `hazelcast.HazelcastClientFactory` | Construct a client or configuration; implement the client customizer. | [HazelcastCompatibilityTest][consumers] runningClientAndDiagnosticsReflectEffectiveRouting | Keep existing overloads and explicit overrides. |
| J06 | runtime | protected | `hazelcast.HazelcastClientNameBuilder`, `hazelcast.HazelcastInstanceModeResolver` | Build client names and resolve instance modes. | [HazelcastClientNameSettingsTest][runtime], [ClientSelectionCompatibilityTest][consumers] | Retain existing input precedence. |
| J07 | runtime | protected | `hazelcast.HazelcastMemberConfigCustomizer`, `hazelcast.HazelcastMemberFactory` | Create member or config, customize and use withMaps. | [HazelcastMemberFactoryTest][runtime] memberMapSettingsAreAvailableBeforeTheFirstCustomizer | Use withMaps for explicit map settings. |
| J08 | runtime | protected | `hazelcast.compact.CompactClientConfigSupport`, `hazelcast.compact.CompactClientConfigSupport$SerializerResolver` | Register Compact types and supply a serializer resolver. | [CompactClientConfigSupportTest][runtime], [CompactHierarchyCompatibilityTest][consumers] | Do not conflate reflection with serializer registration. |
| J09 | runtime | protected | `hazelcast.config.ClientRetryProperties`, `hazelcast.config.HazelcastClientNameSettings`, `hazelcast.config.HazelcastClientProperties`, `hazelcast.config.HazelcastClientProperties$Network` | Read and configure client inputs, naming, retry and network. | [ClientDefaultsCompatibilityTest][consumers], [HazelcastClientNameSettingsTest][runtime] | Keep omission distinct from override. |
| J10 | runtime | internal | `hazelcast.config.HazelcastConnectionSettingsResolver`, `hazelcast.config.HazelcastHibernateInstanceConfigurer` | Resolve effective settings and integrate Hibernate across adapters. | [ClientSelectionCompatibilityTest][consumers], [L2 startup][meters] | Use bound properties and supported adapters. |
| J11 | runtime | protected | `hazelcast.config.HzToolkitProperties`, `hazelcast.config.HzToolkitProperties$Actuator`, `hazelcast.config.HzToolkitProperties$Actuator$NearCacheCheck`, `hazelcast.config.HzToolkitProperties$Actuator$ToolkitEndpoint`, `hazelcast.config.HzToolkitProperties$Client`, `hazelcast.config.HzToolkitProperties$Compact`, `hazelcast.config.HzToolkitProperties$Health`, `hazelcast.config.HzToolkitProperties$Hibernate`, `hazelcast.config.HzToolkitProperties$Hibernate$L2`, `hazelcast.config.HzToolkitProperties$Hibernate$L2$RegionFactoryType` | Configure diagnostics, client, Compact, health and Hibernate options. | [Shared binding tests][binding] | Use typed properties; opt in explicitly. |
| J12 | runtime | protected | `hazelcast.config.HzToolkitProperties$Instance`, `hazelcast.config.HzToolkitProperties$Instance$Mode`, `hazelcast.config.HzToolkitProperties$Member`, `hazelcast.config.HzToolkitProperties$Member$Join`, `hazelcast.config.HzToolkitProperties$Member$Network`, `hazelcast.config.HzToolkitProperties$Metrics`, `hazelcast.config.HzToolkitProperties$Metrics$DiagnosticEndpoint`, `hazelcast.config.HzToolkitProperties$Network`, `hazelcast.config.HzToolkitProperties$SpringCache`, `hazelcast.config.HzToolkitProperties$SpringCache$Mode` | Select instance, member networking, metrics and cache mode. | [Shared binding tests][binding] | Retain legacy fallback; select modes explicitly. |
| J13 | runtime | protected | `hazelcast.config.MemberMapProperties`, `hazelcast.config.MemberMapProperties$Eviction`, `hazelcast.config.NearCacheProperties`, `hazelcast.config.NearCacheProperties$Eviction`, `hazelcast.config.NearCacheProperties$MapSettings` | Configure map rules and eviction. | [MemberMapCompatibilityTest][consumers], [NearCacheCompatibilityTest][consumers] | Distinguish member settings from client Near Cache. |
| J14 | runtime | internal | `hazelcast.internal.ClientRetryConfigurer`, `hazelcast.internal.HazelcastConnectionValidator`, `hazelcast.internal.MemberMapSettings`, `hazelcast.internal.NearCacheConfigurer` | Adapter implementation, not a consumer SPI. | [Member map guidance][java], [ClientSelectionCompatibilityTest][consumers] | Use MemberMapProperties, withMaps and public customizers. |
| J15 | spring-common | internal | `spring.actuator.HazelcastHealthSnapshot`, `spring.actuator.HazelcastHealthSnapshot$Monitor` | Build passive membership observations. | [HealthHttpTest][http] | Consume readiness, not monitor internals. |
| J16 | spring-common | protected | `spring.actuator.HazelcastToolkitDiagnostics` | Read toolkit diagnostics directly. | [HazelcastCompatibilityTest][consumers] diagnosticsDoNotHideRoutingLinkageErrors | Keep caller-owned instances. |
| J17 | spring-common | internal | `spring.actuator.NearCacheProbe`, `spring.actuator.NearCacheProbe$EntityIdTypeResolver`, `spring.actuator.NearCacheProbe$L2CacheEvictor`, `spring.actuator.NearCacheProbe$NewContextLoader` | Resolve probe IDs; persistence callbacks are internal, with no independent callback guarantee. | [NearCacheProbeTest](../toolkit-spring-common/src/test/java/io/github/javaquasar/hazelcast/toolkit/spring/actuator/NearCacheProbeTest.java), [direct comparison][direct] | Use configured endpoints, not injected probe internals. |
| J18 | spring-common | protected | `spring.cache.HazelcastJCacheManagerFactory` | Create a JCache manager bound to the supplied instance. | [HazelcastCompatibilityTest][consumers] conflictingModesStillBindToCallerOwnedInstancesOnIndependentClusters | Keep provider and instance explicit. |
| J19 | spring-common | internal | `spring.compact.SpringCompactSerializerResolver`, `spring.config.MemberMapConfiguration` | Bridge Spring serialization and map configuration. | [CompactHierarchyCompatibilityTest][consumers], [MemberMapCompatibilityTest][consumers] | Use J08 and J13. |
| J20 | spring-common | protected | `spring.listener.HzListenersAutoRegistrar` | Register and remove owned listeners. | [HazelcastCompatibilityTest][consumers] registrarRemovesOnlyItsOwnTopicListener | Retain foreign registrations. |
| J21 | metrics-spring | protected | `metrics.spring.HazelcastIMapNearCacheMetricsBinder`, `metrics.spring.HazelcastNearCacheMetricsBinder` | Construct IMap-only binders (3/4 arguments) or combined binders (2/4/5). | [LegacyTwo, LegacyFour, TaggedCombined, IMapThree, TaggedIMap][callers] | Untagged overloads stay; use a valid alias for tagged forms, never null. |
| J22 | metrics-spring | protected | `metrics.spring.HibernateL2MetricsBinder` | Bind Hibernate L2 metrics. | [HibernateMetricsTestSupport][meters] | Keep optional prerequisites. |
| J23 | metrics-spring | internal | `metrics.spring.HzToolkitMetricsController` | Controller implementation, not a subclassing API. | [DiagnosticHttpTest][http] | Prefer starter discovery; distinguish route and bean. |
| J24 | spring-boot2 | internal | `springboot2.actuator.HazelcastNearCacheEndpoint`, `springboot2.actuator.HazelcastToolkitEndpoint` | Adapters for Near Cache and summary endpoints. | [SummaryHttpTest][http], [direct comparison][direct] | Use documented routes. |
| J25 | spring-boot2 | protected | `springboot2.actuator.HazelcastToolkitHealthIndicator` | Construct the health indicator with default or explicit data-member policy. | [HealthHttpTest][http], [direct comparison][direct] | Preserve both constructor choices. |
| J26 | spring-boot2 | internal | `springboot2.config.HazelcastActuatorAutoConfiguration`, `springboot2.config.HazelcastHealthAutoConfiguration`, `springboot2.config.HazelcastHibernateL2AutoConfiguration`, `springboot2.config.HazelcastJCacheAutoConfiguration`, `springboot2.config.HazelcastNativeSpringCacheAutoConfiguration`, `springboot2.config.HazelcastToolkitAutoConfiguration`, `springboot2.config.HazelcastToolkitEndpointAutoConfiguration` | Automatic Spring wiring, not a subclassing SPI. Preserve compatibility for direct diagnostic factory calls. | Boot2AutoConfigurationConditionTest [diagnosticFactoryRetainsDirectCallWithoutRegisteringTwice][manual] | Prefer discovery; explicit imports are not equivalent. |
| J27 | spring-boot3 | internal | `springboot3.actuator.HazelcastNearCacheEndpoint`, `springboot3.actuator.HazelcastToolkitEndpoint` | Adapters for Near Cache and summary endpoints. | [SummaryHttpTest][http], [direct comparison][direct] | Use documented routes. |
| J28 | spring-boot3 | protected | `springboot3.actuator.HazelcastToolkitHealthIndicator` | Construct the health indicator with default or explicit data-member policy. | [HealthHttpTest][http], [direct comparison][direct] | Preserve both constructor choices. |
| J29 | spring-boot3 | internal | `springboot3.config.HazelcastActuatorAutoConfiguration`, `springboot3.config.HazelcastHealthAutoConfiguration`, `springboot3.config.HazelcastHibernateL2AutoConfiguration`, `springboot3.config.HazelcastJCacheAutoConfiguration`, `springboot3.config.HazelcastNativeSpringCacheAutoConfiguration`, `springboot3.config.HazelcastToolkitAutoConfiguration`, `springboot3.config.HazelcastToolkitEndpointAutoConfiguration` | Automatic Spring wiring, not a subclassing SPI. Preserve compatibility for direct diagnostic factory calls. | Boot3AutoConfigurationConditionTest [diagnosticFactoryRetainsDirectCallWithoutRegisteringTwice][manual] | Prefer discovery; explicit imports are not equivalent. |
| J30 | spring-boot3 | experimental | `springboot3.multiclient.HazelcastClientRegistry`, `springboot3.multiclient.MultiClientBindings`, `springboot3.multiclient.MultiClientBindings$Binding` | Use the Boot 3 paired-client recipe only. | [Two-client experiment][multi] | Do not assume automatic routing or failover. |
| J31 | spring-boot4 | internal | `springboot4.actuator.HazelcastNearCacheEndpoint`, `springboot4.actuator.HazelcastToolkitEndpoint` | Adapters for Near Cache and summary endpoints. | [SummaryHttpTest][http], [direct comparison][direct] | Use documented routes. |
| J32 | spring-boot4 | protected | `springboot4.actuator.HazelcastToolkitHealthIndicator` | Construct the health indicator with default or explicit data-member policy. | [HealthHttpTest][http], [direct comparison][direct] | Preserve both constructor choices. |
| J33 | spring-boot4 | internal | `springboot4.config.HazelcastActuatorAutoConfiguration`, `springboot4.config.HazelcastDiagnosticsAutoConfiguration`, `springboot4.config.HazelcastHealthAutoConfiguration`, `springboot4.config.HazelcastHibernateL2AutoConfiguration`, `springboot4.config.HazelcastJCacheAutoConfiguration`, `springboot4.config.HazelcastNativeSpringCacheAutoConfiguration`, `springboot4.config.HazelcastToolkitAutoConfiguration`, `springboot4.config.HazelcastToolkitEndpointAutoConfiguration` | Automatic Spring wiring, not a subclassing SPI. | Boot4AutoConfigurationConditionTest [conditions][binding] | Prefer discovery; explicit imports are not equivalent. |
| J34 | test | protected | `test.HazelcastTestCluster` | Use isolated embedded or container clusters, registerProperties and close. | [HazelcastTestClusterTest][testkit] embeddedClustersAreIsolatedAndCloseIndependently | Test scope only; no production cluster management. |

### Review procedure

Run the [Java checks](plan-0.67.0.md#challenge-and-verify) on verified
candidate artifacts. The [direct report][direct] compares against 0.55.0
and reconciles exact module/type pairs, not a hard-coded count. Retrieve
each member's JVM descriptor there. Review changes against the independent
[0.17.0 register](../gradle/api-review.json) and the [overload fixtures](../scripts/api_fixtures.py).
A binary pass does not prove source selection or effective behavior.
Keep this table and the named probes under review; counts cannot validate
the prose. Mark a missing test as a gap, never as a successful run.

## Spring activation and ownership

**Protected** for the three [tested starter lines](support-policy.md#jvm-support),
unless narrowed below. The runtime owner maintains effective settings;
each starter owner maintains binding, discovery and bean lifetime on
its own line (J26, J29, J33). Use normal starter discovery. The
[key inventory](../gradle/configuration-contract.json) is authoritative
for exact spellings, types, field lists and metadata defaults; the rows
below refer to its groups, not a second list of settings.

Check [final metadata][binding] against **0.17.0**, not 0.55.0. In
`previousGaps` only the historical Boot 2 JAR may lack these five
`hazelcast.client.` definitions. All five are required now, without
explicit metadata defaults. The legacy Java bean starts with:

| S01 legacyClient field (J09) | Omitted | Explicit selection |
|---|---|---|
| cluster-name | dev | Client fallback when shared name is blank |
| enterprise-license-key | empty | License fallback for both modes |
| instance-name | empty | Used verbatim only with absent or blank client.base-name. A nonblank base wins before sanitization, even for punctuation alone. See [HazelcastClientNameSettingsTest][runtime]. |
| network.cluster-members | empty list | Client fallback for empty shared seeds |
| network.smart-routing | true | Legacy routing selection |

Use [ConfigurationCompatibilityBindingTestSupport][yaml] and
[ClientSelectionCompatibilityTest][consumers] for S01. Keep legacy
inputs only where that fallback is intended. A null inventory value
means no metadata default. Generated parents, management properties and
the experimental Boot 3 paired-client switch (J30) are not extra promises.
Check runtime hints in SpringConfigurationMetadataTest, not by comparing
generated starter resources across Boot lines.

| ID and scope | Effective behavior | Absence, failure and migration | Executable evidence |
|---|---|---|---|
| S02 shared and modes J05–J12 | CLIENT by default; MEMBER uses member settings. Shared nonblank name/license and nonempty seeds win. Blank or empty selects mode-specific fallbacks. | Invalid effective seed fails with an indexed, redacted diagnostic, not legacy fallback. NONE skips managed creation and inactive seeds; supply an instance for dependent integrations. Misplaced inputs are not aliases. | [YAML][yaml], StartupPropertyDiagnosticsTestSupport, [ClientSelectionCompatibilityTest][consumers] |
| S03 client J05 J06 J09 J11 | Explicit reconnect and retry fields apply before customizers. Unspecified fields retain provider behavior even on a partial override. | Metadata numbers are not forced overrides. Check omitted and single-field cases after changing provider. No client tuning in MEMBER or NONE. | ClientRetryBindingTestSupport, [ClientDefaultsCompatibilityTest][consumers] |
| S04 Near Cache J11 J13 | Off by default. When enabled, apply named maps and mapEntryFields before customizers; provider TTL, idle, size and invalidation unless set, toolkit eviction policy LRU. | Off does not suppress application customization. No starter client rules in MEMBER or NONE. Set local TTL explicitly when required. | NearCacheBindingTestSupport, [expiry controls](plan-0.66.0.md#verification) |
| S05 member J07 J12 J13 | Member fallback cluster dev, port 5701; validate listening port before customization and effective TCP/IP seeds afterwards. Apply member.maps and memberMapEntryFields before ordered customizers. Winning profile replaces the list; empty clears. | A malformed winner cannot inherit missing entries. Use managed non-lite MEMBER for declarative maps, not CLIENT, NONE, a replacement factory or an existing instance. | [HazelcastMemberFactoryTest][runtime] customizerCanReplaceInvalidMemberPortsOrDisableTcpIp, MemberMapBindingTestSupport |
| S06 Compact J01 J08 J11 J19 | Bind single and multiple scan roots; resolve managed serializers in the tested context hierarchy. | Discovery is not registration. Check parent/child selection; do not rely on arbitrary cross-context lookup. | [YAML][yaml] bindsCompactRootsAndOptionalFlagsFromYaml, ManagedCompactTestSupport, [hierarchy][hierarchy] |
| S07 integration J18 J19 | Spring Cache defaults to JCACHE. Application managers override independently. Without the Spring adapter keep the underlying JCache manager if available. | Without the API no toolkit JCache manager or implicit native fallback. Boot 2/3 select alternate wiring; Boot 4 keeps core wiring. For native choose it explicitly and supply aligned hazelcast-spring. | OptionalCacheMetricsTestSupport, [isolated Maven classpaths][isolated], [migration](upgrade-guide.md#optional-jcache) |
| S08 integration J10 J11 J22 | Hibernate L2 opt-in. Preserve explicit non-topology settings. Native topology must agree with the live instance; conflicting instance names fail configuration. | Extended JCache needs a manager; native needs its provider. Native Hibernate 7 factories are not qualified. Do not infer L2 availability from Spring Cache. Check optional dependencies before enabling. | [HazelcastHibernateInstanceConfigurerTest][runtime], HibernateL2OptionalJCacheTestSupport, [conditions][conditions], [migration](upgrade-guide.md#hibernate-l2-without-jcache) |
| S09 integration J15–J17 J24–J29 J31–J33 | Health requires opt-in and instance. The name `hazelcastToolkitHealthIndicator` suppresses the default; another name coexists. Toolkit endpoint and Near Cache check are separate opt-ins. | Use the canonical name to replace health. Enabling a flag does not install Actuator, supply a persistence context or expose a route. | [conditions][conditions], [YAML][yaml] optionalFlagsDefaultOffWithOrWithoutOptionalClasses, [HTTP][http] |
| S10 integration J21–J23 J26 J29 J33 | Metrics and diagnostic controller are separate opt-ins. Controller requires instance and JCache manager. Boot 2/3 companion registers once; old direct method still callable. Boot 4 has separate wiring. | No controller with either bean missing. Use discovery, not a lone configuration import. Boot 3 companion requires single-client mode. Meter registration needs a registry; constructing a binder does not. | [conditions][conditions], OptionalCacheMetricsTestSupport, [Maven][isolated], [manual migration][manual] |
| S11 instances J05 J07 J26 J29 J33 | Managed client/member stops on close and late failed refresh. A replacement context can connect to the still-running member. Direct named creation without maps can reuse a foreign member; never infer ownership from the return value. | The default managed member factory rejects collisions without stopping the existing member. Borrowed instances with destruction disabled remain caller-owned. Choose a unique name or explicitly supply the instance. | [MemberOwnershipTestSupport][ownership], [RuntimeRecoveryCompatibilityTest][consumers] managedMemberRejectsAnExistingOwner |
| S12 cleanup J20–J22 | Remove owned subscriptions on close or failed refresh; allow replacement on a borrowed client. A failed Hibernate bind can be retried. | Only J20 retries newly thrown removals once after siblings on first destruction; no retry on false. Do not assume meter listeners retry. Persistent failure may leave callbacks. Inspect warnings, keep handlers idempotent and do not stop the shared client. | [failedRefreshAllowsReplacement][cleanup], [RuntimeRecoveryCompatibilityTest][consumers] failedHibernateBindCanBeRetried, [limits](upgrade-guide.md#0450-listener-cleanup) |

Unqualified support fixtures above live in [spring-common][fixtures].
Run the corresponding Boot 2, 3 and 4 subclasses. For **conditions**
check Boot{2,3,4}AutoConfigurationConditionTest in each starter.
Require omittedSettingsKeepClientAndMemberDefaults even if the
metadata is byte-identical. Verify actual bean counts even if the
factory descriptor still links. A filtered classloader alone cannot
substitute for the isolated consumers. See [verification](plan-0.68.0.md#challenge-and-verify).

[fixtures]: ../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test
[yaml]: ../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/ConfigurationCompatibilityBindingTestSupport.java
[ownership]: ../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/MemberOwnershipTestSupport.java
[isolated]: ../experiments/maven-consumer/verify.py
[conditions]: ../toolkit-spring-boot2/src/test/java/io/github/javaquasar/hazelcast/toolkit/springboot2/config/Boot2AutoConfigurationConditionTest.java

## Operator and data behavior

These rows inherit the [Spring conditions](#spring-activation-and-ownership)
on the stacks exercised by each test. HTTP and rollback use Hazelcast
5.7.0; the nine Gradle cells cover the D01–D04 packaged exercises,
not every fault injection. Starter owners maintain O01–O03, metrics-spring
owns O04–O05, and the example and upgrade maintainers own D01–D06.
D rows describe **tested recipes**, not a new toolkit API, automatic
routing, server guarantees or transactional semantics. Run the
[negative controls](plan-0.69.0.md#verification-and-exit) on the same head.

### Operations

Use the [probe configuration](actuator-operations.md#passive-http-contract-tests)
and default status mapping. The application must include the indicator
in readiness. Hidden details give status only; hidden components can
make the direct path return 404. Do not infer security or external
exposure from a loopback test.

| ID and activation | Expected result | Adverse result and operator action | Evidence |
|---|---|---|---|
| O01 S09 J15 J25 J28 J32 | GET `/actuator/health/hazelcastToolkit` and configured readiness return 200 UP with a data member or default lite-only policy. | Strict lite-only returns 503 DOWN (NO_DATA_MEMBERS), as do empty (NO_MEMBERS), unavailable (MEMBERSHIP_UNAVAILABLE) and disconnected (CLIENT_DISCONNECTED) observations. Stopped lifecycle takes precedence (LIFECYCLE_NOT_RUNNING). Keep liveness independent: 200 UP for the healthy process. | [HealthHttpTest, SummaryHttpTest][http] |
| O02 S09 J15 J16 J24 J27 J31 | GET `/actuator/hazelcastToolkit` returns 200 even when DOWN. Exact fields: status, mode, memberCount, dataMemberCount, liteMemberCount, routing, cacheProviders, listeners.{map,topic,reliableTopic}, compact.registrations. | No exposure or registration: 404; POST to exposed read-only endpoint: 405. An observed disconnect during inspection invalidates all three counts (-1), even across immediate reconnect. A new read can succeed. Reject private markers, extra fields or distributed-object probes. Route traffic by readiness, not this status code or cached membership. | [SummaryHttpTest, HttpFixture][http], [interrupted observations](actuator-operations.md#passive-http-contract-tests) |
| O03 S10 J23 | With diagnostics and required beans, GET `/hz-toolkit/hz/maps` returns 200. This is separate from passive health. | Missing JCache API or manager: 404, even for an IMap route. Check activation before changing exposure. Close owned manager only; do not shut down borrowed resources. | [DiagnosticHttpTest, DiagnosticWithoutJCacheHttpTest][http], [route requirements](actuator-operations.md#when-the-maps-route-is-missing) |
| O04 S10 S12 J21 | Bound client targets: `hazelcast.toolkit.near.cache.` + gauges enabled, owned.entries, owned.entry.memory.bytes and function counters hits, misses, invalidations, evictions, expirations. Tags cache and kind (imap or jcache); logical client only when explicitly supplied. | Missing statistics read zero, not a proof of inactivity. Exclusion wins. Reads must not create objects. Destroy removes owned series, preserves application replacements. Keep IDs distinct; no concurrent external replacement guarantee. | [MeterContract and ownership checks][meters] including HazelcastNearCacheMetricsBinderTest, [client schema](micrometer-compatibility.md#two-client-meters) |
| O05 S08 S10 J22 | With metrics and entity manager factory, bind `hazelcast.toolkit.hibernate.` + gauge statistics.enabled and function counters `{l2,query.cache}.{hit,miss,put}.count`. Tag regionFactory: JCACHE, HAZELCAST_LOCAL or HAZELCAST. | Compare separate readings, not just seven names. Resolve conflicts before manual bind retry. No provider certification, automatic detach or exporter format promise. | [HibernateMetricsTestSupport, MeterContractTest][meters], [retry](micrometer-compatibility.md#hibernate-registration) |

Reject a count-preserving rename, changed tag, swapped statistic or
ordinary Counter substituted for a FunctionCounter. Run the [live meter
tests](micrometer-compatibility.md#run-locally) as well as comparator fixtures.

### Application data

| ID and activation | Expected result | Counterexample and migration | Evidence |
|---|---|---|---|
| D01 S07 J18 J19 | Run native IMap and pre-provisioned String/String JCache separately behind Spring proxies. Rename updates title and evicts summary. Successful deletion evicts both. Failure before mutation preserves both. | Same ID in another tenant must stay unchanged. Reject raw integer JCache puts; native numeric and string keys differ. Use trusted tenants, versioned length-prefixed keys and separate caches; drain writers, never fall back to scalar keys. A cache failure cannot undo a store write. | [PredictableCacheReadsCompatibilityTest][reads] nativeTenantLifecycle and jcacheTenantLifecycle, [key migration][tenant] |
| D02 S03 S04 J05 | Strict IMap path: check actual client after customization for exact and wildcard rules. Uncached results distinguish Found, Missing, Busy (admission), Expired (budget) and Offline. | Disconnected work may expire or report offline; never convert it to absence. Require the acknowledged update and deletion on the independent direct reader. Never retry via a cached client, including on rollback. No cancellation guarantee. | [StrictReadFreshnessTest](../example-spring-boot3/samples/cache-catalog/test/sample/outage/StrictReadFreshnessTest.java), [boundedTenantReadOutcomes][reads], [route selection][routes] |
| D03 S04 J13 | Isolate only the cached reader. Track fresh, stale and unavailable separately per updated and deleted key. Their sum per key must match sample count. Three consecutive matching pairs give CONVERGED. | Without TTL, NOT_CONVERGED is a valid observation, never evidence of safety. Neither stale hits nor convergence is required in 15 seconds. Reconnect and O01 are not freshness signals. Keep strict traffic on D02. | [nearCacheReaderReconnect][reads], [independent control](upgrade-guide.md#independent-reconnect-control) |
| D04 S04 J13 | Tolerant IMap reads: keep invalidation enabled and evaluate opt-in local TTL from insertion. Check original hits, then attributed refetch per key including deletion, without subsequent divergence. | Five-second TTL and seven-second exercise are test parameters. No deadline from a write or reconnect. Max idle cannot age a hot entry. Account for extra sockets; losing the original relay pair invalidates connected attribution even with equal UUIDs. Do not extend this to JCache. | [0.66.0 controls](plan-0.66.0.md#merge-and-ci), [expiry procedure][expiry], [trace replay](../scripts/check_expiry_trace.py) |
| D05 S06 J01 J08 | Boot 3 evolution fixture on 5.7.0: missing label reads as legacy. Old read preserves new data; old replacement write loses label. | STRING revision must fail in INT32 reader. Deploy tolerant readers before writers; stop lossy writes or migrate to a new field/type before rollback. No arbitrary schema preservation. | [Compact evolution](upgrade-guide.md#compact-evolution) and [phase checks](../scripts/stage_d_assessment.py) |
| D06 S06 S07 S11 J08 J18 | On 5.7.0 only, direct rollback to 0.55.0 covers three starter lines. Cold rollback restores the old graph on an empty disposable cluster. Retained rollback uses one live member, distinct clients, the same JCache backing Spring, and both Compact records. Check UUID, port, process, record digests, zero residual clients and cumulative puts 2/3/3. | A refill masks loss. Require missing-B with intact control on induced loss. Isolate real failures and preserve the source of truth. No rolling upgrade or persistence inference. | [Cold](upgrade-guide.md#direct-upgrade-and-cold-rollback), [retained](upgrade-guide.md#rollback-with-retained-cache-data), [migration drill](upgrade-guide.md#application-migration-drill) |

[reads]: ../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/PredictableCacheReadsCompatibilityTest.java
[tenant]: ../example-spring-boot3/samples/cache-catalog/README.md#rename-one-tenants-book
[routes]: ../example-spring-boot3/samples/cache-catalog/README.md#choose-a-read-route
[expiry]: ../example-spring-boot3/samples/cache-catalog/README.md#check-the-expiry-evidence

[upgrade]: ../experiments/upgrade/linkage
[consumers]: ../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer
[hierarchy]: ../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/CompactHierarchyCompatibilityTest.java
[cleanup]: ../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/ListenerCleanupCompatibilityTest.java
[scanner]: upgrade-guide.md#optional-scanner-migration
[retention]: ../scripts/ApiScannerRetention.java
[runtime]: ../toolkit-runtime/src/test/java/io/github/javaquasar/hazelcast/toolkit/hazelcast
[meters]: micrometer-compatibility.md#what-is-protected
[binding]: configuration-compatibility.md#reviewed-inventory
[java]: java-api-compatibility.md#0510-review
[direct]: java-api-compatibility.md#direct-published-comparison
[http]: ../gradle/http-contract/java/io/github/javaquasar/hazelcast/toolkit/http
[callers]: ../experiments/upgrade/callers
[manual]: upgrade-guide.md#manual-diagnostics-in-0540
[multi]: multi-cluster-decision.md#0350-experiment
[testkit]: ../toolkit-test/src/test/java/io/github/javaquasar/hazelcast/toolkit/test/HazelcastTestClusterTest.java
