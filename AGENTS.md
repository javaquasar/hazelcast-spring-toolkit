# Hazelcast Toolkit contributor instructions

Read the relevant item in [the roadmap](docs/roadmap-to-1.0.md) and check
the current branch, diff and resolved dependencies before making assumptions
about versions. Preserve unrelated work and published release notes.
Use English for repository documentation.

## Roadmap approval

- Discuss any direction not already approved by the maintainer before
  assigning it to a version, creating a milestone branch or plan, or
  starting implementation. This also applies to material scope changes.
  An audit, a candidate list, an agent recommendation, "continue" or a
  request to plan the next version is not approval of a new direction.
- Until explicit approval, keep proposals unnumbered and separate from
  the delivery order. Present the consumer problem, evidence, alternatives,
  costs, compatibility risks and acceptance criteria. Ask which scope
  and priorities to adopt. Keep rejected or deferred items out of delivery.
- Record the approved scope and decision in the roadmap before scheduling
  it. Group related small fixes with an approved outcome instead of making
  a milestone for each finding. Tests and fixes within an agreed scope
  may proceed normally. Roadmap approval does not authorize publication.

## Hybrid release strategy

- Default to [main and release tags](docs/release-publishing.md#hybrid-release-strategy).
  Use short-lived feature branches, not a permanent branch per version.
  Finalize the version and notes in a reviewed PR to `main`. On explicit
  release approval use `vX.Y.Z` at that verified main commit, or dispatch
  from that same main revision with `historical_version` blank, never both.
  Pushing a `v*` tag starts a real upload. Never put a `v*` tag on a snapshot.
- Reserve `milestone/X` and `release/X` for explicitly requested historical
  preparation. Only open `maintenance/X.Y` from a published tag for an
  agreed support line needing backports. Never repurpose a frozen candidate.
- Follow the [milestone workflow](docs/release-publishing.md#development-milestones).
  Start each milestone on a separate branch from current `main`. Use
  `<target>-SNAPSHOT` in `gradle.properties` and update the
  [unreleased notes](docs/unreleased.md) in English.
- Test the modules and the three examples against locally staged artifacts.
  Review the PR and check CI before merging. In the
  [release registry](docs/release-registry.md), record the final main SHA
  after normal publication or the source merge SHA and reviewed notes for
  a deferred standalone version. Do not register every development PR. A merge
  is not a release; Central credentials are not a development prerequisite.
- Keep tag creation, GitHub Releases and Maven Central publication separate
  from milestone work. Require explicit authorization for release actions.
  Combine unpublished milestones in one release when appropriate. Never
  infer availability from a version, tag, workflow upload or release notes.
- For historical versions follow the [historical procedure](docs/release-publishing.md#historical-releases).
  Review the registry, versioned notes and a read-only preview on `main`.
  Require explicit approval to create `milestone/X` and `release/X`; never
  move or delete them. Preparing refs is not approval to publish. Never
  push `v*` or run an older workflow from a historical branch to prepare it.
- Release from `main` with `historical_version` only after a separate
  request. Check the Portal for pending deployments and all Central
  files before upload (18 through 0.16.x, 20 from 0.17.0, including
  `hazelcast-toolkit-test`). Verify the pinned candidate SHA, not today's main,
  for the GitHub Release. Record publication only after consumer checks.
  Treat `central-upload/X` as a durable lock, not publication evidence.
  Never clear it automatically or retry an ambiguous upload.
- For release tooling PRs, run `node --test scripts/*.test.mjs` and
  `node scripts/historical-release.mjs check` with full history and the
  reviewed inputs committed. Test ref creation only against a local fixture.

## Planning and delegation

Keep small, tightly coupled tasks local. For independent work across modules,
use the [multi-agent plan](docs/multi-agent-plan.md). The coordinator owns
the critical path, shared contracts, build files and final verification.
Delegate up to two independent questions or disjoint changes at a time.
Workers must not spawn agents, stage, commit, publish or revert others' work.

Use the following assignments when model selection is authorized and available.
Otherwise inherit the parent model and record the actual choice when known.

| Responsibility | Preferred model | Effort |
|---|---|---|
| Coordinator | Parent or `gpt-6.3-astra` | medium |
| Repository search and failure grouping | `gpt-6-luna` | low |
| GitHub Monitor (read-only PR checks and release status) | `gpt-6.2-sol` | low |
| Analysis, implementation, test design and routine review | `gpt-6.2-sol` | medium |
| Independent review of concurrency, public API and release changes | `gpt-6.3-astra` | high |

Give each worker the revision, question, allowed files, expected behavior,
test command and stopping condition. Prefer a fresh short context. Assign
one writer per file. Ask for paths, evidence, remaining risks and test status.
Aim for 150 words for search, 300 for analysis and 400 for review. Reference
reports instead of repeating logs. Never include local signing material or
credentials. Reuse results only while relevant sources and inputs match.

For GitHub work, give one monitor the repository, PR or run ID and expected
commit. Report changes only, with a URL and the first actionable failure.
Keep merge, rerun and release decisions with the coordinator. Follow the
[monitoring procedure](docs/multi-agent-plan.md#github-monitor).
Check automatic Integration Tests (`all-tests`) and Compatibility on
the same PR head. Do not dispatch a duplicate run. Inspect three tracing
reports in Compatibility, the separate integration report, Docker proof
and JMH smoke. A superseded or cancelled head is not evidence.

## Testing and review

- Start with a regression case. Check the observed failure against the
  expected behavior, then run focused tests and affected module suites.
- One coordinator runs Gradle in a shared checkout. Use the wrapper with
  Java 17. Isolate integration tests by cluster name and port. Report skipped,
  blocked and failing cases separately. A dry run only verifies task selection.
- Have an independent reviewer inspect high-risk changes against acceptance
  criteria and look for missing tests. Resolve disagreements with a focused
  experiment. Recheck the combined diff and run `git diff --check`.
- Follow the [release checklist](docs/release-confidence-checklist.md) for
  release tasks. Do not tag or publish without explicit authorization.

For pilot comparisons, count coordinator and worker tokens together, include
elapsed time and missed cases, and record unknown usage as unknown. Compare
equivalent tasks on the same inputs before claiming savings. Avoid further
delegation when the remaining task is cheaper to verify locally.
