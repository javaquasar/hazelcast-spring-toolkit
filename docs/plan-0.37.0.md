# 0.37.0 plan: fenced locks for Spring applications

**Status: [default experiment merged in PR #42](upgrade-guide.md#ci-confirmation-for-0370), not released.** Base:
[PR #41](upgrade-guide.md#ci-confirmation-for-0360), main
`84887cdbd253664ccc61df1d53ba2e4a89113530`.
[Roadmap](roadmap-to-1.0.md#0370--fenced-locks-for-spring-applications)
| [Compatibility matrix](compatibility-matrix.md)

## User outcome

A Spring job runner should be able to attempt exclusive work for a
bounded acquisition interval and pass its fencing token to the store
that commits the result. A paused runner can resume after its CP session
has expired. The contract must protect the newer result even if the
old runner still executes Java code.

There are two possible outcomes for this milestone:

1. **Default: verified limits and an unpublished experiment.** Deliver
   repeatable Community refusal tests, a synchronous callback prototype,
   deterministic failure tests, a conditional-write example and an
   upgrade-guide decision recording exactly what remains unproven.
   No public API, starter changes or new published artifacts.
2. **Conditional: propose a narrowly scoped public API for review.**
   Require authorized Enterprise testing, reliable CP eligibility checks,
   the live proofs below and an explicit compatibility decision first.
   A successful experiment is not by itself a support policy change.
   If a gate is missing, keep the first outcome and record the blocker.

## What we verified during planning

The existing Spring registration code handles listeners, not method
interception. There is no toolkit CP adapter or method-level locking
contract to extend. The current matrix excludes Enterprise. Hazelcast
moved CP out of Community in [5.5](https://docs.hazelcast.com/hazelcast/5.5/release-notes/community).
See also the [5.6](https://docs.hazelcast.com/hazelcast/5.6/data-structures/fencedlock)
and [5.7](https://docs.hazelcast.com/hazelcast/5.7/data-structures/fencedlock)
lock documentation.

A Java 17 probe compiled once against `com.hazelcast:hazelcast:5.7.0`
ran unchanged in three fresh JVMs. Each started one loopback member
with CP member count zero, an ephemeral port and discovery disabled,
then connected a matching Java client. Both endpoints returned a CP
subsystem object. Neither reached acquisition:

| Resolved Community JAR | Member `getLock("job")` | Client `getLock("job")` |
|---|---|---|
| 5.5.0 | `UnsupportedOperationException` | `UnsupportedOperationException` |
| 5.6.0 | `UnsupportedOperationException` | `UnsupportedOperationException` |
| 5.7.0 | `UnsupportedOperationException` | `UnsupportedOperationException` |

All three JARs expose both `tryLockAndGetFence` overloads and
`INVALID_FENCE == 0L`. The classes being present does not prove that the
implementation is usable. Neither a Community client pointed at another
cluster nor the existing Community Docker proof qualifies a CP path.
The probe did not exercise a live lock, unsafe mode or session expiry.

## Candidate contract

Begin in a standalone `experiments/fenced-lock` build, outside the
published project graph. Use a plain Spring bean with one explicitly
qualified, borrowed `HazelcastInstance` and a fixed set of eligible
names. No lookup or network operation at bean creation. The provisional
`HazelcastFencedLockTemplate` has one synchronous operation:

```java
<T> T execute(String name, Duration acquireTimeout, LongFunction<T> action)
```

- Reject null arguments, blank names, names outside the fixed allowlist
  and explicit group selectors (`@`) before contacting Hazelcast. Use
  only the default group. Do not generate a lock per request or tenant.
- Zero means a single immediate attempt. Positive durations must convert
  exactly to whole milliseconds in a signed `long`. Reject negatives,
  fractional milliseconds and overflow. Use the zero-argument or timed
  `tryLockAndGetFence` accordingly. This bounds the requested wait for
  contention, not RPC latency, job runtime or session lifetime.
- Preserve lookup and acquisition exceptions. Map `INVALID_FENCE` to a
  distinct `LockNotAcquiredException`, not a promise that a timer expired.
  Never call the action or unlock on refusal or uncertain acquisition.
  Reject unexpected negative tokens. Never retry a failed operation.
- On a positive token, run the action once on the acquiring thread and
  return its value, including null. Reject entry with an already set
  interrupt flag. Check it again after acquisition and before the action;
  preserve it and release an acquired hold if cancellation is observed.
  Neither overload declares `InterruptedException`. Do not advertise
  interruptible acquisition or automatic cancellation of running work.
- Release exactly once in a finally path using the same proxy and thread.
  Never use `isLocked()` as proof of ownership. Propagate a release-only
  error, including `LockOwnershipLostException`. If the action also
  failed, preserve its exception or error and suppress the distinct
  release failure. Never retry unlock, destroy the lock, force a session
  closed or shut down the borrowed instance.
- Exclude nested use, direct manipulation of the same lock and shared
  use with another locking adapter. Reject same-thread recursive template
  calls before acquisition and clear the guard on every exit. A reentrant
  hold can reuse a fence; see the [Java contract](https://docs.hazelcast.org/docs/5.5.0/javadoc/com/hazelcast/cp/lock/FencedLock.html).
- No `@HzLock`, AOP, SpEL, reactive or asynchronous completion, automatic
  transaction ordering, lease renewal, cross-cluster failover or fallback
  to `IMap` or local locks. Deferred work is outside the protected call.

### The store enforces fencing

Use one pre-existing row per protected resource, a non-null high-water
mark initialized to zero and one final write per acquisition:

```sql
UPDATE job_result
   SET payload = :result, last_fence = :fence
 WHERE job_id = :job AND last_fence < :fence;
```

Only one affected row means success. Zero rows must not be reported as
success. Do not split comparison and mutation. Test equal and older
tokens, and retain the high-water mark across runner restarts. Every
writer must use the same lock and token lineage. Resetting the CP group,
destroying the lock or changing clusters requires a separate migration
decision. A token cannot undo a prior external side effect or reject an
expired owner before a newer token reaches the store. Unlock failure
does not roll back a committed write.

## Implementation sequence

### 1. Reproduce the boundary in public CI

Only when implementation starts, set `0.37.0-SNAPSHOT` and update
[unreleased notes](unreleased.md) to describe the actual scope. First
turn the probe into an executable regression test. Compile against
5.7.0 and run separate Java 17 processes with exactly one resolved
Community version each. Record the endpoint, class origin, version and
failure phase. Use unique cluster names, loopback only, bounded startup
and unconditional cleanup of fixture-owned resources.

Require six lookup refusals with the original exception type, zero
callback invocations and no fallback. A connection failure or missing
class is not a pass. A change in capability requires investigation,
not silently converting the negative test to a success case.

### 2. Prove the callback rules independently

Use scripted lock doubles and an explicit Spring context with two
named instances. Assert call order, counts, proxy identity, thread
identity and absence of calls to the other instance. Cover both
overloads, invalid inputs, contention, indeterminate acquisition,
interruption before and after a grant, null results, recursion, callback
failure, lost ownership, simultaneous failures, self-suppression and
guard cleanup on a reused thread. Confirm context shutdown does not
close either borrowed instance. Test the conditional write with a
deterministic store and a negative control that omits its comparison.
These tests prove wrapper behavior, not CP correctness.

### 3. Require an isolated CP environment for positive tests

Start with Java 17, Spring Boot 3.5.7 and matching Enterprise 5.7.0
members and clients with CP enabled. Use an authorized disposable
environment only. Keep licensed inputs and credentials out of version
control, logs, shared caches and untrusted PR jobs. No automated license
acquisition. If unavailable, report **blocked**, not skipped-as-passed.

Follow [CP configuration](https://docs.hazelcast.com/hazelcast/5.7/cp-subsystem/configuration)
and [session management](https://docs.hazelcast.com/hazelcast/5.7/cp-subsystem/management).
Use three CP members and group size three. Wait for discovery, initialize
the target group and verify its actual membership and majority through
a fixture-owned member. Use a separate admin path, never application
credentials, for test fault injection. Bound every wait and capture the
last observed state on failure.

Require an explicit opt-in and a reviewed, trustworthy way to establish
CP mode and readiness for the selected instance before public use.
Exercise disabled CP, unsafe mode, unverifiable state and loss of
quorum. Never proceed to the callback without a confirmed grant.
A cluster size, positive token, client API or startup check alone cannot
guarantee continuing quorum. If the experiment depends on privileged
fixture checks that applications cannot reproduce, defer the public API.

### 4. Exercise live ownership transitions

Use independent clients A, B and C on dedicated threads. Coordinate
with barriers, not sleeps. Repeat each scenario at least three times
on fresh fixtures. Keep session IDs, group, ordered events, fences,
write counts and exceptions in a sanitized report.

1. **Contention.** A acquires and pauses. B tries zero and positive
   waits while A holds. Both attempts must refuse without executing or
   unlocking. A releases once. B then acquires a strictly higher token.
2. **Session loss.** Pause A after its grant. With a healthy majority,
   query `getAllSessions` for the actual group and match A by unique
   endpoint name, address and session ID. Abort on zero or multiple
   matches, wrong group or a non-fixture cluster. Close only that
   session via `forceCloseSession` and await confirmed completion.
3. **Stale owner.** B acquires a higher token, commits and stays inside
   its action. Resume A. Its stale update must affect zero rows and
   leave B's result intact. Observe A's ownership failure on unlock,
   suppressed if the stale write threw. While B still holds, C must
   fail. Only after B releases may C acquire a still higher token.
4. **Failure paths.** Separately prove successful release after an
   action throws and a release-only ownership failure after session
   loss. Remove the majority before a fresh attempt and verify no
   action runs. Restore or tear down the fixture under a hard deadline.
   A hung worker, missed barrier or ambiguous result fails the run.

### 5. Review the decision and regressions

Publish the decision in the upgrade guide, including tested editions,
versions, limitations, missing evidence and how to reproduce each
result. If eligible, review a separate change to `toolkit-spring-common`
using the existing runtime dependency and Spring 5-compatible types.
Require independent public API review and an explicit matrix amendment
before promotion. No new starter, mandatory Enterprise dependency or
automatic bean. Do not extrapolate a single licensed cell to other lines.

## Verification and stop conditions

Run the isolated [experiment](../experiments/fenced-lock/build.gradle)
from the repository root with Java 17 and Bash:

```bash
set -euo pipefail
./gradlew -p experiments/fenced-lock clean test --rerun-tasks
for hz in 5.5.0 5.6.0 5.7.0; do
  ./gradlew -p experiments/fenced-lock communityTest -PhazelcastVersion="$hz" --rerun-tasks
done
./gradlew -p experiments/fenced-lock verifyExperiment
```

The future `licensedCpTest` task is **not implemented**. Add it only
when an authorized disposable environment exists; fail on missing
prerequisites rather than silently skipping the proof.

Keep reports separate by version and scenario. Require fresh XML and
exact mandatory cases, not totals alone. The licensed task must not be
a dependency of ordinary builds. Any unexplained grant, stale overwrite,
foreign unlock, retry, resource leak or missing proof blocks promotion.

Retain the [0.36 verification sequence](plan-0.36.0.md#verification-and-stop-conditions)
with `0.37.0-SNAPSHOT` and the [merged baseline](upgrade-guide.md#ci-confirmation-for-0360).
Run the module suites and all three examples against the same staged
manifest. Preserve all nine Boot/Hazelcast cells, 174 Gradle tests
(17/25/16 per Hazelcast line), 78 HTTP tests, 26 Maven builds with 132
expected outcomes, frozen upgrades, logging, API, metadata, Docker,
AOT and native checks. Keep experiment results separate. Do not alter
frozen example inputs or add files to the publication for the prototype.
Review both CI workflows on the exact PR head. No release actions.

## Delegation

Planning used two read-only reviews of the same base: `gpt-6.3-astra`
high for architecture and compatibility and `gpt-6.2-sol` medium for
test design. The coordinator checked the three JARs and ran the six
endpoint probes. Those results rule out using an unsafe Community
cluster for positive tests. Token usage is unknown.

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator
owns the contract, prototype, build files, Gradle runs and final decision.
Use at most two workers with disjoint test files:
one for scripted and Spring tests, one for Community fixtures and,
only when authorized, the disposable CP harness. Request failing cases,
paths and residual risks. Then use an independent `gpt-6.3-astra` high
reviewer for ownership, stale writes and support boundaries. On a
later PR, assign one read-only `gpt-6.2-sol` low GitHub monitor pinned
to the head SHA.

Implementation used two `gpt-6.2-sol` high developers for the scripted
and Community tests because the medium tester roles were read-only.
The coordinator owned the SQL controls, integration and verification.
An independent `gpt-6.3-astra` high review added checks for JVM exception
precedence, durable writes, negative milliseconds and report identity.
