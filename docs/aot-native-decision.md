# C3 decision: Boot 4 AOT and a native Hazelcast client

**Decision after CI: proceed to design for the tested client only.**
An experimental Boot 4 client exchanged explicitly serialized Compact
data with two fresh JVM members and received their map events. Both runs
used the same Linux executable. This does **not** make the stock starter
native-ready. Keep the existing [JVM matrix](compatibility-matrix.md).
No production module, public key, dependency baseline or published artifact
was added or changed by the experiment.

## Reproduction

See the [plan](plan-0.21.0.md) and [commands](../experiments/boot4-aot/README.md).
Local development snapshot `0.21.0-SNAPSHOT` on main baseline `7bbe79d`.
Gradle 8.14 and Java 17 staged ten unsigned toolkit JARs once. Manifest
SHA-256 before and after the consumer grid:
`0373c0d66f0cf49bc8da5ff7eb4f578c4e456e46a1984f0ebe7f07c86c2b7d48`.
Snapshot timestamps can change that digest on a new build.

The minimal application uses Boot 4.0.0, Spring Context 7.0.1 and
Hazelcast 5.7.0. The regular scanner uses Reflections 0.10.2. Linux
x86-64 compilation used GraalVM CE 25.0.2 in Docker, pinned by digest in
[native-smoke.sh](../experiments/boot4-aot/native-smoke.sh). The final
native pairs used a Temurin 17 JVM member and loopback inside a container
without external networking. Local Windows runs invoked the compiler and
member separately in Linux containers. CI runs the same compiler in
Docker and the JVM parent on the Linux host.

## Evidence

| Local check | Passed | Failed | Skipped | Blocked |
|---|---:|---:|---:|---:|
| Root tests with Docker, including Boot 2/3/4 | 419 | 0 | 0 | 0 |
| Staged JVM consumers (nine combinations) | 138 | 0 | 0 | 0 |
| Isolated descriptor and lifecycle tests | 4 | 0 | 0 | 0 |
| Ordinary JVM exchange | 1 | 0 | 0 | 0 |
| Indexed AOT JVM exchange | 2 | 0 | 0 | 0 |
| Expected negative child outcomes | 4 | 0 | 0 | 0 |
| Native compiler control and plain Hazelcast client | 2 | 0 | 0 | 0 |
| Native Spring client exchange | 2 | 0 | 0 | 0 |

Each positive pair requires a matching client UUID, a fresh nonce in both
directions, a different typed reply, actual managed serializer calls,
one member-originated event and a bounded quiet window. The member
confirms client departure. A separate control rejects a modified staged
JAR. Linux checks reject altered image input and a symlinked extra JAR,
and verify that a child does not outlive a terminated parent.

The final Spring compile took 169 s, with reported peak RSS 3.33 GB.
The executable was 69,536,840 bytes (adjacent shared libraries excluded).
SHA-256: `bb0e031953138c65ad81b73997b2c3dc5480d8a179137e750720654cbaeb2941`.
Time from process launch through the first client write and readiness:
757 ms on port 39981 and 841 ms on port 40629. The local JVM control
recorded 2990 ms; indexed JVM runs recorded 3353 and 1655 ms. Different
environments and host load preclude speedup claims. An earlier JVM startup
hit the 30 s limit under concurrent compilation; the limit was retained.
CI runs the JVM checks before the native build.

## What was necessary

1. **Spring generation.** The first processor call failed because the
   application read runtime arguments before the AOT hook. Generate without
   an endpoint or member. A client customizer traps attempted construction.
   The isolated task calls Boot's `SpringApplicationAotProcessor` directly
   instead of adding a plugin or changing the root wrapper.
2. **Discovery.** An unmodified AOT JVM could still exchange data by
   scanning at startup. Independent guards exposed the scanner and global
   listener lookup. `CompactIndex` now generates scoped candidates, checks
   roots and profiles and provides an indexed scanner. The existing factory
   and Spring resolver still select the managed serializer. No hints for
   Hazelcast's private duplicate diagnostic field are required.
