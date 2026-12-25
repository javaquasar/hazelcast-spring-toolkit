# C3 decision: Boot 4 AOT and a native Hazelcast client

**Local result: go to design for the tested client only, subject to CI.**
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
   [field list](../experiments/boot4-aot/src/main/resources/META-INF/native-image/probe/hazelcast/reachability-metadata.json)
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

The [compatibility workflow](../.github/workflows/hazelcast-compatibility.yml)
and manual integration `all-tests` on the future PR head are still required.
Local results are not GitHub or publication evidence.
