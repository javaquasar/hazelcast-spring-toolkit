# Stage D: proposed 1.x contract review

**Submit for maintainer review; hold release.** This is the 0.70.0
development checkpoint, not a freeze, an internal 1.0.0 build or an
approval to sign. Use the [index](stable-contract.md) for individual
promises, owners, migration paths and tests. The earlier
[assessment](stage-d-assessment.md) records history, not evidence for
this revision.

## What changed since 0.55.0

The direct baseline is [published 0.55.0](../experiments/upgrade/direct-baseline.json)
at `e71e176c900306c886a207edc574fecf6f8a42bb`. The [milestone notes](unreleased.md)
are cumulative development history:

- 0.56–0.59 added unchanged binary upgrades, cold and retained rollback,
  separate unsigned and signed payload checks, reviewed main identity
  and verification after publication.
- 0.60–0.65 added direct API comparison, Compact evolution, member
  boundaries, independent uncached observations, failed configuration
  recovery and a single-run assessment.
- 0.66–0.70 distinguish relay continuity from extra sockets, connect API
  declarations to behavior, test client ownership, health selection
  and strict-reader configuration, and reject self-replacing removals.

No change to toolkit module production sources or module build files,
the configuration inventory or the historical API register was identified
in this range. Check `reviewPaths` in the candidate assessment; investigate
any new path. This scoped source comparison does not imply identical
binaries, unchanged build tools or availability from Central.

## Protection boundary

