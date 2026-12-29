# Multi-Agent Plan for Hazelcast Toolkit

This is a proposed workflow for the [roadmap through 1.0](roadmap-to-1.0.md).
It covers planning, technical analysis, test design, failure investigation
and review. It does not configure agents or run jobs automatically.

The pilot will test whether a small, focused team can find more missed risks
and reduce total token use compared with one agent doing the same work.
Count all agents, including the coordinator. Track elapsed time separately.

## 1. Choose the smallest useful team

| Work | Initial approach | When to expand |
|---|---|---|
| Documentation, a single property or a known failing assertion | Coordinator alone | A second module has an independent compatibility concern |
| Planning a feature across starters | Coordinator plus one test designer | Add an analyst if framework behavior needs a separate experiment |
| Investigating a regression | Coordinator reproduces it, one analyst traces a separate path | Add a reviewer for unresolved lifecycle or compatibility risk |
| Changing an API, dependency baseline or release workflow | Coordinator plus analyst and test designer | Use a fresh reviewer after the candidate diff is ready |
| Repeating a deterministic check | Run Gradle, Git or a script directly | Delegate only when the results need interpretation |

Use delegation when requested or enabled by the applicable project
instructions. Start with at most two concurrent workers during the pilot.
Each worker receives one question and one deliverable. The coordinator keeps
the blocking work, owns integration and decides when the evidence is sufficient.
Workers return open questions to the coordinator instead of spawning more agents.

## 2. Model selection

The model IDs below were available when this plan was written. Recheck the
available models and supported reasoning efforts before a pilot. These are
proposed assignments for runs where explicit model selection is authorized.
Otherwise inherit the parent model and record the actual selection. When a
model is unavailable, combine roles or use an available equivalent and mark
the change in the comparison.

| Role | Proposed model | Reasoning effort | Assignment and output |
|---|---|---|---|
| Coordinator and planner | Parent model, preferably `gpt-6.3-astra` | medium | Define scope, choose risks, order changes and make the release recommendation |
| Repository scout | `gpt-6-luna` | low | Locate owners, tests, configuration keys and workflow tasks. Return up to five evidence pointers |
| Dependency and behavior analyst | `gpt-6.2-sol` | medium | Trace one runtime path or dependency graph and return a reproducible finding |
| Test designer | `gpt-6.2-sol` | medium | Design a failing-first case, boundaries and regression checks with expected outcomes |
| Test implementer | `gpt-6.2-sol` | medium | Write focused tests in assigned files and report the failure before and result after the fix |
| Failure triage | `gpt-6-luna` | low | Group test failures by first meaningful cause and identify the smallest rerun |
| GitHub Monitor | `gpt-6.2-sol` | low | Watch one PR or release run and report changes, failures and the final outcome |
| Independent reviewer | `gpt-6.3-astra` | high | Examine high-risk API, concurrency, topology or publication changes and give evidence for each finding |

Roles describe possible assignments. A typical run uses only one or two of
them. Use the same analyst for a related follow-up if it saves re-reading.
For routine diff review use `gpt-6.2-sol` at medium effort. Reserve the high
effort reviewer for specific unresolved risks. Escalate a small-model result
only when there is conflicting evidence, an unexplained failure or a public
contract decision. Send the remaining question and evidence, not the full
conversation. Changing model cost alone does not demonstrate token savings.

### GitHub Monitor

Use one read-only worker for an active GitHub task. Start with low reasoning
effort because the normal work is comparing structured status fields. Use
medium effort for a separate diagnostic task only if a failure is ambiguous.

1. Supply the repository, PR number or run ID, expected head SHA and target
   version. Reuse this worker between PR and release phases. Reject stale
   results for a different revision or attempt. For PRs, watch automatic
   Integration Tests (`all-tests`) and Compatibility. Do not dispatch a
   duplicate. Compare the candidate SHA in each report with the PR head;
   the workflow SHA can be a synthetic merge. Report missing Docker proof,
   missing tracing artifacts (three Compatibility, one Integration Tests)
   or a missing 22-case JMH smoke. Include run URLs and elapsed job times.
2. Read status, conclusion, failed step and URL. Prefer a blocking status
   check or a 60-second polling interval with backoff during long jobs.
   Avoid duplicate polling by the coordinator. Read only the failing step
   when needed. Omit secrets, raw logs and unchanged status reports.
