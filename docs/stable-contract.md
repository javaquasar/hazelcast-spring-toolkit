# Proposed 1.x contract

**For review, not frozen.** This index covers the ten published modules.
It does not grant support to every public declaration. The [support policy](support-policy.md)
and [tested matrix](compatibility-matrix.md#hazelcast-version-policy)
apply unless a row is narrower. A module owner reviews the promise with
an independent API reviewer; starter owners review their own Boot line.
No change to an existing contract check follows from this classification.

## Java inventory

The key is permanent. Owner is the artifact suffix after
`hazelcast-toolkit-`. Names are exact binary names relative to
`io.github.javaquasar.hazelcast.toolkit.`; dollar signs identify nested
types. Each selector covers all declared public and protected members
in the direct report's `modules[artifact].declarations[type]` including
constructors, overloads, enum and record members. The proposed guarantee
is the stated operation, not implementation details or subclassing.
Only identified SPIs are offered for implementation. Synthetic and bridge
members remain linkage checks, not independent source APIs.

- **proposed:** preserve the stated consumer use. No migration for an
  unchanged call unless specified.
- **retained:** deprecated since 0.9.0 with `forRemoval=false` for all
  of 1.x. No removal notice or clock starts here.
- **internal:** exposed implementation or framework wiring; avoid new
  direct use. Existing callers remain in compatibility review.
- **experimental:** tested recipe only. No promotion or general support.
  An unresolved disposition blocks review rather than defaulting to internal.

| ID | Owner | Disposition | Binary selectors | Operation and boundary | Evidence | Migration |
|---|---|---|---|---|---|---|
| J01 | core | proposed | `annotation.HzCompact`, `annotation.HzCompact$NoopCompactSerializer`, `annotation.HzIMapListener`, `annotation.HzReliableTopicListener`, `annotation.HzTopicListener` | Declare Compact and map/topic listeners. Noop is the annotation sentinel, not a serializer to install. | [CompactHierarchyCompatibilityTest][hierarchy], [ListenerCleanupCompatibilityTest][cleanup], [TopicEventCompatibilityTest][consumers] | Keep annotations; supply real serializers explicitly. |
| J02 | scan-api | proposed | `scan.api.ClassScanner` | Implement findAnnotated and findSubTypes; discovery is not registration. | [CompactHierarchyCompatibilityTest.FixtureScanner][hierarchy] | Keep SPI implementations. |
| J03 | scan-reflections | proposed | `scan.reflections.ReflectionsClassScanner` | Construct the Reflections adapter. | [ScannerExample.verify][scanner] | Register discovered types separately. |
| J04 | scan-reflections | retained | `scan.reflections.compat.CompactClassesScanner`, `scan.reflections.compat.CompactScanResult` | Link old scan and scanCompactSchemas callers and results. | [ScannerCaller][callers], [retention check][retention] | Optional [migration][scanner]; no removal in 1.x. |
| J05 | runtime | proposed | `hazelcast.HazelcastClientConfigCustomizer`, `hazelcast.HazelcastClientFactory` | Construct a client or configuration; implement the client customizer. | [HazelcastCompatibilityTest][consumers] runningClientAndDiagnosticsReflectEffectiveRouting | Keep existing overloads and explicit overrides. |
| J06 | runtime | proposed | `hazelcast.HazelcastClientNameBuilder`, `hazelcast.HazelcastInstanceModeResolver` | Build client names and resolve instance modes. | [HazelcastClientNameSettingsTest][runtime], [ClientSelectionCompatibilityTest][consumers] | Retain existing input precedence. |
| J07 | runtime | proposed | `hazelcast.HazelcastMemberConfigCustomizer`, `hazelcast.HazelcastMemberFactory` | Create member or config, customize and use withMaps. | [HazelcastMemberFactoryTest][runtime] memberMapSettingsAreAvailableBeforeTheFirstCustomizer | Use withMaps for explicit map settings. |
| J08 | runtime | proposed | `hazelcast.compact.CompactClientConfigSupport`, `hazelcast.compact.CompactClientConfigSupport$SerializerResolver` | Register Compact types and supply a serializer resolver. | [CompactClientConfigSupportTest][runtime], [CompactHierarchyCompatibilityTest][consumers] | Do not conflate reflection with serializer registration. |
| J09 | runtime | proposed | `hazelcast.config.ClientRetryProperties`, `hazelcast.config.HazelcastClientNameSettings`, `hazelcast.config.HazelcastClientProperties`, `hazelcast.config.HazelcastClientProperties$Network` | Read and configure client inputs, naming, retry and network. | [ClientDefaultsCompatibilityTest][consumers], [HazelcastClientNameSettingsTest][runtime] | Keep omission distinct from override. |
| J10 | runtime | internal | `hazelcast.config.HazelcastConnectionSettingsResolver`, `hazelcast.config.HazelcastHibernateInstanceConfigurer` | Resolve effective settings and integrate Hibernate across adapters. | [ClientSelectionCompatibilityTest][consumers], [L2 startup][meters] | Use bound properties and supported adapters. |
| J11 | runtime | proposed | `hazelcast.config.HzToolkitProperties`, `hazelcast.config.HzToolkitProperties$Actuator`, `hazelcast.config.HzToolkitProperties$Actuator$NearCacheCheck`, `hazelcast.config.HzToolkitProperties$Actuator$ToolkitEndpoint`, `hazelcast.config.HzToolkitProperties$Client`, `hazelcast.config.HzToolkitProperties$Compact`, `hazelcast.config.HzToolkitProperties$Health`, `hazelcast.config.HzToolkitProperties$Hibernate`, `hazelcast.config.HzToolkitProperties$Hibernate$L2`, `hazelcast.config.HzToolkitProperties$Hibernate$L2$RegionFactoryType` | Configure diagnostics, client, Compact, health and Hibernate options. | [Shared binding tests][binding] | Use typed properties; opt in explicitly. |
| J12 | runtime | proposed | `hazelcast.config.HzToolkitProperties$Instance`, `hazelcast.config.HzToolkitProperties$Instance$Mode`, `hazelcast.config.HzToolkitProperties$Member`, `hazelcast.config.HzToolkitProperties$Member$Join`, `hazelcast.config.HzToolkitProperties$Member$Network`, `hazelcast.config.HzToolkitProperties$Metrics`, `hazelcast.config.HzToolkitProperties$Metrics$DiagnosticEndpoint`, `hazelcast.config.HzToolkitProperties$Network`, `hazelcast.config.HzToolkitProperties$SpringCache`, `hazelcast.config.HzToolkitProperties$SpringCache$Mode` | Select instance, member networking, metrics and cache mode. | [Shared binding tests][binding] | Retain legacy fallback; select modes explicitly. |
| J13 | runtime | proposed | `hazelcast.config.MemberMapProperties`, `hazelcast.config.MemberMapProperties$Eviction`, `hazelcast.config.NearCacheProperties`, `hazelcast.config.NearCacheProperties$Eviction`, `hazelcast.config.NearCacheProperties$MapSettings` | Configure map rules and eviction. | [MemberMapCompatibilityTest][consumers], [NearCacheCompatibilityTest][consumers] | Distinguish member settings from client Near Cache. |
| J14 | runtime | internal | `hazelcast.internal.ClientRetryConfigurer`, `hazelcast.internal.HazelcastConnectionValidator`, `hazelcast.internal.MemberMapSettings`, `hazelcast.internal.NearCacheConfigurer` | Adapter implementation, not a consumer SPI. | [Member map guidance][java], [ClientSelectionCompatibilityTest][consumers] | Use MemberMapProperties, withMaps and public customizers. |
| J15 | spring-common | internal | `spring.actuator.HazelcastHealthSnapshot`, `spring.actuator.HazelcastHealthSnapshot$Monitor` | Build passive membership observations. | [HealthHttpTest][http] | Consume readiness, not monitor internals. |
| J16 | spring-common | proposed | `spring.actuator.HazelcastToolkitDiagnostics` | Read toolkit diagnostics directly. | [HazelcastCompatibilityTest][consumers] diagnosticsDoNotHideRoutingLinkageErrors | Keep caller-owned instances. |
| J17 | spring-common | internal | `spring.actuator.NearCacheProbe`, `spring.actuator.NearCacheProbe$EntityIdTypeResolver`, `spring.actuator.NearCacheProbe$L2CacheEvictor`, `spring.actuator.NearCacheProbe$NewContextLoader` | Adapt probe actions to a persistence context. | [DiagnosticHttpTest][http], [direct comparison][direct] | Use configured endpoints, not injected probe internals. |
| J18 | spring-common | proposed | `spring.cache.HazelcastJCacheManagerFactory` | Create a JCache manager bound to the supplied instance. | [HazelcastCompatibilityTest][consumers] conflictingModesStillBindToCallerOwnedInstancesOnIndependentClusters | Keep provider and instance explicit. |
| J19 | spring-common | internal | `spring.compact.SpringCompactSerializerResolver`, `spring.config.MemberMapConfiguration` | Bridge Spring serialization and map configuration. | [CompactHierarchyCompatibilityTest][consumers], [MemberMapCompatibilityTest][consumers] | Use J08 and J13. |
| J20 | spring-common | proposed | `spring.listener.HzListenersAutoRegistrar` | Register and remove owned listeners. | [HazelcastCompatibilityTest][consumers] registrarRemovesOnlyItsOwnTopicListener | Retain foreign registrations. |
| J21 | metrics-spring | proposed | `metrics.spring.HazelcastIMapNearCacheMetricsBinder`, `metrics.spring.HazelcastNearCacheMetricsBinder` | Construct IMap-only binders (3/4 arguments) or combined binders (2/4/5). | [LegacyTwo, LegacyFour, TaggedCombined, IMapThree, TaggedIMap][callers] | Untagged overloads stay; use a valid alias for tagged forms, never null. |
| J22 | metrics-spring | proposed | `metrics.spring.HibernateL2MetricsBinder` | Bind Hibernate L2 metrics. | [HibernateMetricsTestSupport][meters] | Keep optional prerequisites. |
| J23 | metrics-spring | internal | `metrics.spring.HzToolkitMetricsController` | Controller implementation, not a subclassing API. | [DiagnosticHttpTest][http] | Prefer starter discovery; distinguish route and bean. |
| J24 | spring-boot2 | internal | `springboot2.actuator.HazelcastNearCacheEndpoint`, `springboot2.actuator.HazelcastToolkitEndpoint` | Adapters for Near Cache and summary endpoints. | [SummaryHttpTest][http], [direct comparison][direct] | Use documented routes. |
| J25 | spring-boot2 | proposed | `springboot2.actuator.HazelcastToolkitHealthIndicator` | Construct the health indicator with default or explicit data-member policy. | [HealthHttpTest][http], [direct comparison][direct] | Preserve both constructor choices. |
| J26 | spring-boot2 | internal | `springboot2.config.HazelcastActuatorAutoConfiguration`, `springboot2.config.HazelcastHealthAutoConfiguration`, `springboot2.config.HazelcastHibernateL2AutoConfiguration`, `springboot2.config.HazelcastJCacheAutoConfiguration`, `springboot2.config.HazelcastNativeSpringCacheAutoConfiguration`, `springboot2.config.HazelcastToolkitAutoConfiguration`, `springboot2.config.HazelcastToolkitEndpointAutoConfiguration` | Automatic Spring wiring, not a subclassing SPI. Preserve compatibility for direct diagnostic factory calls. | Boot2AutoConfigurationConditionTest [diagnosticFactoryRetainsDirectCallWithoutRegisteringTwice][manual] | Prefer discovery; explicit imports are not equivalent. |
| J27 | spring-boot3 | internal | `springboot3.actuator.HazelcastNearCacheEndpoint`, `springboot3.actuator.HazelcastToolkitEndpoint` | Adapters for Near Cache and summary endpoints. | [SummaryHttpTest][http], [direct comparison][direct] | Use documented routes. |
| J28 | spring-boot3 | proposed | `springboot3.actuator.HazelcastToolkitHealthIndicator` | Construct the health indicator with default or explicit data-member policy. | [HealthHttpTest][http], [direct comparison][direct] | Preserve both constructor choices. |
| J29 | spring-boot3 | internal | `springboot3.config.HazelcastActuatorAutoConfiguration`, `springboot3.config.HazelcastHealthAutoConfiguration`, `springboot3.config.HazelcastHibernateL2AutoConfiguration`, `springboot3.config.HazelcastJCacheAutoConfiguration`, `springboot3.config.HazelcastNativeSpringCacheAutoConfiguration`, `springboot3.config.HazelcastToolkitAutoConfiguration`, `springboot3.config.HazelcastToolkitEndpointAutoConfiguration` | Automatic Spring wiring, not a subclassing SPI. Preserve compatibility for direct diagnostic factory calls. | Boot3AutoConfigurationConditionTest [diagnosticFactoryRetainsDirectCallWithoutRegisteringTwice][manual] | Prefer discovery; explicit imports are not equivalent. |
| J30 | spring-boot3 | experimental | `springboot3.multiclient.HazelcastClientRegistry`, `springboot3.multiclient.MultiClientBindings`, `springboot3.multiclient.MultiClientBindings$Binding` | Use the Boot 3 paired-client recipe only. | [Two-client experiment][multi] | Do not assume automatic routing or failover. |
| J31 | spring-boot4 | internal | `springboot4.actuator.HazelcastNearCacheEndpoint`, `springboot4.actuator.HazelcastToolkitEndpoint` | Adapters for Near Cache and summary endpoints. | [SummaryHttpTest][http], [direct comparison][direct] | Use documented routes. |
| J32 | spring-boot4 | proposed | `springboot4.actuator.HazelcastToolkitHealthIndicator` | Construct the health indicator with default or explicit data-member policy. | [HealthHttpTest][http], [direct comparison][direct] | Preserve both constructor choices. |
| J33 | spring-boot4 | internal | `springboot4.config.HazelcastActuatorAutoConfiguration`, `springboot4.config.HazelcastDiagnosticsAutoConfiguration`, `springboot4.config.HazelcastHealthAutoConfiguration`, `springboot4.config.HazelcastHibernateL2AutoConfiguration`, `springboot4.config.HazelcastJCacheAutoConfiguration`, `springboot4.config.HazelcastNativeSpringCacheAutoConfiguration`, `springboot4.config.HazelcastToolkitAutoConfiguration`, `springboot4.config.HazelcastToolkitEndpointAutoConfiguration` | Automatic Spring wiring, not a subclassing SPI. | Boot4AutoConfigurationConditionTest [conditions][binding] | Prefer discovery; explicit imports are not equivalent. |
| J34 | test | proposed | `test.HazelcastTestCluster` | Use isolated embedded or container clusters, registerProperties and close. | [HazelcastTestClusterTest][testkit] embeddedClustersAreIsolatedAndCloseIndependently | Test scope only; no production cluster management. |

### Review procedure

Run the [Java checks](plan-0.67.0.md#challenge-and-verify) on verified
candidate artifacts. The [direct report][direct] compares against 0.55.0
and reconciles exact module/type pairs, not a hard-coded count. Retrieve
each member's JVM descriptor there. Review changes against the independent
[0.17.0 register](../gradle/api-review.json) and the [overload fixtures](../scripts/api_fixtures.py).
A binary pass does not prove source selection or effective behavior.
Keep this table and the named probes under review; counts cannot validate
the prose. Mark a missing test as a gap, never as a successful run.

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