3. **Listeners.** The starter does not back off its registrar. The fixture
   substitutes an indexed registrar before singleton initialization and
   explicitly destroys the replacement. It reuses the toolkit registrar's
   registration, rollback and identity semantics. A narrow bean-factory
   view resolves only indexed names. Tests cover ambiguous factory types,
   renamed and stale entries, duplicate aliases, rollback and removal
   on a borrowed client. This is not a proposed public extension point.
4. **Reachability.** A tiny native process passed. The plain Hazelcast
   client initially failed on `GeneratedBuildProperties.VERSION` and
   then `SwCounter.value`. The async Spring path additionally exposed
   `DelegatingCompletableFuture.deserializedValue` and
   `ClientDelegatingFuture.decodedResponse`. Keep the exact
   [field list](../experiments/boot4-native-support/hazelcast/reachability-metadata.json)
   version-specific. Four Hazelcast service lists provide 70 provider
   constructors; generate these from the resolved JAR, not an unrestricted
   tracing dump. Spring contributions add descriptor resources, named
   types, annotation access and one `ListableBeanFactory` proxy.
5. **Failure controls.** Changing roots fails before connection. Removing
   the Letter entry causes real serialization failure with zero-config
   fallback denied. Removing listener candidates leaves the bean present
   but fails the event check. A stalled child is forcibly reaped.

## Limits and next step

Client metrics are off. No proof for other Java libraries, native members,
multiple clusters, reflective value exchange, arbitrary application
proxies, dynamic profiles, topics or optional integrations. The fixture
owns its AOT processors, DTOs and listener adapter. A separate proposal
must replace the adapter with a supported lifecycle hook, define metadata
maintenance by Hazelcast version and verify user overrides and migration.
Remove the isolated build and its CI job together if the approach is
abandoned; no production rollback is required.

## CI confirmation for 0.21.0

