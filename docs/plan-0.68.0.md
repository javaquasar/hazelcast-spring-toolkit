# 0.68.0 plan: configuration and Spring lifecycle

**Stage D, implemented.** Requires the reviewed [Java inventory](plan-0.67.0.md)
and [common checks](roadmap-to-1.0.md#common-checks-for-the-four-plans).
Extend the same proposed index; do not make a second list of settings.

## Consumer question

Will the same application configuration select the same beans after
an upgrade? Who closes the client or member when startup fails? Both
answers can change while every Java signature stays the same.

## Work and ownership

The coordinator cross-references the Java IDs and records the applicable
Boot line, optional dependencies, input, observable result, owner,
failure behavior, migration and test for each proposed promise.

- **Settings worker.** Reconcile [reviewed keys](../gradle/configuration-contract.json)
  and [binding fixtures](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/ConfigurationCompatibilityBindingTestSupport.java).
  Separate metadata defaults from effective omission, explicit overrides
  and inherited Hazelcast behavior. Include legacy and shared settings,
  blank fallback, invalid values, CLIENT/MEMBER/NONE, dynamic map rules
  and opt-ins. Account for the known Boot 2 metadata gaps individually.
  Label the 0.17.0 metadata comparison accurately; do not report it as
  a direct 0.55.0 metadata comparison.
- **Lifecycle worker.** Trace starter conditions on each Boot line:
  explicit application beans, absent optional classes, diagnostics
  with and without a manager, direct factory calls versus Spring
  registration, listener cleanup and retry. Record who owns each resource
  on success, failed refresh, replacement and close. Use the
  [ownership fixtures](../toolkit-spring-common/src/testFixtures/java/io/github/javaquasar/hazelcast/toolkit/spring/test/MemberOwnershipTestSupport.java)
  and [packaged recovery tests](../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/RuntimeRecoveryCompatibilityTest.java).
  Explain adapter differences rather than assuming identical behavior.

## Challenge and verify

Start with two counterexamples in fixtures, not production changes.
An unchanged metadata file must not excuse a changed omitted-key default.
An unchanged callable factory must not excuse duplicate Spring beans.
Also reject a named member collision without adopting or closing the
foreign instance. Prove successful replacement after a failed refresh.

Run the [metadata comparison](configuration-compatibility.md#reproduce)
and preserve the staged report. In a disposable checkout with Docker:

```bash
export HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0
./gradlew :toolkit-runtime:test :toolkit-spring-boot{2,3,4}:test --no-build-cache --rerun-tasks
python3 -B scripts/api_policy_test.py
```

Check packaged `ClientDefaultsCompatibilityTest`,
`ClientSelectionCompatibilityTest` and `RuntimeRecoveryCompatibilityTest`
in every applicable matrix cell. Keep Maven's isolated classpaths:
a filtered test classloader alone cannot prove optional linkage.

**Exit:** each proposed settings or lifecycle guarantee has a positive
case and an adverse or absence case on each applicable line. Explain
non-applicability explicitly. Stop on undocumented precedence, double
registration, resource leaks, unexpected classpath requirements or
unowned behavior. Pass effective activation conditions to
[0.69.0](plan-0.69.0.md); do not change starter defaults.

## Implementation

[S01 through S12](stable-contract.md#spring-activation-and-ownership) connect
the reviewed key groups to Java owners and executable evidence. A changed
omitted default is checked in binding and packaged tests, independently
of metadata. Boot 2 and 3 now check diagnostic absence with only a manager,
as Boot 4 already did. All lines activate the actual health configuration
and check identity and counts for both name cases. The new shared
failedRefreshClosesOwnedClientBeforeReplacement test fails after a live
client has been created, checks shutdown before replacement, then observes
a distinct client on the same isolated member and verifies normal close.
Use the PR's metadata and consumer reports for the exact staged candidate.

## Merge and CI

[PR #70](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/70)
merged as `5acf7c5f7df9d5c4212689defa7791f8bb1ad079` with the same tree as
`97669c0763a5100dc57b3a68780b29f1325bacd9`. Attempt 1 passed
[Integration Tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53334509068)
and [Compatibility](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53334509027).
The monitor verified both Docker reports, four tracing reports, 22 JMH
cases, expiry controls and nine replays, policy, direct API review and
the separate unsigned rehearsal. This is snapshot evidence only.
