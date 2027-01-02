# 0.69.0 plan: operational and data guarantees

**Stage D, implemented.** Requires [Java scope](plan-0.67.0.md) and
[activation and ownership](plan-0.68.0.md). Apply the
[common checks](roadmap-to-1.0.md#common-checks-for-the-four-plans).

## Consumer question

Will an upgrade change a readiness decision, break a dashboard or let
an application mistake an unavailable or stale value for a fresh result?
A working endpoint, matching meter count or passing serialization
round trip alone does not establish those guarantees.

## Work and ownership

Extend the proposed contract index with the same IDs and evidence rules.
For each behavior record activation, exact result, adverse result and
limits. The coordinator reconciles settings, route and data assumptions.

| Review | Required evidence | Negative control or limit |
|---|---|---|
| Passive health and HTTP | Link [HTTP fixtures](../gradle/http-contract) for status, fields, redaction, optional routes and interrupted membership. Distinguish readiness from data freshness. | An HTTP 200 on the strict lite-only failure path, a leaked field or a probe creating distributed objects must fail. |
| Metrics | Link [meter identities](micrometer-compatibility.md#what-is-protected), tag pairs, types, readings and removal ownership. | Swap a name or tag without changing the count. Reject replacement of an application-owned meter. |
| Cache routes | Distinguish native Spring Cache, JCache and direct IMap. Record tenant isolation, update, eviction, deletion, timeout, absence and offline outcomes. | Reject a cached fallback on a strict read and a cross-tenant hit. Never infer JCache behavior from the IMap sample. |
| Near Cache | Link [0.66.0 evidence](plan-0.66.0.md#merge-and-ci) and [independent reconnect](upgrade-guide.md#independent-reconnect-control). Keep local TTL opt-in and measured from insertion. | Replay the extra socket and lost-reader controls. A stale hit without TTL is possible, not required. Neither the 7-second expiry exercise nor the 15-second observation is an application deadline. |
| Serialized data | Trace [Compact evolution](upgrade-guide.md#compact-evolution), cold restart and retained rollback through the tested serializers and managers. | Require incompatible type rejection and show unknown-field loss after an old replacement write. No arbitrary schema, persistence or rolling-upgrade guarantee. |

One worker reviews operator-facing behavior, another reviews data paths.
Use existing XML, comparator fixtures and consumer exercises. Add the
smallest missing regression test before asserting a new piece of evidence.
Do not promote experimental Native Image or multiple-client recipes.

## Verification and exit

Run focused negative controls first:

```bash
python3 -B scripts/test_http_checks.py
python3 -B scripts/test_meter_checks.py
python3 -B scripts/test_expiry_trace.py
python3 -B -m unittest discover -s experiments/upgrade -p 'test_retained*.py'
./gradlew :toolkit-spring-boot{2,3,4}:httpTest -PhazelcastVersion=5.7.0 --no-build-cache
python3 -B scripts/check_http_tests.py
```

Then run the [meter suites](micrometer-compatibility.md#run-locally),
the [expiry procedure](plan-0.66.0.md#verification) using this milestone's
snapshot, and the upgrade checks on a single staged manifest. Collect
per-key results and the unchanged member identity on retained rollback.
Report missing or skipped cases separately from observed stale values.

**Exit:** each row states what an operator or application may rely on,
what was merely observed, and how to migrate. Stop on false readiness,
silent fallback, lost tenant isolation, unreviewed output changes or
unexplained rollback failures. Send the reviewed index and remaining
decision questions to [0.70.0](plan-0.70.0.md).

## Implementation

The [operations review](stable-contract.md#operations) maps O01–O05
to S09–S12 and the Java inventory. Required checks compare HTTP status
and fields as well as registry identity, type, readings and ownership.
[Data cases](stable-contract.md#application-data) D01–D06 use the
native and JCache scenarios, bounded reader, independent outage
and expiry traces, schema checks and retained loss injection. A cached
observation can remain stale. Missing evidence or a stale strict result
still blocks acceptance. Review the nine snapshot traces and the three
unsigned rehearsal examples separately; do not aggregate their samples.
StrictReadFreshnessTest now challenges exact as well as wildcard Near
Cache rules added by a late customizer to the supposedly uncached reader.

## Merge and CI

[PR #71](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/71)
merged as `761fc30008bd45e41b3c2b3978305b4f156e71c6` with the same tree as
`fb5a7cf74436605cde4f9fc5a4838ee6482bddcf`. Attempt 1 passed
[Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53336804814)
and [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53336804805).
The monitor verified both Docker reports, four tracing reports, 22 JMH
cases, expiry controls and nine replays, policy, direct API review and
the separate unsigned rehearsal. This is snapshot evidence only.