For [PR #26](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/26)
(head `c5d0e518913dc7623767fe8a41d1991232c118da`), the
[compatibility workflow](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51793564700)
passed, including [boot4-aot](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51793564700/job/160121263011)
with two native launches. Staging, consumers and AOT checked out the PR
head; the baseline job used the default PR merge ref.
The separate [integration all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51793577106)
also passed. The PR merged as `b29ef3c65e5046439a9057b8b713bda6bb4ca678`.
This confirms the experiment, not publication or stock starter support.
The [0.22.0 plan](plan-0.22.0.md) addresses only the listener lifecycle.

## 0.22.0 listener integration

The [isolated consumer](../experiments/boot4-aot/README.md) still owns
generation and native hints. Its Spring 7.0.1 initializer runs **before**
the generated definitions are installed. It therefore schedules a factory
post-processor to check the registrar's owner and type and pin the digest
on its definition after registration but before singleton creation.
The [Boot 4 reader](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/IndexedMapListeners.java)
uses that context's class loader. A stray file does not activate the path;
an invalid selected index never triggers ordinary discovery. No application
property, global registry or Spring 7 dependency in common is needed.

The original Spring bean now owns registration and destruction. The probe
no longer replaces it, forwards destruction or generates a bean-factory
proxy hint. The first regression on the previous starter failed with
`Global annotation discovery`. The indexed test now forbids both global
discovery paths. The ordinary JVM control still exercises both. A separate
member confirmed delivery before context close and continued delivery to
an independent listener on the borrowed client after close. Fault injection
verified rollback after one registration and retry of a failed removal.

This is deliberately limited to the closed probe. The generated index
describes the definitions at generation time, not arbitrary future runtime
registrations. The processor's exemptions for known Boot infrastructure
and its exact Hazelcast reachability hints must be reviewed on upgrades.
General native support, native topics and multi-client configurations
remain out of scope.

### Local evidence for 0.22.0-SNAPSHOT

On the working tree based on `b29ef3c`, Java 17 and Gradle 8.14 staged ten
unsigned toolkit JARs. Manifest SHA-256 before and after the consumer grid:
`c6d75912b6c62f7e378980685dfe43608aa1b0e3085d98379468447d88d2b684`.

| Check | Result |
|---|---|
| Root tests with Docker, Hazelcast 5.7.0 | 429 passed, no skips |
| Boot 2 / 3 / 4 staged consumers on each of 5.7.0, 5.6.0 and 5.5.0 | 13 / 21 / 12 per runtime, 138 passed, no skips |
| Isolated generated-context and Compact tests | 10 passed, no skips |
| JVM and AOT JVM exchange | Both passed; original registrar, one callback |
| Negative controls | Root drift, missing codec, missing event and stalled child rejected as expected |
| Integrity and cleanup | Staged JAR tampering, altered inputs and symlink rejected; cancellation passed |
| Linux native controls | Compiler smoke and plain Hazelcast exchange passed |
| Linux native Spring client | Two successful exchanges with fresh members and distinct nonces and client UUIDs |

On Windows the pinned GraalVM CE 25.0.2 compiler and Temurin 17 member
ran separately in network-isolated Linux x86-64 containers. Spring native
compilation took 194 s with reported peak RSS 3.26 GB. Executable SHA-256:
`1c17124c702ec5165d334a711ef2b05296fbe66a85512e50624ba6ccf17a57eb`.
Readiness took 811 ms on port 36829 and 1705 ms on port 46289. These
are observations, not a performance comparison.

### CI confirmation for 0.22.0

[PR #27](https://github.com/javaquasar/hazelcast-spring-toolkit/pull/27)
merged as `62e4ddb9616d6b7fc63cf4556ae80350a926d8d3`. All 18 checks
passed on the first attempt for head `27ad1b47a078c4b4fde524301e4670e4f198cf5d`.
The [compatibility run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51870059003)
included all nine JVM combinations and [both native launches](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51870059003/job/160365289597).
Staging, consumers and AOT used the PR head; the baseline job used the PR
merge ref. The separate [all-tests run](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51870081248)
passed at the same head. This was a development merge, not a publication.

Keep C3 experimental. Retain the CI probe and JVM defaults. Reopen public
integration only for a concrete consumer scenario with an owner for
version-specific metadata, a supported discovery boundary and tests for
user overrides. The [next milestone](plan-0.23.0.md) measures the current
Java API without making the probe a supported product configuration.

## 0.42.0 evidence and 0.43.0 scope

**C3 remains experimental.** [PR #47](upgrade-guide.md#ci-confirmation-for-0420)
ran the [existing probe](../experiments/boot4-aot/README.md) against
the same stage as the ordinary JVM consumers. The
[Compatibility artifact](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/52538048550)
contains ten passing isolated tests and the Linux native log. GraalVM
CE 25.0.2 targeted x86-64-v3; the member used Temurin 17.0.21.1+2.
The Spring executable took 2 min 13 s to compile, with 3.38 GB reported
peak RSS and 69,471,304 executable bytes. Two launches used different
ports, nonces and client UUIDs. Readiness was 187 and 210 ms. These
are observations, not targets or evidence of two independent builds.

The [0.43 snapshot recipe](../experiments/boot4-native-client/README.md)
uses a separate catalog client and keeps the probe and test harness off
its runtime classpath. The recipe owns its version-specific inputs;
registration and cleanup stay with the starter. [PR #48](upgrade-guide.md#ci-confirmation-for-0430)
passed two independent Linux builds and four native exchanges. Their
output hashes differed; the cause has not been established. Revisit
this difference before promotion and require the remaining [plan gates](plan-0.43.0.md#consumer-outcome),
including a maintainer for the version-specific inputs. Until then, use
the [ordinary JVM launch](../experiments/boot4-native-client/README.md#ordinary-jvm-and-fallback).
No general starter support, processor API or discovery default change
is implied.

One local Linux container build of the 0.43 snapshot completed both
exchanges (159 and 214 ms to the connected signal) and rejected the
missing member codec and wrong map as expected. The first attempt timed
out starting the member from a Windows bind mount. The successful run
copied the verified inputs into the container before compiling and
launching. Neither observation is a benchmark or evidence from a reviewed
PR head. The existing JVM support matrix is unchanged.
