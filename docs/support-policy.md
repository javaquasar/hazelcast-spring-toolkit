# Support and migration policy

**Approved in full by the maintainer during Stage C.** See the
[roadmap decision](roadmap-to-1.0.md#approved-compatibility-policy).
This decision is not a removal notice or a freeze of the current
development API. Evidence: main
`55c80c5f0a4ffb9c9bb4c6ace83f13c3ab3e65a6` after
[PR #59](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/59).
After [PR #60](plan-0.55.0.md#merge-and-ci), the maintainer accepted
the [Stage C results](roadmap-to-1.0.md#stage-c-exit-assessment).
This did not authorize a 1.0 contract freeze or publication.

In Stage D the maintainer separately [approved the 1.x contract](roadmap-to-1.0.md#approved-1x-contract-and-internal-candidate).
Use the [contract index](stable-contract.md) for its exact scope.
Candidate preparation does not establish artifact availability.

An application owner needs to know whether a tested dependency combination
is a supported upgrade target, which behavior can change and how much
time there is to migrate. The following decisions are independent.

## JVM support

**Legacy: Boot 2.** Maintain regression
coverage and compatibility fixes, without promising new features or a
backport branch.

**Primary: Boot 3 and Boot 4.** Target both JVM lines for new work.
Keep regression checks on all three lines, including Legacy.
No retirement date, upstream support guarantee or SLA is implied.

The [matrix](compatibility-matrix.md#hazelcast-version-policy) covers
Java 17 with Boot 2.7.18, 3.5.7 and 4.0.0. Gradle tests same-version
Hazelcast clients and members on 5.5.0, 5.6.0 and 5.7.0. Maven tests
5.7.0 only. Only with `hazelcast-spring:5.6.0` does the documented
exclusion apply; it disables automatic object export. This does not
qualify other patches or mixed client and server versions.

**Trade-off.** Giving Boot 4 equal priority to Boot 3 means reviewing
feature parity and documenting
exceptions on both modern lines, not just running the existing grid.

**Acceptance.** A consumer can distinguish the exact tested combinations,
the conditional exclusion, unverified combinations and maintenance
expectations without inferring support from a major version number.

## Deprecated scanner

**Decision.** Retain `CompactClassesScanner` and `CompactScanResult`
through the entire 1.x line. Consider removal only in a later major
release after explicit approval and the migration window below. Do not
change `forRemoval=false` or announce a removal date now.

**Trade-off.** Open-ended deprecation left consumers uncertain. Retention
requires maintaining both paths. Removing them breaks old callers:
[discovery and registration](upgrade-guide.md#optional-scanner-migration)
are not interchangeable.

**Acceptance.** Preserve linkage for old callers. The
[scanner example](../experiments/upgrade/scanner/java/upgrade/scanner/ScannerExample.java)
must distinguish reflective classes from explicit serializers and verify
both registrations. A future removal decision needs a migration example,
published notice and an assessment of affected consumers.

## Experimental integrations

**Decision.** Keep [two clients](multi-cluster-decision.md#0350-experiment)
and [AOT and Native Image recipes](aot-native-decision.md#0420-evidence-and-0430-scope)
experimental. Passing CI for two application-owned clients on Boot 3
does not qualify failover. A Boot 4 native catalog does not qualify every
starter. Keep existing regression checks and Java API review in force.

**Limits.** Promoting any recipe needs a separate decision and an
owner for version-specific metadata, lifecycle and
failure behavior, and repeatable evidence for the selected platform.

**Acceptance.** Each recipe names its tested stack, unsupported use cases
and conditions for reconsideration. Neither is listed as a stable default.

## Compatibility and migration window

**SemVer.** For the future stable contract, use patch releases for
compatible fixes, minor releases for compatible additions and deprecations,
and major releases for incompatible changes. Identify protected Java
entry points, settings and defaults, bean selection, HTTP fields and
meter names and tags explicitly. A public modifier alone is insufficient.

For planned removals, require both a full intervening published minor
release with a working replacement and at least six calendar months after public
notice. Count from the first published version containing the notice
and replacement, not a snapshot, merge or tag. If these conditions are
not met, retain the API. Adopting this policy does not start a clock.

**Trade-off.** A release-count-only rule is simpler but can
give consumers very little time when releases are close together.
The combined rule may delay removal across a major boundary.

**Acceptance.** A release review rejects a removal without a dated
notice, usable replacement and elapsed window. Keep the existing
[Java review](java-api-compatibility.md#reviewing-changes) blocking;
do not waive reported breaks by labelling an API experimental.
Require explicit review of behavioral changes even when signatures
match, as illustrated by [manual diagnostics](upgrade-guide.md#manual-diagnostics-in-0540).
Distinguish [IDE metadata](configuration-compatibility.md#reviewed-inventory)
from runtime behavior. Test a compatible addition, a changed default
and a premature removal when verifying these rules.

## Verification boundaries

The [0.55.0 checks](plan-0.55.0.md#local-verification) verify the
reviewed snapshot, not every possible runtime behavior. Maintainers
decide which promises are protected, review the actual changes and
document migrations. The [stable-version fixtures](../scripts/api_policy_test.py)
and [removal histories](../scripts/api_removal_test.py) rehearse those
rules without reclassifying 0.x releases. A real notice, dated proof of
publication and explicit removal approval still require human review.

## Decision examples

These are hypothetical reviews under this policy, not classifications
of past releases. The [Java review](../scripts/api_review.py) checks
reported incompatibilities and reviewed changes. The
[metadata comparison](../scripts/metadata_compare.py) detects differences
in definitions. Neither determines the publication window.

| Consumer change | Decision | Evidence needed |
|---|---|---|
| Add a separately named, opt-in metric without changing existing meters | Compatible minor addition | Existing names, tags and readings remain intact; no new mandatory dependency or default exposure. |
| Change a documented setting from opt-in to enabled by default | Incompatible even if the Java descriptor is unchanged | Compare an application omitting the key before and after the change. A metadata edit alone does not establish the runtime default. |
| Keep a public factory callable but stop registering its bean on explicit import | Review Spring behavior separately from Java linkage | If explicit import is protected, preserve it or treat its loss as incompatible. Otherwise document the [manual migration](upgrade-guide.md#manual-diagnostics-in-0540). Do not apply a future guarantee retroactively. |
| Use Hazelcast 5.6.0 without Hazelcast Spring | No object-extraction exclusion | Check the resolved classpath. Only the [affected Spring artifact](compatibility-matrix.md#hazelcast-version-policy) calls for the exclusion. Consumers needing automatic object export should prefer the default combination. |
| Remove the old scanner because it has been deprecated since 0.9.0 | Reject | Deprecation alone is not a dated removal notice. Verify the [legacy split and both registrations](../experiments/upgrade/scanner/java/upgrade/scanner/ScannerExample.java) as well as the publication history. |

### Reading the migration window

Suppose a stable minor release publishes both a notice and a usable
replacement on 15 January:

- On 15 July, only patches and snapshots have followed: **retain**.
- On 15 June, a later minor has shipped with the replacement: **retain**.
- On 15 July, that later minor has shipped: **eligible for review only**
  at a subsequent major boundary. Never remove the scanners in 1.x.

The notice release and the removal release do not count as the intervening
minor. If the replacement ships after the notice, the first publication
that includes both is the starting point. Verify publication using the
[release registry](release-registry.md) and dated release evidence,
not the number of development milestones merged into main.

### Can the scanner notice date be recovered?

Not from the current repository evidence. The [0.9.0 notes](releases/v0.9.0.md)
announce deprecation, retain both legacy types and recommend a replacement.
They do not announce removal. The registry starts at 0.12.1 and its
[validator](../scripts/historical-release.mjs) checks version, SHA and
status, not a publication date or the contents of a notice.

The scanner has **no established removal clock**.
Do not infer one from `@Deprecated(since = "0.9.0")`, a commit timestamp
or a later published minor. A review would need a public removal notice
identifying both types and the replacement, plus evidence of when that
release and an intervening minor became available. Without that evidence,
retain both types.
