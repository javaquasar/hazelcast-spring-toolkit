# 0.21.0 plan: Spring AOT and a native Hazelcast client

**Status: implemented as an isolated experiment.** See the
[local decision and limitations](aot-native-decision.md).
[C3](roadmap-to-1.0.md#c3-spring-aot-and-native-images)
starts from main `7bbe79d` (`0.20.0-SNAPSHOT`). No native result or change
to the [support matrix](compatibility-matrix.md) is implied.

## Question and scope

Can a minimal Boot 4 application use the staged toolkit starter to send
and receive an explicitly serialized Compact value and handle a remote map
event without discovering application classes or listener beans at runtime?
Compare the same application in three modes. A successful build alone is
not an answer.

| Mode | Purpose | Evidence required |
|---|---|---|
| Ordinary JVM | Unmodified starter control | Default scanner and registrar, managed serializer, live exchange and event |
| AOT JVM | Separate Spring generation problems from native compiler problems | Generated initializer and descriptors used, discovery guards armed, same external assertions |
| Linux native executable | Test the closed-world application | Real native process, same generated inputs, live client, exchange, event and clean termination |

Target one Boot 4.0.0 client, Hazelcast 5.7.0 and an independent Java 17
member. Prefer this over an embedded native member: the process boundary
forces bytes across the wire and the server can independently verify both
directions. The Boot 4 [minimal consumer](../example-spring-boot4/build.gradle)
already isolates optional dependencies, but its `MinimalConsumerTest`
starts a **member**, not this client. The resolved `minimalTestRuntimeClasspath`
on the baseline includes Spring Context 7.0.1 and Reflections 0.10.2.
Recheck the actual staged inputs; no test libraries belong in the image.

This is a feasibility study. Keep experimental code in a standalone,
non-published build under `experiments/boot4-aot/` with its own settings,
outside root project inclusion. Exercise the real starter and document
every adapter. No new public API, production defaults, starter dependency,
configuration key, published module or release workflow. Leave Boot 2/3,
other Hazelcast versions, native members, multi-cluster support, reflective
payloads, topic listeners, JCache, Hibernate, Actuator and native proxy
support outside the claim. Preserve their existing JVM behavior.

## Work in reviewable commits

### P1. Establish a trusted staging and toolchain baseline

**Coordinator.** Stage the ten toolkit artifacts once. Mirror the minimal
Boot 4 runtime using the Boot BOM, base starter and versioned
`hazelcast-toolkit-spring-boot4`. Resolve the toolkit group exclusively
from the absolute staging path. Verify the manifest digest, file inventory,
resolved versions and hashes of every toolkit JAR on the compile, runtime,
AOT and image inputs. Reject project substitution, local Maven fallback,
wrong starter versions and extra class directories other than the fixture
and its generated outputs. A modified JAR in a disposable copy of the
stage must fail before launch. Keep the shared stage read-only.

Pin the tools described in P5. Compile and launch a minimal native
executable before testing dependencies. Record tool versions and the
runner's resource limits. A missing compiler or exhausted runner blocks
the native lane, not the JVM controls.

**Exit:** verified inputs, a provenance failure test and a recorded
toolchain result. No cluster is required to complete this step.

### P2. Build the independent exchange and failure oracles

**Harness owner.** Implement the exchange below on the ordinary JVM first.
The coordinator then runs these controls before adding AOT descriptors:

1. Keep a second JVM control that supplies a custom `ClassScanner` and
   verifies starter backoff.
2. Run Spring `processAot` with no live member. Fail on any Hazelcast client
   or member construction, listener registration or network connection by
   application code at build time. Use a trap factory or test hook, not
   simply an unreachable address. Do not capture the seed, port, cluster
   name, credentials or test nonce in generated output.
3. Before adding descriptors, make Reflections scanning and context-wide
   listener discovery fail independently on the AOT JVM. Record the first
   failing call for each. If startup fails earlier, isolate the missing
   resource, class or tool first. Do not assume that native compilation fails.
4. Run a tiny native control with a plain Hazelcast client and string I/O
   to the member before diagnosing toolkit-specific native failures. Keep
   this separate from the Spring proof. A failed dependency control blocks
   native attribution, not P2-P4 JVM work.

**Exchange contract.** Adapt `CompactClientMemberRoundTripTest` without its
private-field inspection. Use one fresh loopback-only JVM member per run,
unique cluster name, port zero, discovery disabled and a BINARY map.
Start it after generation, pass its actual address at launch and check one
connected client UUID and no accidental embedded member. Never reuse data,
ports, processes or logs as success markers.

- Use a non-Serializable DTO marked `@HzCompact`, an explicit type name
  and a Spring-managed serializer with a required constructor dependency.
  Deny zero-config fallback for this DTO on both sides. A member-side
  serializer must verify a wire-only marker and nonce, construct a different
  reply, and require a typed read on the client. Check the managed bean's
  actual read and write calls. An echoed key or a local cache hit cannot pass.
- After registration, signal readiness over a separate control channel.
  The member adds one unique key on a separate event map. A real
  `@HzIMapListener` with values enabled must observe the expected key and
  payload once, with a bounded quiet interval for duplicates. Verify the
  original Spring bean receives it. Reject missing or stale tokens.
- Require explicit success records from both processes and zero exits.
  Use initial limits of 30 s to launch, 10 s to connect, 10 s per exchange
  or event, 1 s quiet, 10 s to close and 120 s total per pair. Capture
  failure output, close the context, verify client departure and reap
  child processes on every path. Test a stalled child and a failed startup.

**Exit:** both positive proofs in the JVM control, first failures and an
inventory of dynamic operations by phase. Remove the serializer
and listener independently: the corresponding check must fail for the
intended reason. A timeout alone cannot diagnose missing serialization.

### P3. Generate Compact candidates at build time

**Compact owner.** Start with a [Spring AOT contribution](https://docs.spring.io/spring-framework/reference/core/aot.html)
registered via `META-INF/spring/aot.factories` in the experiment to
index the fixture's configured `base-package` and `base-packages` roots.
Produce a deterministic root-to-type index and exact hints, not a manually
listed DTO. Cover overlapping roots, a second annotated fixture and an
unrelated type outside the roots. Verify output after a clean rebuild
and after removing a type. Freeze bean-shaping inputs, profiles and roots;
reject incompatible runtime changes before opening a client.

- In generated mode supply a bounded `ClassScanner` backed by the index
  through Boot 4's missing-bean condition. Refuse unknown requests; never
  invoke `ReflectionsClassScanner` or the legacy scanner as a fallback.
  Ordinary JVM execution must still use the existing scanner selection.
- Keep `managedClientFactory`, `CompactClientConfigSupport` and
  `SpringCompactSerializerResolver` on the real registration path. Test
  annotation access, generic type lookup, multiple matching serializers
  and duplicate type names. Do not silently use the no-arg constructor
  or depend on the private Hazelcast duplicate diagnostic field.
- Record needed access by class, member, resource and reason. Cover
  auto-configuration imports, binding, annotations and service resources.
  Avoid whole-package reflection, blanket initialization and unreviewed
  tracing-agent output. Separate toolkit hints from dependency metadata.

**Exit:** normal JVM and generated JVM agree on the exchange. Removing
the generated entry must fail even with the original DTO on the classpath.
Changing the runtime port and cluster name must work without regeneration.

### P4. Generate listener candidates and prove cleanup

**Listener owner, independent of P3 after the harness contract is fixed.**
Derive the map listener's bean name, concrete type and annotation settings
from build-time bean definitions without instantiating the application.
Reject an indeterminate target, including an opaque interface-returning
factory, rather than losing a callback. Verify that renaming the bean
updates the descriptor and that a stale descriptor fails visibly.

`HzListenersAutoRegistrar` currently queries annotations and enumerates
singletons to find proxies. Boot 4 registers it when an instance exists,
without a missing-bean guard. Do not add a competing registrar. In the
experiment adapt the single registrar's bean-factory input to an indexed
view resolving only named beans; preserve the real registration, validation,
identity deduplication, rollback and removal logic. Guard against global
enumeration and verify exactly one active registrar. Record remaining
target-class annotation access and any replacement of starter wiring.
If this requires private-field mutation, duplicated registration logic or
a production API change, stop and document the limitation.

**Exit:** on the generated JVM, omit the descriptor and require a failed
event assertion even though the bean is present. Exercise duplicate
candidates, partial registration failure and double close. With a live
borrowed client in a focused lifecycle test, an independent control must
still receive a later event while the removed listener stays silent.
Run the combined positive path twice with fresh endpoints.

### P5. Compile and run on Linux, then decide

**Coordinator and independent reviewer.** Keep root Gradle 8.14 and
Java 17. Follow the [Spring Boot AOT lifecycle](https://docs.spring.io/spring-boot/4.0/gradle-plugin/aot.html)
in the isolated build using Boot's processor directly. Run the generated JVM with `-Dspring.aot.enabled=true`
and check a generated marker. Invoke a pinned GraalVM 25 `native-image`
as a separate executable with the verified flat classpath, generated
classes, resources and required metadata. Do not run this wrapper under
JDK 25. Check [Boot 4.0 requirements](https://docs.spring.io/spring-boot/4.0/system-requirements.html)
and the [Gradle Java compatibility table](https://docs.gradle.org/current/userguide/compatibility.html);
verify exact compiler and Boot 4.0.0 pins in P1, not just series-level
documentation. Reject fallback images and prove native execution from
inside the process. Do not substitute AOT JVM success for a native run.

Add one Linux job after `stage` in the
[compatibility workflow](../.github/workflows/hazelcast-compatibility.yml).
Include the experiment path in its trigger. Use the exact PR head and
download the same unsigned stage artifact as the nine consumer cells.
Keep this job outside the matrix; no credentials, publishing or rebuild of
the toolkit. Check available memory, disk and CPUs before compilation,
cap compiler parallelism and heap to fit the runner, and bound the job
to 45 minutes. Keep sanitized reports even on failure. Never mask a failed
job with `continue-on-error`. If a reproducible blocker prevents a positive
gate, require review of a separately asserted negative control or defer
the job. A skipped or red run is not successful native evidence.

## Verification and release boundary

See the [isolated build](../experiments/boot4-aot/README.md) for the
implemented checks and the pinned Docker option. The coordinator alone
runs Gradle. Use the root wrapper on Java 17 and supply the native compiler
path explicitly for the last task.

```bash
./gradlew clean stageCompatibility
./gradlew :toolkit-runtime:test --tests '*CompactClientMemberRoundTripTest'
./gradlew :toolkit-spring-boot4:test --tests '*Boot4ManagedCompactTest' --tests '*Boot4MapListenerIntegrationTest'
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
./gradlew -p experiments/boot4-aot jvmSmoke aotSmoke -PtoolkitStagingRepo="$PWD/build/development-repo"
./gradlew -p experiments/boot4-aot nativeSmoke -PtoolkitStagingRepo="$PWD/build/development-repo" -PnativeImage="$GRAALVM_HOME/bin/native-image"
git diff --check
```

Repeat the [nine staged controls](plan-0.19.0.md#execution-and-release-boundary)
without restaging. Require compatibility CI and manual integration
`all-tests` on the reviewed PR head. Follow the [multi-agent plan](multi-agent-plan.md):
the coordinator owns build files, workflow, shared contracts and final
verification. Use at most two disjoint workers (Compact and listeners)
after P2, then independent review of generated access, lifecycle and CI.
Use one read-only monitor for subsequent GitHub work.

Record a C3 decision linked from the roadmap: revision, dependency and
tool versions, manifest digest, exact commands, run URLs, first failure,
pass/fail/skip/blocked counts by mode, hint inventory and exclusions.
Measure build duration, peak compiler memory, binary size and time from
process launch to verified readiness on the same runner. Do not generalize
single runs into performance or support claims.

- **Go to design** only for the tested client combination if all three
  modes and omission controls pass, the native binary works twice on
  distinct endpoints without rebuilding, and JVM baselines stay green.
  Propose a separate starter/API review before offering support.
- **No-go** for unsafe fallback, incorrect data or events, leaks, broad
  metadata requirements or reproducible incompatibility. Keep a minimal
  reproducer and name the affected component and rollback boundary.
- **Open** for missing tools, runner capacity or incomplete evidence.
  Record what must be rerun. Keep the existing JVM-only support statement.

When implementation is authorized, start a feature branch from current
main, carry over the reviewed plan, set `0.21.0-SNAPSHOT` and update
[unreleased notes](unreleased.md). Preserve 0.18.0 through
0.20.0 for a combined release unless separately requested. Follow the
[hybrid strategy](release-publishing.md#hybrid-release-strategy): no
release refs, signing, publication or registry change for this plan.