3. Return up to 100 words on a state change. Distinguish pending approval,
   failed, cancelled, skipped and successful checks. Stop on failure, a
   required decision, completion or the agreed timeout.
4. For a release, verify the tag and GitHub Release against the approved
   [release SHA](release-publishing.md#hybrid-release-strategy): the final
   main commit by default, the frozen `release/X.Y.Z` candidate for a
   historical release (not the workflow head or the original snapshot),
   or the approved patch commit for a supported maintenance line.
   Report Central upload and public artifact availability separately. Leave
   pushes, merges, approvals, retries and publication to the coordinator.

## 3. Plan from evidence

1. **Coordinator.** Record the base commit, relevant local changes, user
   outcome, exclusions, public behavior to preserve and one measurable
   acceptance criterion. Choose the smallest command that can reproduce the
   problem. For a planning task, choose a question that can be answered from
   code or a dependency report.
2. **Analysis.** Assign independent questions. For example, an analyst can
   trace the Boot 4 runtime while a test designer inspects which beans the
   consumer must exercise. Give them different file sets and an explicit
   stopping condition. Keep both read-only until implementation is in scope.
3. **Synthesis.** Link every risk to an observed fact, an assumption or an
   unknown. Resolve disagreements with a narrow experiment. Split the work
   into changes that can be tested and reverted separately. Identify the
   owner, dependencies, expected test result and rollback for each change.
4. **Implementation.** Assign one writer per file. The coordinator owns
   shared build files and contracts unless ownership is explicitly transferred.
   A test implementer may work in parallel on a disjoint test file once the
   behavior is agreed. Recheck the combined diff before verification.
5. **Verification.** Run the smallest failing test first, then affected
   modules, then the required release checks. Record the exact revision and
   commands. Label blocked, skipped, failed and passed cases separately.
6. **Independent review.** Give the reviewer the acceptance criteria, diff
   and test evidence. Ask for the strongest counterexample and missing test.
   Validate each finding before changing code. The coordinator reports the
   final result, remaining risks and any unsupported configurations.

### Assignment template

Use a short packet such as the following. Replace identifiers with the
current revision and actual file paths. Omit history unrelated to the task.

```text
Roadmap item    R2, steady-state metric reads
Base            <commit>, plus <relevant local diff if any>
Question        Which reads enumerate distributed objects after bindTo?
Read scope      HazelcastNearCacheMetricsBinder.java and its test
Write scope     none
Evidence        method names, call count formula, one regression test idea
Stop            once the path and its callers are established
Return          up to 200 words, distinguish measured and inferred counts
```

### Handoff template

```text
Finding         <one falsifiable statement>
Evidence        <path and symbol, command or report location>
Verification    <expected versus actual, status and revision>
Risk            <affected user scenario or remaining unknown>
Next decision   <one action, or none>
Changed files   <paths, or none>
```

## 4. Testing strategy

Select cases by the behavior that changes. Run all supported combinations
for an affected public contract before expanding a support claim. For early
feedback, cover each risk with the smallest meaningful set of cases.

| Risk | Focused evidence | Integration or consumer evidence |
|---|---|---|
| R1 release coverage | Compare Gradle task graph with the workflow | A failing shared-module test blocks a dry run before publication |
| R2 metric lifecycle | Counting proxies, destroy/recreate and two registries | Scrape 100 and 1,000 maps, compare calls and cleanup |
| R3 readiness | Empty, unknown, lite-only and mixed membership | Data member joins and leaves a live lite member |
| R4 and B2 configuration | Binding, precedence, customizers, missing providers | Same inputs and bean assertions on Boot 2, 3 and 4 |
| B1 Boot 4 | Inspect resolved versions and actual test classpath | Start a staged consumer and assert cache, health and Hibernate behavior |
| Near Cache and reconnect | Configuration mapping and timeout bounds | Two-client invalidation, outage, recovery and shutdown |
| Compact and topics | Type collisions, injection and listener cleanup | Cross-process round trip and reconnect delivery |
| C1 compatibility | Compare API signatures and resolved dependencies | Same toolkit JAR checksum for every targeted runtime |
| C2 and C3 prototypes | Ownership and reflection inventory | Two isolated clusters or a launched native executable |

For each integration test, name the prerequisite, observable result, timeout
and cleanup. Give parallel runs unique cluster names, dynamic ports, isolated
database resources and separate build outputs. Serialize tests sharing a
workspace or fixed resource. One agent runs Gradle for a shared checkout.
Other agents consume its reports. Avoid concurrent clean tasks.

### Useful focused commands

Run these from the repository root using the platform's Gradle wrapper.
Choose only the commands relevant to the question.

```bash
./gradlew test --dry-run
./gradlew :toolkit-metrics-spring:test --tests '*HazelcastNearCacheMetricsBinderTest'
./gradlew :toolkit-spring-common:test --tests '*HazelcastJCacheManagerFactoryTest'
./gradlew :toolkit-spring-boot4:dependencyInsight --configuration testRuntimeClasspath --dependency org.springframework.boot:spring-boot
node --test scripts/*.test.mjs
```

The dry run verifies task selection only. Inspect the XML in each module's
`build/test-results/test` for actual execution. Use the
[release checklist](release-confidence-checklist.md) for final verification.

### Failure triage

Group failures by test name, exception and first relevant application frame.
Collect one representative stack excerpt per group. Separate missing Docker,
dependency resolution and port collisions from behavioral failures. Re-run
the smallest reproducer once under controlled conditions. Record both results
if they disagree. Investigate intermittent failures before marking the case
resolved. A repeat with identical input and no new hypothesis ends the loop.

## 5. Control token use

Pilot limits are starting estimates. Record overruns and adjust them from
measurements. Never omit a failing case or truncate material evidence to fit
a summary. Store details in an existing test report or a local scratch file.

| Item | Initial target | What to do when exceeded |
|---|---|---|
| Task packet | 250 words | Replace background with paths, symbols and a revision |
| Scout or triage reply | 150 words | Group duplicates and link the report |
| Analyst or test designer reply | 300 words | Provide the highest-impact cases and pointers to the rest |
| Review reply | 400 words | Order by severity and reference exact evidence |
| Follow-up | One focused round per open question | Run a discriminating check or record the unresolved risk |

- Start with `rg`, a focused diff and relevant test names. Read just the
  owning methods and their callers. Share one dependency report per revision.
- Pass the assignment alone when isolated context is supported. Avoid
  forwarding full chat history, long build logs or complete source trees.
- Reuse evidence only when the revision, local diff, runtime versions and
  relevant test inputs still match. Invalidate affected results after edits.
- Keep credentials, signing files, local Gradle properties and private
  application data out of prompts and reports. Use synthetic fixtures.
- Stop delegating when the next question is quicker to answer locally, when
  work overlaps, or when the estimated remaining token budget is exhausted.
  Complete required checks locally and report any budget overrun.

## 6. Pilot and measurement

Run three paired trials on the same initial revision. Use R1 for a small
task, R2 for a lifecycle problem and B1 for cross-module analysis. For each
trial compare a single coordinator with the smallest suggested team. Give
both runs the same brief, tools, time limit and acceptance rubric. Use fresh
contexts, equivalent cache conditions and isolated copies of the same inputs.
Alternate the run order. Withhold the first solution from the second run.

| Trial | Parallel assignment | Evidence scored by the coordinator |
|---|---|---|
| R1 | Scout lists omitted suites while coordinator checks workflow ordering | Exact missing tasks, reproducible graph and a failure-path check |
| R2 | Analyst traces meter reads, test designer covers destroy/recreate | Call-count assertion, race coverage and preserved tags |
| B1 | Analyst checks dependencies, test designer specifies a consumer | Actual runtime version, stub detection and bean activation assertions |

Use one row per run in the pilot report. Include revision, model and effort
per role, elapsed time, input and output tokens, cache accounting, tool calls,
duplicate reads, validated findings, false positives, missed criteria and
test outcomes. Score findings against executable evidence or an independent
review of both anonymized results. Count duplicate findings once.

Compute total tokens by summing input and output tokens across every agent
and the coordinator, counting each token once under the provider's usage
convention. Avoid double-counting cached inputs or reasoning tokens already
included in totals. If usage is unavailable, report it as unknown. Word
counts and tool calls are useful diagnostics but cannot establish token savings.

```text
token savings (%) = 100 * (single-agent total - team total) / single-agent total
```

Use the formula only for measured, nonzero baselines. Compare quality first.
Reject a workflow that misses a critical case or loses required coverage.
The initial target is at least 15% lower total token use at equal or better
quality for a given task type. Repeat promising trials before adopting a
default. If a team costs more but finds a serious issue, document that tradeoff
and reserve it for similar risks. Keep simple tasks local when delegation
adds overhead. Revisit model assignments after changing models or tool access.
