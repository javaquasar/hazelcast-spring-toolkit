# Actuator Operations

This guide describes how to expose the toolkit's observability surfaces in a
service without turning debugging endpoints into a production API.

## Recommended Production Exposure

For production, start with passive health and metrics:

```properties
management.endpoints.web.exposure.include=health,metrics,info,prometheus
management.endpoint.health.show-details=when_authorized

hazelcast.toolkit.health.enabled=true
hazelcast.toolkit.metrics.enabled=true
```

Use this setup for readiness checks, dashboards, Prometheus scraping, and alerting.

The toolkit registers the health bean as:

```text
hazelcastToolkitHealthIndicator
```

Spring Boot Actuator normally exposes that bean as the health component:

```text
hazelcastToolkit
```

Example health-group setup for Kubernetes-style deployments:

```properties
management.endpoint.health.probes.enabled=true
management.endpoint.health.group.liveness.include=livenessState
management.endpoint.health.group.readiness.include=readinessState,hazelcastToolkit
```

With this setup:

- liveness stays focused on whether the process should be restarted
- readiness includes whether the toolkit-managed Hazelcast client is usable
- `hazelcastToolkit` reports `DOWN` when the client lifecycle is stopped, no
  cluster members are visible, or Hazelcast status inspection fails

## Passive toolkit diagnostics

Boot 2, 3 and 4 can expose an aggregate, GET-only view. This is separate
from the health component named `hazelcastToolkit` and does not require the
health indicator, Hibernate, JPA or a Near Cache probe. Registration and
HTTP exposure are both off by default. Keep access restricted to operators.

```properties
hazelcast.toolkit.actuator.toolkit-endpoint.enabled=true
management.endpoints.web.exposure.include=health,hazelcastToolkit
```

Example `GET /actuator/hazelcastToolkit` response:

```json
{
  "status": "UP",
  "mode": "client",
  "memberCount": 1,
  "dataMemberCount": 1,
  "liteMemberCount": 0,
  "routing": "SINGLE_MEMBER",
  "cacheProviders": ["JCACHE"],
  "listeners": {"map": 2, "topic": 0, "reliableTopic": 0},
  "compact": {"registrations": 2}
}
```

The response contains only aggregate fields. It omits instance, cluster,
bean, cache and type names, addresses, configuration, exception messages,
keys and values. The operation reads local membership and existing Spring
singletons. It does not initialize caches, create distributed objects,
read entries, write, evict or invoke the active probe.

- `status` uses the passive health snapshot, including
  `hazelcast.toolkit.health.require-data-member`. Disconnection reports
  `DOWN` and unavailable membership counts as `-1`, not stale totals.
  This is a diagnostic document, not a readiness HTTP status code.
- Routing and programmatic Compact registrations reflect the effective
  startup configuration. Member routing is `NOT_APPLICABLE`. An inaccessible
  client configuration gives `UNKNOWN`; an unavailable count is `-1`.
  Hazelcast 5.7 does not offer a public Compact count, so the isolated
  reflective lookup may be unavailable under strict module boundaries.
- `cacheProviders` reports at most three categories of initialized managers:
  `JCACHE`, `HAZELCAST_NATIVE`, `SPRING_OTHER`. Listener counts are
  registration IDs owned by the toolkit, not cluster-wide subscriptions
  or message delivery counts.

## Passive HTTP contract tests

The [0.26.0 checks](plan-0.26.0.md) exercise management routes over
loopback HTTP. They use the probe groups above, Boot's default status
mapping, no security filter and a healthy process. The toolkit does not
add itself to readiness automatically.

| Condition | GET /actuator/hazelcastToolkit | GET /actuator/health/readiness | GET /actuator/health/liveness |
|---|---|---|---|
| Running with a data member | 200 UP | 200 UP | 200 UP |
| Only lite members, default policy | 200 UP | 200 UP | 200 UP |
| Only lite members, strict policy | 200 DOWN | 503 DOWN | 200 UP |
| Disconnected client, missing client socket or unavailable membership | 200 DOWN | 503 DOWN | 200 UP |
| Client disconnect observed during a read, even if it reconnects before that read returns | 200 DOWN | 503 DOWN | 200 UP |
| Reconnected with a data member | 200 UP | 200 UP | 200 UP |

Use the readiness group, not the summary HTTP code, for traffic routing.
From 0.48.0-SNAPSHOT both views check the local client socket even
when the monitor missed the disconnect event. A null socket on a known
client means disconnected; an exception inspecting it is not by itself
proof of disconnection. A disconnect observed during membership inspection
invalidates the counts. A stopped lifecycle takes precedence. Recovery
requires a usable local connection and membership satisfying the configured
policy. Neither view sends a probe to a map.