| Index | Proposed decision and owner | Challenge before acceptance |
|---|---|---|
| [J01–J04](stable-contract.md#java-inventory) | Core and scanner owners protect annotation use, scanner SPI and adapter. Retain both deprecated J04 types throughout 1.x. | Check old linkage and both registration paths. Discovery alone does not install serializers. |
| J05–J14, S01–S06 | Runtime owns factories, customizers, settings and map rules. J10/J14 are implementation details. | Omit, override and invalidate inputs. Direct named creation may reuse an instance; managed creation rejects a collision. Check the five historical Boot 2 gaps individually. |
| J15–J20, J24–J33, [S07–S12](stable-contract.md#spring-activation-and-ownership) | Spring owners protect J16/J18/J20 and line-specific J25/J28/J32 operations plus conditional activation and cleanup. Internal wiring remains checked for linkage. J30 is excluded. | Test absent classes, absent beans, canonical name vs coexistence, retained direct diagnostic calls on Boot 2/3, failed refresh and borrowed resources. An internal method is not a new extension point. |
| J21–J23, [O01–O05](stable-contract.md#operations) | Starter and metrics owners protect passive observations, route behavior and raw identities. J23 implementation is not a controller SPI. | Reject readiness 200 on strict lite-only, private fields, probing side effects, renamed meters at constant count and destruction of foreign meters. No exporter, cardinality or latency SLA. |
| J34, [D01–D06](stable-contract.md#application-data) | Test module owns fixture lifecycle; example and upgrade owners maintain the scenario boundaries. | Do not infer transactions, durable storage, automatic routing or freshness from successful examples. Require strict controls on update and deletion, tenant isolation, attribution of expiry and retained state. |

Review 34 Java groups covering ten modules, 102 types and 463 declared
members. The proposed operations span 54 types, with two retained, 43
internal and three experimental. Cross-references describe dependencies,
not promotion of their Java disposition. A missing declaration, test,
adverse case, owner or migration decision is a blocker. The direct
scanner validates type membership, not prose. The existing binary gate
continues to cover all dispositions.

Apply the [approved policy](support-policy.md#compatibility-and-migration-window)
to future stable releases. A compatible addition needs a minor. Changing
an omitted default is incompatible even if the descriptor is unchanged.
A major alone never permits removal. Require explicit review, published
notice with a **distinct working** replacement, an intervening published
minor carrying it and at least six calendar months. Neither a snapshot
nor deprecation starts that clock. The [eligibility check](../scripts/api_removal.py)
rejects identical identifiers but cannot establish equivalent behavior;
the module owner must demonstrate migration. See [policy](../scripts/api_policy_test.py)
and [removal](../scripts/api_removal_test.py) controls.

## Application decision

**Required before switching:** preserve the application binary, complete
resolved graph, configuration and a recovery source. The direct fixtures
need no new setting. Use Java 17 and keep each Boot line fixed. Legacy
2.7.18 checks native caching and client-owned JCache, Primary 3.5.7
checks single-member routing and a shared Hibernate manager, Primary
4.0.0 checks strict member health and member-owned JCache. Keep the
[conditional 5.6.0 exclusion](compatibility-matrix.md#hazelcast-version-policy)
only where applicable. Maven and rollback evidence is 5.7.0 only.

1. For each Boot line, follow the [direct rehearsal](upgrade-guide.md#direct-upgrade-and-cold-rollback).
   Require the same application and resource hashes across fresh JVMs,
   with loaded toolkit origins 0.55.0, candidate, then 0.55.0. Verify
   non-toolkit graph equality. Cold rollback starts empty; restore from
   a trusted source. Check 0.17.0 separately including Boot 2 logging.
2. Run the [migration drill](upgrade-guide.md#application-migration-drill).
   Require exact invalid-cache-mode rejection, complete cleanup and no
   remote mutation. For retained rollback require the original member
   identity, a new client per phase, two records, cumulative puts 2/3/3
   and a successful loss control reporting `missing-B` with C intact.
   Neither a crash nor a refill is restoration proof.
   Check rebuilt examples separately from unchanged application binaries.
3. On failure, isolate writers and preserve evidence. Restore the entire
   old graph and valid settings together. Verify the source, client
   origins and both cache views before traffic. An old Compact writer
   may discard an added label. Stop such writes before rollback. Migrate
   incompatible field types explicitly. Keep members homogeneous:
   [Community boundary](upgrade-guide.md#member-upgrade-boundary) evidence
   does not qualify mixed minors, Enterprise or uninterrupted failover.

**Conditional choices:** strict IMap consumers pay for a remote read,
including during rollback; reject any matching local rule and never
substitute stale or missing for an unavailable result. Tolerant consumers
may measure positive TTL against refill cost. A hot no-TTL reader may
remain stale after reconnect. The seven-second expiry control and
15-second reconnect observation are independent and neither is a
deadline. Application owners decide the trade-off. Keep multiple clients,
AOT and Native Image [experimental](support-policy.md#experimental-integrations).

## Evidence for this revision

Use the merged PR for `codex/stage-d-0.70.0` as the receipt: record
its head, main merge and equal Git tree IDs alongside run URLs and
attempts. Do not copy previous milestone passes into the decision.
The [workflow](../.github/workflows/hazelcast-compatibility.yml) emits
the following records for the immutable head. Match each manifest
**within** its lane; never substitute one for the other.

| Evidence | Accept only if |
|---|---|
| Integration Tests and Compatibility | Same PR head, successful automatic jobs, both Docker proofs, four tracing reports, 22 JMH smoke cases, relay controls, nine expiry replays, HTTP and meter checks. No unresolved failed attempt. |
| Snapshot: compatibility-policy, direct-api and configuration reports | 0.69.0-SNAPSHOT to 0.70.0-SNAPSHOT policy complete. Nine aligned Gradle cells on 5.5.0/5.6.0/5.7.0 and three Maven profiles. Match resolved graphs and staged digest. Zero unreviewed direct or historical findings. Metadata is relative to 0.17.0, not 0.55.0. |
| Snapshot: upgrade reports | Three historical, three direct and three retained paths. Check the identities, phase order and controls above, not just totals. |
| Unsigned 0.70.0: stage-d-assessment and final payload reports | Same head and verification run, distinct final manifest, ten module payloads, three rebuilt examples, both baselines, rollback modes, logging, schema and member controls. Require per-key reconnect outcomes and empty signature digest. |

Reproduce via [the verification procedure](plan-0.70.0.md#evidence-and-stop-conditions).
Changed module bytes, stale report identities or missing negative controls
mean **hold**. The [assessment](../scripts/stage_d_assessment.py) returns
`NO-GO for release` even on success. A green run qualifies review only.

## Maintainer decisions

- Is the proposed protection boundary acceptable for a future freeze?
- Are the exclusions, migration costs and remaining Near Cache limits acceptable?
- Should a separate internal 1.0.0 candidate PR be prepared?

A yes to preparation still requires fresh [candidate checks](plan-0.70.0.md#after-0700-only).
No signing, Stage D closure, publication or removal is authorized here.
