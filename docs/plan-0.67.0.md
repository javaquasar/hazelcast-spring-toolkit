# 0.67.0 plan: Java entry points for the 1.x review

**Stage D, implemented.** Follows [0.66.0](plan-0.66.0.md#merge-and-ci).
Apply the [shared checks](roadmap-to-1.0.md#common-checks-for-the-four-plans).
This is an inventory for review, not a declaration that all public Java
types are supported.

## Consumer question

Which types can an application import, implement or subclass without
depending on starter internals? A zero-difference comparison against
0.55.0 cannot answer this. The [earlier assessment](stage-d-assessment.md#inventory-since-0550)
counted 102 types, not 102 promises. Recompute the candidate inventory;
do not encode that count as a target.

## Work and ownership

The coordinator creates one English `docs/stable-contract.md` during
implementation. Mark it **proposed**. Keep the existing findings and
register authoritative for comparisons. Do not copy entire reports or
create a parallel scanner.

1. Reconcile the [publication mapping](../build.gradle) with the staged
   JARs. Cover core, scan API, scan Reflections, runtime, Spring common,
   metrics Spring, the three Boot starters and test support. Account for
   each public type and applicable protected extension point, even when
   absent from a diff. Group declarations only when the exact members,
   scope and exceptions can still be recovered. Explain synthetic members.
2. Use stable IDs across milestones. Each row gives the owning module
   and reviewer role, symbol or selector, intended consumer operation,
   applicable versions, proposed disposition, evidence link and named
   case, migration or reason none is needed, exclusions and open issues.
   Separate proposed guarantees, retained deprecated API, implementation
   detail, experimental recipes and unresolved rows. Exclusion is never
   a waiver of an existing compatibility check.
3. One worker reconciles the [historical register](../gradle/api-review.json)
   with the [direct comparison](java-api-compatibility.md#direct-published-comparison).
   A second checks overload selection, scanner linkage and external callers.
   Distinguish annotation use, SPI implementation and direct construction
   from the Spring behavior deferred to [0.68.0](plan-0.68.0.md).
4. Retain `CompactClassesScanner` and `CompactScanResult` throughout
   1.x with `forRemoval=false`. Link the [scanner migration](upgrade-guide.md#optional-scanner-migration)
   and the [removal policy](support-policy.md#compatibility-and-migration-window).
   No removal notice, replacement deadline or migration clock starts here.

## Challenge and verify

Start with a review copy missing one unchanged exported type. Both Java
diffs may still pass; reconciliation must flag the missing disposition.
Then use the existing scanner-removal and overload fixtures. A type
available only from a sibling JAR or a changed constructor selection
must not pass on the strength of an unchanged method name.

Run the [Java comparison procedure](java-api-compatibility.md#run-locally)
in a clean Java 17 snapshot checkout. With its staged manifest and
`digest` still present, also run:

```bash
./gradlew directApiReview "-PexpectedManifestDigest=$digest" -PapiPython=python3
python3 -B -m unittest discover -s scripts -p 'test_direct_api.py'
python3 -B scripts/api_policy_test.py
python3 -B scripts/api_removal_test.py
```

**Exit:** a reviewer can trace every module and disposition to source
and evidence, distinguish binary from source compatibility and identify
the migration for each reviewed difference. Report counts by module and
disposition. Stop on orphaned declarations, missing owners, unreviewed
differences or broken old callers. No implicit decision on unresolved API.

## Implementation

[The index](stable-contract.md#java-inventory) maps 102 candidate types
and 463 public or protected declarations to 34 rows: 54 proposed types,
two retained, 43 internal and three experimental. Counts by module
(proposed / retained / internal / experimental):

| Module | Counts |
|---|---|
| core | 5 / 0 / 0 / 0 |
| metrics-spring | 3 / 0 / 1 / 0 |
| runtime | 37 / 0 / 6 / 0 |
| scan-api | 1 / 0 / 0 / 0 |
| scan-reflections | 1 / 2 / 0 / 0 |
| spring-boot2 | 1 / 0 / 9 / 0 |
| spring-boot3 | 1 / 0 / 9 / 3 |
| spring-boot4 | 1 / 0 / 10 / 0 |
| spring-common | 3 / 0 / 8 / 0 |
| test | 1 / 0 / 0 / 0 |

The direct comparison found no differences from 0.55.0. All 79 historical
findings against 0.17.0 remain reviewed. The historical report format,
register and policy inventory hashes are unchanged. The check compares
exact type identities; reviewers must still challenge the prose and the
scope of each operation. Spring behavior is reviewed separately.

## Merge and CI

[PR #69](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/69)
merged as `24c32fbe1d749a737fe0e3d4506865b40f419ef2` with the same tree as
`15d19a2ca3c6a440f47ffe487dfcb7277bbb17a6`. Attempt 1 passed
[Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53331952988)
and [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53331953002).
The monitor verified both Docker reports, four tracing reports, 22 JMH
cases, expiry controls and nine replays, policy, direct API review and
the separate unsigned rehearsal. This is snapshot evidence only.