From 0.53.0-SNAPSHOT, a reconnect during the socket or membership
lookup cannot make the interrupted observation valid again. All three
membership counts are -1. In visible client health details, `connected`
is false and the reason is `CLIENT_DISCONNECTED` unless the lifecycle
is stopped. This describes the observation, not necessarily the socket
at response time. A new read can succeed before the older one returns.
An extra connected event alone does not invalidate a read.

Summary and health are independent requests. The table describes each
request under the stated condition, not an atomic snapshot across
endpoints. A missed event with a still-visible socket cannot be detected
by this passive check. No extra lookup, retry or recovery delay is added.

The aggregate summary omits names. Visible health details can include
instance and cluster names and, if inspection throws, exception text.
Keep details restricted. With components visible but details hidden,
the direct component still returns status. When both are hidden by
`never` or anonymous `when_authorized`, the tested Boot versions return
404 for `/actuator/health/hazelcastToolkit` and
`/actuator/health/readiness/hazelcastToolkit`. This is not an access
control test for an application's authentication or proxy configuration.

Run from the root with Java 17 (Bash). The HTTP suites need neither
Docker nor an external cluster. Run before staging, since clean removes the
local development repository.

```bash
set -euo pipefail
python3 -B scripts/test_http_checks.py
./gradlew clean
./gradlew :toolkit-spring-boot{2,3,4}:httpTest --no-build-cache
python3 -B scripts/check_http_tests.py
```

