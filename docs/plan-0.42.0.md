# 0.42.0 plan: JMH baselines and tracing in GitHub Actions

**Status: merged in [PR #47](upgrade-guide.md#ci-confirmation-for-0420),
CI passed, not released.** The controlled JMH baseline remains open. Base:
[PR #46](upgrade-guide.md#ci-confirmation-for-0410), main
`36957340877167547ec12b5c8660712681c9abdf`.
[Roadmap](roadmap-to-1.0.md#0420--jmh-and-tracing-ci)
| [Traced lookup](../example-spring-boot3/samples/traced-reads/README.md)
| [Milestone rules](release-publishing.md#development-milestones)

## Outcome

A team adopting asynchronous book reads needs to know what it pays for
a worker handoff, for sampling and for recording a span. It also needs
evidence that a dependency upgrade did not change the result, lose the
request context or expose a book ID. Deliver a reproducible measurement
and three independent CI changes. A faster implementation is conditional
on evidence. The CI changes are not conditional on a speedup.

| Required change | Acceptance on one reviewed PR head |
|---|---|
| Enable tracing tests on all three Hazelcast lines | 10 named tests each on 5.5.0, 5.6.0 and 5.7.0 under the Boot 3 platform, including a real hit and miss per line. |
| Automate Integration Tests | One automatic `all-tests` run on each PR revision, with Docker proof. No routine manual dispatch. Preserve all manual choices. |
| Retain tracing evidence | A dedicated, downloadable report for each tracing run, including successful ones. An invalid or absent required report fails verification. |
| Establish JMH baselines | Separate local and loopback results with fork data, allocations, reproducible commands, correctness controls and a recorded optimization decision. |

Do not add a starter dependency, new property, default instrumentation,
public API, published module or release trigger. This is not a claim of
support for tracing on Boot 2, Boot 4, native images or arbitrary maps.

## Planning evidence

- The [0.41 cost check](../example-spring-boot3/samples/traced-reads/README.md#local-cost-check)
  used a completed future, counters and a counting exporter. Plain and
  disabled were the same wiring. Those numbers do not isolate allocation,
  asynchronous completion or network cost. The existing [performance
  notes](performance.md) concern Hibernate L2 and are not a lookup baseline.
- On the base revision, [Compatibility](../.github/workflows/hazelcast-compatibility.yml) ran
  the [Boot 3 test task](../toolkit-spring-boot3/build.gradle) on 5.7.0.
  Its nine staged JVM jobs intentionally reject OpenTelemetry. Their
  success does not establish enabled tracing on 5.5 or 5.6. The separate
  [Integration Tests](../.github/workflows/integration-tests.yml) currently
  required dispatch. Both workflows uploaded general test reports on failure.
- On the base revision, a temporary init script isolated each Boot 3
  build directory and checked the actual test JARs. With Java 17.0.12,
  Gradle 8.14, Boot dependency platform 3.5.7, JUnit Jupiter 5.12.2 and
  OpenTelemetry 1.49.0, the existing task passed offline without changing
  any source or forcing a dependency. Each run resolved exactly one
  Hazelcast JAR and produced XML and an HTML index.

| Resolved Hazelcast | Passed | Failed / errors / skipped | `liveBookLookup()` |
|---|---:|---|---|
| 5.5.0 | 10 | 0 / 0 / 0 | Passed |
| 5.6.0 | 10 | 0 / 0 / 0 | Passed |
| 5.7.0 | 10 | 0 / 0 / 0 | Passed |

This is local feasibility evidence, not a GitHub run or an expansion
of the published support matrix. An isolated Java 17 Gradle application
also compiled a trivial allocation control with JMH 1.37 and its
annotation processor. One fork with `-prof gc -rf json` produced
`ns/op` and `gc.alloc.rate.norm` in `B/op`. It did not benchmark toolkit
code. No performance or allocation improvement is claimed.

## GitHub Actions changes

### 1. Extend the tracing matrix

Start with a fixture that requests 5.5.0 while supplying 5.7.0. It must
fail even when all ten tests pass. In the Boot 3 build, compare the
requested version with the resolved `com.hazelcast:hazelcast` artifact
and the actual test classpath. Reject multiple versions, project
substitutions, an extra JAR or a different loaded class origin. In the
live case confirm that client and member use the selected JAR. Use
resolved artifacts for the OpenTelemetry version too. Do not copy
requested versions into the proof as if they were observations.

Keep the existing 5.7 baseline as the 5.7 tracing cell. Add two isolated
matrix jobs in Compatibility for 5.5.0 and 5.6.0, with `fail-fast: false`.
Use the repository wrapper, Java 17, one fresh checkout per version and
the existing `-PhazelcastVersion` input. Do not use
`-PconsumerHazelcastVersion`, the staged consumer exclusion for
`HazelcastObjectExtractionConfiguration`, or a new Spring application.
The [live case](../example-spring-boot3/samples/traced-reads/test/sample/tracing/DiagnosticCases.java)
runs a loopback member and client without Docker. Retain all ten
[case identities](plan-0.41.0.md#3-prove-behavior), including late
delivery, interruption, scope restoration and redaction.

Local reproduction from a clean checkout, preserving each report:

```bash
set -euo pipefail
out=$(mktemp -d)
for hz in 5.5.0 5.6.0 5.7.0; do
  ./gradlew :toolkit-spring-boot3:tracingTest "-PhazelcastVersion=$hz" --no-build-cache
  mkdir "$out/$hz"
  cp -R toolkit-spring-boot3/build/test-results/tracingTest "$out/$hz/xml"
  cp -R toolkit-spring-boot3/build/reports/tests/tracingTest "$out/$hz/html"
done
```

Count 30 distinct version/case pairs in Compatibility. The independent
5.7 run in Integration Tests is intentional redundancy, not ten more
pairs. Do not run `tracingTest` again inside a job that already executes
it through `test`. Keep the 264 ordinary JVM tests separate.

### 2. Run all-tests automatically

Add `pull_request` to Integration Tests for opened, synchronized and
reopened PRs. Do not add a path filter, push trigger, secondary dispatch
or `pull_request_target`. Every PR gets an integration check, including
workflow-only changes. Group automatic runs by PR, cancel superseded
revisions and keep manual runs independent. Do not count cancellation,
a skipped job or a pending fork approval as success.

Select the suite once and route with a quoted shell variable. Resolve
the checkout as `github.event.pull_request.head.sha || github.sha`;
check `git rev-parse HEAD` against it before running Gradle. Use the same
candidate SHA for Docker and tracing evidence. Record the workflow SHA
separately because the PR merge ref can differ. Keep `contents: read`,
disable persisted checkout credentials, use no signing or Central
credentials and retain the job timeout.

| Event / choice | Required behavior |
|---|---|
| PR with no dispatch inputs | Select `all-tests`, check Docker, run the full root test task with the existing TestKit clean and no build cache. |
| Manual `docker` (default) | Keep the current TestKit and Boot 3 subset. Require both proofs. |
| Manual `all-tests` or `release-confidence` | Keep the full test suite and both proofs. |
| Manual `published-consumer-smoke` | Retain version selection, Central checks and published examples only. Neither tracing nor container proof applies. |
| Unknown manual suite or wrong revision | Fail before running tests. Never fall back to published smoke. |

Keep Compatibility independent. Extend its PR paths for changes to
the new verifier and benchmark inputs, and the [release tooling
filters](../.github/workflows/release-tooling.yml) for integration and
compatibility workflow changes. Test the routing with absent inputs,
every choice and a deliberately wrong SHA. Do not assume a repository
branch protection rule was installed by a workflow change.

### 3. Publish dedicated tracing reports

Keep `verifyTracingResults` as a mandatory Gradle check. Use a shared
verifier modeled on [the Docker proof](../scripts/check_testkit_container.py)
for CI. Create a freshness marker before the suite and validate the
exact target directory, suite, ten unique passing method names, XML
counts and HTML index. Bind runtime metadata to the same invocation.
Reject stale files, missing or extra cases, duplicate reports, wrong
versions or SHA, disabled/no-source tasks and malformed XML. A successful
HTML upload alone must never satisfy the check.

- Use a separate artifact such as
  `tracing-<job>-hz-<version>-<head>-<run-id>-<attempt>`. Include a
  machine-readable summary, sanitized JUnit XML and the standalone
  Gradle HTML report with its assets. Record suite, observed dependencies,
  candidate and workflow SHAs, run ID, attempt, outcome and counts. Link
  the result in the job summary. Exclude binaries, raw payloads, local
  paths, credentials and baggage. Scan failure fixtures for synthetic
  markers; withhold unsafe files and fail rather than uploading them.
- Use `always()` after an attempted suite, including on failure. Preserve
  available safe diagnostics and a failure summary without concealing
  the original failure. Set `if-no-files-found: error` and never use
  `continue-on-error` for evidence. Avoid leaking unfiltered tracing
  output through existing failure archives or console dumps.
- Apply this to both extra Compatibility jobs, the 5.7 baseline and
  applicable Integration Tests runs. For a current candidate in
  [Release to Maven Central](../.github/workflows/release-central.yml),
  collect the default report immediately after testing, before the
  bundle's `clean`. Use the verified candidate SHA and workflow-owned
  verifier. Exclude historical candidates; do not change upload,
  signing, lock or tag behavior. Test this ordering with fixtures only.
- Extend [workflow tests](../scripts/test_release_workflow.py), including
  the existing Docker guard assertions, and add positive and negative
  report fixtures. A failed suite with partial output must remain red;
  a successful run must expose a downloadable report. A cancelled run
  with no upload cannot qualify a revision.

## JMH experiment

### Design

Use a standalone Gradle project under `experiments/lookup-jmh`, like
the [lock experiment](../experiments/fenced-lock/settings.gradle).
Use the repository wrapper, Java 17, JMH core and annotation processor
1.37. Include the actual [BookLookup.java](../example-spring-boot3/samples/traced-reads/java/sample/tracing/BookLookup.java)
as a source, not a copied implementation, its JUnit fixtures or a new
published module. Pin the measured platform and dependencies and record
the resolved graph. Keep JMH and the SDK out of starter POMs, module
metadata, ordinary test classpaths and staged consumers. Keep the
[existing counter](../example-spring-boot3/samples/traced-reads/test/sample/tracing/LookupCost.java)
as a sanity check, not as the JMH harness.

| Benchmark | Controlled variables | Question |
|---|---|---|
| Local lookup | Hit / miss, completed future / separate completer, four tracing modes | What does the application pay per lookup without network I/O? |
| Loopback lookup | Hit / miss, direct async read plus bounded wait / plain lookup / recording lookup | What does a caller observe on a real single-member cluster? |

Use one caller and one prestarted bounded worker. Compare plain
(disabled is the same wiring), SDK always-off sampling, recording
without export and recording with a synchronous non-retaining exporter.
Keep a fixed parent context and identical keys and results across modes.
For a separate completer, signal only after callback registration and
verify the callback thread outside the timed section. Keep this variant
separate from inline completion; its synchronization is part of the cost.

Use trial setup and teardown for executors, provider, client and member.
Return the result to JMH. No logging, counters, assertions or startup
inside the timed method. Before measuring, prove hit and miss results,
one read, expected traces and worker quiescence. Fail the trial on
unexpected rejection, timeout, retry, incorrect result or leaked resource.
Use an isolated 5.7.0 loopback cluster with an OS-assigned port, no Near
Cache, TTL or loader, phone-home disabled, a preseeded hit and a known
absent key. Wait for readiness before warmup. Do not subtract the two
tables or present a local handoff as cluster latency.

### Execution and decision

Provide a Gradle `run` task for JMH and a verifier for JSON outputs.
Use the [runner](../experiments/lookup-jmh/README.md) from the repository
root. Record the observed CPU, memory and load before the full run:

```bash
set -euo pipefail
out=$(mktemp -d)
python3 -B experiments/lookup-jmh/measure.py smoke "$out/smoke"
LOOKUP_CPU="$(lscpu | grep 'Model name')" LOOKUP_MEMORY="$(free -h | grep Mem)" \
  LOOKUP_LOAD="$(uptime)" python3 -B experiments/lookup-jmh/measure.py full "$out/full"
```

Set identical fork heap and GC settings in the harness (initial target
`-Xms512m -Xmx512m -XX:+UseG1GC`). Record the actual fork flags,
JDK vendor/version, CPU, OS, memory, load, commit, dependency versions,
fixture parameters, warmups, measurement periods and raw fork scores.
Require 16 local and six loopback parameter combinations. Verify unique
keys, five forks with eight measured iterations each, finite time and
normalized allocation results, units and operation counts. Reject
missing forks, failed controls and mixed revisions. Keep raw JSON and
a concise table with spread and uncertainty. Treat `gc.alloc.rate.norm`
as a process-level observation, not proof of allocation by one worker.
Profile allocation sites separately before attributing a change.

Run a short one-fork smoke with one warmup and one measurement on PRs
in Compatibility. Check discovery, controls, JSON and units, not timing
thresholds. Keep this mode distinct from the full verifier. Full results
come from a controlled host with no competing builds. Publish reviewed
tables and reproduction details in [performance notes](performance.md),
keeping Hibernate numbers separate. Never overwrite an earlier baseline
or accept smoke data as a full run.

Profile the dominant measured cost first. If a change is justified, use
a separate commit, alternate baseline and candidate runs on the same
host and repeat the comparison in a second session. Accept a change only
when the target improvement exceeds observed run-to-run variation in
both sessions, no other measured path materially regresses, and all
semantic checks still pass. Never remove the deadline, change the
executor policy, omit propagation or weaken redaction for a better score.
If the evidence is inconclusive, deliver the baselines and document why
no optimization was made. Do not change starter code to optimize a sample.

## Delivery and review

1. **Regression fixtures and reporting.** Reproduce the missing version
   guard and absent successful report first. Add verifier tests and
   the runtime check. Prove that a bad report blocks the owning job.
2. **CI routing.** Add the two tracing cells, automatic integration
   trigger and dedicated artifacts. Check PR and dispatch behavior,
   including a superseded head and historical exclusions. Keep existing
   checks and review the extra runner time.
3. **Performance.** Add the isolated harness, smoke and result validation.
   Run the full protocol, report limitations and record the optimization
   decision separately from the CI changes.
4. **Documentation and final verification.** At implementation time set
   `0.42.0-SNAPSHOT`, update [unreleased notes](unreleased.md), README,
   [compatibility matrix](compatibility-matrix.md), [observability](observability.md),
   [upgrade guide](upgrade-guide.md), roadmap and the sample instructions.
   Replace the manual PR step in [release publishing](release-publishing.md#development-milestones)
   and update the [monitor procedure](multi-agent-plan.md#github-monitor)
   and [contributor instructions](../AGENTS.md). Do not advertise
   automated coverage before the workflow change is verified.

Run the following checks on the assembled change. Use full history and
committed reviewed inputs for the historical registry check. Test workflow
routing and publication guards locally without creating external refs.

```bash
set -euo pipefail
python3 -B -m unittest discover -s scripts -p 'test_*.py' -v
node --test scripts/*.test.mjs
node scripts/historical-release.mjs check
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
python3 -B scripts/check_meter_tests.py
git diff --check
```

Preserve reports before cleaning. Repeat the [staged matrix procedure](plan-0.40.0.md#4-verification-and-stop-conditions)
with `0.42.0-SNAPSHOT` and fresh paths. Check the ten main JARs, 28
frozen inputs, API and metadata findings against [0.41 CI](upgrade-guide.md#ci-confirmation-for-0410).
Retain all nine ordinary JVM cells, Maven builds, logging, upgrade,
Docker, lock, HTTP and Boot 4 native checks. Require the automatic
integration run and Compatibility on the same reviewed head; inspect
each tracing artifact, including the independent 5.7 integration result.
Do not infer success from a total job count, stale proof or manual run
on another revision. No release, tag, upload or merge is part of planning.

## Delegation

Planning used two read-only agents on the same revision:
`gpt-6.3-astra` high for workflow and evidence review and `gpt-6.2-sol`
medium for measurement design. The coordinator ran the three version
probes and JMH tool check and selected the acceptance criteria. Token
usage is unknown.

Implementation used separate developers for the tracing verifier and
the Java benchmarks. Independent review covered release ordering, SHA
handling, artifact safety and measurement validity. Follow-up fixes
isolate uploads by invocation, preserve safe partial results and account
for the order of GC snapshots and resource shutdown. The coordinator
owns Gradle, workflow wiring, documentation and shared-checkout runs.
See the [multi-agent plan](multi-agent-plan.md).
Use one read-only monitor for the PR. Do not dispatch a second all-tests
run by default.
