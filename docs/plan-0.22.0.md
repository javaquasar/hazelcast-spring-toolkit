# 0.22.0 plan: one Spring-owned registrar for indexed map listeners

**Status: merged in PR #27, CI passed, not released.** Base: main `b29ef3c` after PR #26.
See the [implementation evidence](aot-native-decision.md#0220-listener-integration).
This is a [C3 follow-up](roadmap-to-1.0.md#c3-spring-aot-and-native-images),
not a decision to support arbitrary AOT applications or native images.

## Question and baseline

Can the Boot 4 starter register only generated map candidates and remove
exactly its own registrations using the same bean Spring creates and
destroys? The [0.21.0 evidence](aot-native-decision.md) proves remote
delivery, but [ListenerIndex](../experiments/boot4-aot/src/main/java/probe/ListenerIndex.java)
replaces the initialized registrar, proxies the factory and forwards
destruction manually. A JVM smoke test alone can also pass by scanning.

Keep the resolved test baselines: Boot 2.7.18 / Spring 5.3.34, Boot 3.5.7 /
Spring 6.2.12 and Boot 4.0.0 / Spring 7.0.1, with Hazelcast 5.7.0 and
Reflections 0.10.2. Common compiles against Spring 5.3.34. No new dependency,
published module, public SPI, configuration property or change to the
[JVM matrix](compatibility-matrix.md).

## Implementation boundary

1. **Generate only in the fixture.** Keep the processor, eligibility rules
   and hints in [boot4-aot](../experiments/boot4-aot/README.md). Generate
   without opening a connection, instantiating listeners or requiring an
   endpoint. The fixture alone interprets `probe.indexed`. Do not install
   a starter-wide processor or discover indexes by classpath scanning.
2. **Select explicitly per context.** First prove that generated Spring
   initialization can set a private, versioned attribute on the exact
   toolkit registrar definition after definition registration and before
   bean creation. Carry the expected descriptor identity and client name.
   Demonstrate this in the generated application, not just a hand-built
   factory. A resource, runtime property or AOT mode alone cannot opt in.
   No static registry. If ordering or isolation cannot be guaranteed, stop
   before adding production wiring and record the blocker.
3. **Choose the input, not a different registrar.** In Boot 4 only, keep
   [the factory method](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/HazelcastToolkitAutoConfiguration.java)
   `hzListenersAutoRegistrar(HazelcastInstance, ListableBeanFactory)`,
   its bean name, return type and existing Hazelcast condition. Do not
   add registrar backoff or change autowiring, client ownership, primary
   selection or customizer order. Pass the original factory unchanged by
   default. With the attribute, pass a package-private candidate view
   (prototype a narrow Spring `StaticListableBeanFactory` subclass).
   Resolve named beans lazily at singleton completion, never at generation
   or registrar construction. Do not expose the real singleton registry
   through this view or delegate global lookups to it.
4. **Reuse the lifecycle.** Keep [the common registrar](../toolkit-spring-common/src/main/java/io/github/javaquasar/hazelcast/toolkit/spring/listener/HzListenersAutoRegistrar.java)
   and its constructor unchanged. It owns annotation interpretation,
   identity deduplication, registration IDs, rollback, retry and destruction.
   Use the target for metadata and the original managed object for delivery.
   No registrar subclass, replacement post-processor, JDK factory proxy,
   explicit destroy forwarding or second registration loop.

### Selection and failure rules

| Situation | Required behavior |
|---|---|
| Ordinary JVM or unselected AOT context, even with a stray resource | Existing annotation and singleton discovery, including proxies and both topic types. No instance still means no toolkit registrar. |
| Selected closed fixture | One unambiguous instance, including a borrowed client. Match its canonical name and identity against the injected object. Resolve only directly annotated, concrete singleton map candidates. |
| Unprovable selection | Reject ambiguous clients, opaque listener factories, unsupported scopes, inherited-only metadata, mixed topics or no candidates at generation. Never guess the first bean or silently omit a possible listener. |
| Selected invalid data | Fail with a specific diagnostic before any registration. No fallback to global discovery, empty success or partial registration. |
| Failure during registration after successful validation | Roll back only owned IDs. Preserve the original failure and existing cleanup retry semantics. |

Define an internal versioned format shared by the fixture writer and
Boot 4 reader. Sort by canonical bean name, collapse aliases, encode the
client, listener name, target type, map, `includeValue` and `localOnly`.
Bind the generated selection to the complete expected content (for example
by digest). Test missing, duplicate, malformed, truncated and stale inputs,
including a valid-looking removed row. Check profile and definition drift,
type, annotation values and instance identity before registering. Limit the
proof to the closed fixture: name lookup cannot discover an unknown extra
runtime bean. Reject unsupported dynamic configurations at the boundary;
do not claim a general completeness check.

Two regressions must distinguish completeness from integrity:

- At generation, include one valid listener and a fixture factory declared
  to return an unannotated, concrete, non-final base class that can hide
  an annotated listener subclass. Reject the indeterminate factory by name
  without invoking it. A digest only protects rows that were generated.
- At startup, validate the entire candidate set before returning it to the
  registrar. Check that each managed object, not just its annotation target,
  exposes `MapListener` or `EntryListener`. With a valid first listener and
  a second proxy hiding that interface, assert zero registration calls.

## Work slices and evidence

1. **Red test and activation proof.** Add a proposed Boot 4
   `ListenerAotTest` and a generated-context test in the fixture. Disable
   the existing replacement in this path. Trap annotation enumeration and
   singleton enumeration on the real factory during registrar discovery
   only. The baseline must fail for using discovery, not because a bean
   or member is absent. Show that the same application without selection
   still uses ordinary discovery. Run two contexts with different selections
   in one process to expose leaking state.
2. **Implement and test the Boot 4 reader.** Exercise the table above,
   including a user-supplied instance, aliases, a proxy with an identifiable
   target and duplicate identities. Compare public signatures, bean names,
   bean counts and conditions with the base. Verify the same registrar
   receives initialization and destruction. Force a second registration
   to fail after one succeeds; separately exercise failed removal, retry,
   repeated close and reentrant destruction. Do not use descriptor rejection
   as evidence of rollback.
3. **Prove ownership over the wire.** Extend Boot 4 integration coverage
   with a borrowed client and a separate member on isolated ports and a
   unique cluster. Assert one member-originated callback despite aliases.
   Close only the Spring context. Send a different event, require an
   independent control listener to receive it and the toolkit listener to
   remain quiet for a bounded window. Confirm the client is still usable.
   The test owner closes the client and member in a finally block.
4. **Remove the workaround.** Delete the fixture's `indexedListeners`
   replacement, `IndexedRegistrar`, destruction forwarding, proxy and its
   hint. Port its assertions before removal. Replace subclass checks with
   evidence of selection, absence of scans and actual delivery. Preserve
   `omitListener` as a fixture-only negative control: generate a consistent
   alternate index in a separate test output tree that omits the expected
   listener but includes a control for another map. Keep the expected bean
   present; fail specifically on missing delivery after a successful reply,
   not validation or startup. Never alter the positive native inputs or add
   production test flags.
5. **Repeat C3 on the staged starter.** Keep Compact indexing, root drift,
   denied serialization fallback, tamper checks, stalled child cleanup,
   version-specific Hazelcast reachability and service lists in the fixture.
   Run the same Linux executable against two fresh JVM members. Require
   distinct nonces and ports, UUID checks, managed codec calls, typed
   replies, exactly one remote event per run and confirmed departure.
   Record results, tool versions, staged digest and remaining limits in
   the decision document; do not overwrite the 0.21.0 measurements.

## Verification during implementation

Use the Java 17 wrapper. Start with the focused tests after adding the
new class, then stage once and reuse the same unsigned artifacts:

```sh
./gradlew :toolkit-spring-boot4:test --tests '*ListenerAotTest' --tests '*Boot4MapListenerIntegrationTest'
./gradlew :toolkit-spring-boot3:test --tests '*TopicRegistrarTest' --tests '*Boot3TopicListenerIntegrationTest' --tests '*Boot3MapListenerIntegrationTest'
./gradlew :toolkit-spring-boot2:test --tests '*Boot2MapListenerIntegrationTest'
./gradlew clean stageCompatibility
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew test
./gradlew -p experiments/boot4-aot -PtoolkitStagingRepo="$PWD/build/development-repo" tamperControl test jvmSmoke aotSmoke negativeControls verifyImage
./gradlew -p experiments/boot4-aot -PtoolkitStagingRepo="$PWD/build/development-repo" nativeSmoke -PnativeImage=docker
```

Run the [nine staged JVM controls](plan-0.19.0.md#execution-and-release-boundary)
across all three examples, retaining the 5.6 exclusion. Verify the ten
toolkit JARs and manifest digest before and after the runs. Require the
[compatibility workflow](../.github/workflows/hazelcast-compatibility.yml)
to pass. Verify staging, the consumer grid, `boot4-aot` and manual
[integration](../.github/workflows/integration-tests.yml) `all-tests` on
the same reviewed PR head. Record the baseline job's default PR merge
checkout separately from head SHA evidence. Report failures, skips and
blocked runs separately. Missing native evidence is not a pass.

## Ownership and decision

Follow the [multi-agent plan](multi-agent-plan.md). The coordinator owns
the format, Boot 4 wiring, build files, Gradle runs and final evidence.
After agreeing the contract, split Boot 4 lifecycle tests and fixture
migration between two workers (`gpt-6.2-sol`, medium) with disjoint files.
Request independent review of lifecycle, public API and negative controls
(`gpt-6.3-astra`, high) after integration. For a future PR, one read-only
GitHub Monitor (`gpt-6.2-sol`, low) tracks the expected SHA.

Proceed only if the selected path is demonstrably isolated and the JVM
defaults are unchanged. If this requires a public hook, a shared Spring
baseline change or weakening a control, retain the 0.21.0 fixture and
document a no-go instead of merging partial starter wiring. Defer native
topics, members, multi-client C2, general Compact generation, metadata
maintenance across versions and any native support claim.

Planning leaves the version and release notes untouched. At implementation
start, use `0.22.0-SNAPSHOT` and update [unreleased notes](unreleased.md).
Follow the [hybrid strategy](release-publishing.md#hybrid-release-strategy);
a milestone merge creates no tag, release or Maven Central upload.