The 105 passive cases use a borrowed Hazelcast double, the actual starter
adapters, servlet server and JSON serializer. They exclude JCache provider
creation. The 18 separate [manual diagnostics](#when-the-maps-route-is-missing)
cases start an isolated member and seed a map. Six of those cases run in
`httpWithoutJCacheTest`, a dependency of `httpTest`, with the JCache API
removed from the JVM classpath. Ordinary `test` and the staged consumer grid
cover different paths. The dedicated suites run under `check` and in
the 5.7 baseline; see the [workflow](../.github/workflows/hazelcast-compatibility.yml).

### 0.26.0 local review

Base `ba488ad`, Java 17, Hazelcast 5.7.0. All 78 HTTP cases ran without
skips: 14 summary and 12 health tests on each runtime. The server address
and ports were overridden in the environment to check that the fixture
still binds to loopback on a random port.

| Boot and Actuator | Spring MVC | Tomcat | Jackson Databind |
|---|---|---|---|
| 2.7.18 | 5.3.31 | 9.0.83 | 2.13.5 |
| 3.5.7 | 6.2.12 | 10.1.48 | 2.19.2 |
| 4.0.0 (including spring-boot-health) | 7.0.1 | 11.0.14 | 3.0.2 |

The initial fixture failed during JCache manager creation because a
test double is not a provider client. After isolating that provider,
the first 63 cases passed. Review added checks for a nonzero map
listener, missing providers, duplicate JSON keys, instance ownership
and a failed membership read. The expanded run passed on all three
lines. Simulating a failed build after cleanup returned its nonzero
exit code before the workflow could check the previous report.

The separate module and example run passed 468 tests with Docker, no
skips, including 87 cases checked by the Micrometer gate. Ten verified
artifact pairs against 0.17.0 showed no Java API findings and ten
nonblocking configuration findings. No HTTP helpers or new web/test
dependencies were found in the staged artifacts. This does not establish
HTTP equivalence to a published release.

All nine staged consumers passed without skips or retries: 13/21/12
tests on Boot 2/3/4 respectively for each Hazelcast version (5.7.0,
5.6.0 with the [existing exclusion](compatibility-matrix.md#hazelcast-version-policy),
5.5.0). Boot 4 JVM, AOT JVM, negative controls and image input checks
passed using the same stage. The manifest SHA-256 remained
`ffe4c288a9bb1a68ec9bc873430f5a8f3d270448e880e604b641c340e0183b71`.
Linux native execution and PR checks remain CI work.

### CI confirmation for 0.26.0

[PR #31](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/31)
merged as `9e629373b0b0eb92ccd29f85188cd5184f830fda`. All 20 PR checks
passed at head `f4af348592f11762ae7d9681cb86c3ad5cd8a554`.
The [compatibility run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52017288547)
passed both reports, the [baseline with HTTP and meter checks](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52017288547/job/160833183703)
and all nine consumers. The [Boot 4 native probe](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52017288547/job/160833684581)
compiled and ran twice. The separate [all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52017301969)
passed on the same head. No release was published. The
[upgrade rehearsal](plan-0.27.0.md) will check previously compiled consumers.

## Optional Active Probe

The near-cache actuator probe is useful when operations teams need an active
entity-level check:

```properties
management.endpoints.web.exposure.include=health,metrics,info,prometheus,hazelcastNearCache

hazelcast.toolkit.actuator.near-cache-check.enabled=true
hazelcast.toolkit.actuator.near-cache-check.entity-class=com.mycompany.entity.User
hazelcast.toolkit.actuator.near-cache-check.entity-id=42
```

The endpoint is:

```text
GET /actuator/hazelcastNearCache
```

It performs real JPA loads and one targeted `Cache.evict(entityClass, id)` call.
Secure it and avoid polling it in tight loops.

## Manual Diagnostics

The `/hz-toolkit` controller is a manual debugging surface, separate from Spring
Boot Actuator:

```properties
hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true
```

Expose it only in trusted environments or protect it with application security
rules.

Diagnostic endpoints:

```text
GET /hz-toolkit/hz/objects
GET /hz-toolkit/hz/maps
GET /hz-toolkit/hz/map/near-stats/{mapName}
GET /hz-toolkit/hz/jcache/near-stats/{cacheName}
```

### When the maps route is missing

The starter registers these routes on one controller. Even the IMap
listing requires a `javax.cache.CacheManager` bean as well as a
`HazelcastInstance`. A Spring `org.springframework.cache.CacheManager`
alone does not satisfy the JCache parameter. Changing Actuator exposure
does not enable these routes.

From 0.54.0-SNAPSHOT, all three starters skip the controller if either
bean is absent. With ordinary auto-configuration, an excluded JCache
configuration and no manager now give a running service with a 404
instead of the earlier Boot 2/3 startup failures. See the
[manual import guidance](upgrade-guide.md#manual-diagnostics-in-0540).
Enabling combined Near Cache metrics separately still requires a
manager when the JCache API is present.

For comparison, these are **pre-fix** results with diagnostics enabled
for `GET /hz-toolkit/hz/maps` on local 0.53.0-SNAPSHOT JARs, Java 17 and
Hazelcast 5.7.0. Each servlet application used a supplied member and a
test map. The successful responses included that map's name.

| JCache setup | Boot 2.7.18 | Boot 3.5.7 | Boot 4.0.0 |
|---|---|---|---|
| API absent | 404 | 404 | 404 |
| API present, toolkit JCache auto-configuration excluded, no JCache manager bean | Startup fails | Startup fails | 404 |
| API present, auto-configuration excluded, application supplies the manager | 200 | 200 | 200 |
| Toolkit creates the manager | 200 | 200 | 200 |

If startup fails with `NoSuchBeanDefinitionException` for
`javax.cache.CacheManager`, check whether the application excludes
`HazelcastJCacheAutoConfiguration`. If JCache is intentionally absent,
leave manual diagnostics disabled. If the route is needed, verify that
the intended JCache manager is available before enabling it.
These are local observations, not results from the passive Actuator
suite or a guarantee about application security filters.

## Which Surface To Use?

| Surface | Endpoint | Purpose | Production posture |
|---|---|---|---|
| Health | `/actuator/health` | Passive readiness of the Hazelcast client | Recommended |
| Micrometer | `/actuator/metrics`, `/actuator/prometheus` | Continuous dashboards and alerts | Recommended |
| Near-cache probe | `/actuator/hazelcastNearCache` | Active entity-level near-cache/L2 verification | Opt-in and secured |
| Diagnostics | `/hz-toolkit/...` | Manual cache/map inspection while debugging | Trusted or secured only |

## Minimal Services-Style Setup

```properties
management.endpoints.web.exposure.include=health,metrics,info,prometheus,hazelcastNearCache
management.endpoint.health.show-details=when_authorized

hazelcast.toolkit.health.enabled=true
hazelcast.toolkit.metrics.enabled=true
hazelcast.toolkit.actuator.near-cache-check.enabled=true
hazelcast.toolkit.actuator.near-cache-check.entity-class=com.starfish.service.common.module.transactional.game.model.GameSystem
hazelcast.toolkit.actuator.near-cache-check.entity-id=1
```

Enable diagnostics temporarily when investigating cache state:

```properties
hazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true
```

## Troubleshooting Health

If `hazelcastToolkit` is missing from `/actuator/health`, check:

- `spring-boot-actuator` is on the classpath
- `hazelcast.toolkit.health.enabled=true`
- a `HazelcastInstance` bean exists
- the relevant health group includes `hazelcastToolkit`

If `hazelcastToolkit` is `DOWN`, inspect the details:

| Detail | Meaning |
|---|---|
| `lifecycleRunning=false` | The Hazelcast client lifecycle is stopped. |
| `memberCount=0` | The client is running but cannot see a cluster member. |
| `reason=NO_DATA_MEMBERS` | Strict readiness is enabled and all visible members are lite members. Check data-member availability. |
| `reason=MEMBERSHIP_UNAVAILABLE` | The membership view could not be read. Counts are reported as `-1`. |
| `reason=CLIENT_DISCONNECTED` | A disconnect event invalidated the previous membership view. Check connectivity and reconnect settings. |
| `clusterState` | Hazelcast cluster state as seen by the client. |
| `error` | The health indicator could not inspect Hazelcast status. |

Treat `memberCount=0` as a readiness problem. The service process may be alive,
but it is not ready to use Hazelcast-backed caches safely.
