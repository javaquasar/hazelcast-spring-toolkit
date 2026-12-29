# 0.43.0 plan: qualify one Boot 4 Native Image client

**Status: merged in [PR #48](upgrade-guide.md#ci-confirmation-for-0430),
not released.** Both Linux builds and their comparison passed. The
recipe remains experimental. Base: main
`519f740c91294d4fdcd61ef8e62af912fcd99652` after
[PR #47](upgrade-guide.md#ci-confirmation-for-0420).
[Roadmap](roadmap-to-1.0.md#0430--boot-4-native-image-client)
| [C3 decision](aot-native-decision.md#0420-evidence-and-0430-scope)
| [Catalog client recipe](../experiments/boot4-native-client/README.md)
| [Existing probe](../experiments/boot4-aot/README.md)

## Consumer outcome

A catalog client sends an ISBN lookup to a JVM member. It receives
one map notification, reads the typed reply and exits. Can a developer
build this application from a documented example, change the cluster
address at launch and run the same application on a normal JVM if a
native build is unsuitable?

Deliver an executable recipe, a checked build procedure and a decision
on **that recipe only**. This is a proposed use case, not a reported
customer incident. First reproduce the gap by removing the probe's help.
Do not declare a starter native-ready because an application compiled.
Keep the [JVM matrix](compatibility-matrix.md#boot-4-notes) unchanged.

| Decision | Required evidence |
|---|---|
| Qualify the recipe | Two independent clean builds from the same reviewed inputs; four live native exchanges; JVM, override, failure and cleanup checks pass. A maintainer accepts responsibility for the version-specific files. |
| Keep C3 experimental | Any missing gate, reliance on probe-only code, unclear ownership or need for a new public contract. Retain the working JVM example, record the first blocker and give a reproducer. |
| Stop the change | Any regression in ordinary discovery, client ownership, dependency isolation or published API. Fix the regression or drop the affected change before merge. |

## Baseline and gap

- The [0.42 CI evidence](aot-native-decision.md#0420-evidence-and-0430-scope)
  shows two successful launches of **one** executable. It does not show
  that an independent application can rebuild it. The original probe
  remains a regression control, not the new consumer.
- On the planning revision the wrapper verified the local 0.42.0-SNAPSHOT
  stage (manifest SHA-256
  `f6ba233baae45e4adfc0e07655a4c0690366b45f5651cae1f09fb881eb493ef1`).
  The runtime graph resolved Boot 4.0.0, Spring Context 7.0.1, Hazelcast
  5.7.0 and Reflections 0.10.2. The platform's 5.5.0 constraint is
  not the loaded Hazelcast version. The local offline rerun passed
  `tamperControl test jvmSmoke aotSmoke negativeControls verifyImage`
  with 2 Compact and 8 listener tests, no failures or skips. This was
  a JVM and input check, not a new native compilation.
- [ClientApp](../experiments/boot4-aot/src/main/java/probe/ClientApp.java)
  supplies a scanner and a custom bean factory to guard discovery.
  [CompactIndex](../experiments/boot4-aot/src/main/java/probe/CompactIndex.java)
  depends on probe flags. [ListenerIndex](../experiments/boot4-aot/src/main/java/probe/ListenerIndex.java)
  knows specific application methods and the toolkit registrar's private
  definition attribute. The [build](../experiments/boot4-aot/build.gradle)
  generates provider hints and copies the full probe output into the
  image. Repackaging these outputs would not test a different consumer.

## Supported boundary to evaluate

Target **Linux x86-64-v3**, the pinned GraalVM CE 25.0.2 Docker
compiler in [native-smoke.sh](../experiments/boot4-aot/native-smoke.sh),
Java 17 for Gradle and the JVM member, and the exact Boot, Spring and
Hazelcast versions above. Record the runner image, architecture, toolchain
vendor and patch, compiler digest and flags. Pin the same toolchain in
both builds. A dependency or toolchain change requires requalification.

One starter-created client, one JVM member, one explicit Compact reply
type with a Spring-managed serializer and one directly annotated concrete
singleton map listener. Use Java 17 sources. No native member, multiple
clients, topics, dynamic bean registration, arbitrary package scanning,
reflective serializer construction, Boot 2/3 native support, older
Hazelcast native lines, Windows or ARM native builds. Do not infer native
support for persistence, JCache, Spring Cache, Actuator, tracing, web
servers or the full Boot 4 example.

| Owner | Responsibility |
|---|---|
| Example application | Request/reply types, serializer bean, listener, bounded waits, runtime connection settings and runnable JVM command. |
| Recipe build maintained in this repository | Build-time discovery and hints, version checks, supported input list, upgrade tests and the private adapter to the current starter. Name the responsible maintainer in the decision before promotion. |
| Existing Boot 4 starter | Factory selection, managed serializer resolution, indexed validation, registration, rollback and destruction. Preserve JVM backoff and ordinary discovery. |
| Test harness only | Start and stop the JVM member, control faults, observe client departure, verify evidence and deadlines. Never ship these helpers in the client. |

No new published module, dependency, property, public annotation, SPI
or global registry. Keep Spring 7 code out of common modules. Do not ask
users to write private bean attributes or edit TSV files. If independent
use requires a public processor or starter change, document the need
and defer that design instead of silently turning the probe into an API.

## Implementation sequence

### 1. Reproduce the consumer gap

Create a standalone Gradle project under `experiments/boot4-native-client`
using the root wrapper and the same staged repository as the probe.
Do not modify the 28 frozen application inputs. Use only the staged
Boot 4 starter, the Boot platform and the minimal application dependencies.
Resolve toolkit coordinates exclusively from that stage. Check resolved
GAVs, file hashes and loaded class origins, not only declared versions.

Start with ordinary Spring startup, a managed codec that needs a
constructor argument and an annotated listener. Prove a normal JVM
exchange. Then generate without the recipe processor and run a test-only
discovery guard. Record the first real missing registration, runtime scan
or metadata failure. A successful exchange via Reflections must not count
as indexed discovery. If no gap reproduces, prefer the existing supported
mechanism and remove unnecessary generator work.

Keep application, build tooling and harness on separate classpaths.
Fail the image inventory on `probe.*`, test fixtures, fault injection,
JUnit, JMH, a replacement registrar, or a harness-specific bean factory.
Run the documented commands in a clean checkout, not just from an IDE.

### 2. Make selection explicit

Generate without a member or endpoint. Trap client creation, listener
initialization and network access during processing. Bind the selected
configuration to normalized Compact roots, active profiles, client and
listener identities and serializer type. Do not freeze the launch address,
cluster name or request data. Require deterministic, sorted indexes and
an exact digest per selected resource. Resolve through the application's
class loader and reject duplicate resources as well as duplicate rows.

Use the existing [Boot 4 reader](../toolkit-spring-boot4/src/main/java/io/github/javaquasar/hazelcast/toolkit/springboot4/config/IndexedMapListeners.java)
and original registrar. Select on the correct definition after generated
definitions exist and before singleton creation. Do not replace Spring
destruction, add a second registration loop or scan globally on failure.
Keep version-specific [field hints](../experiments/boot4-native-support/hazelcast/reachability-metadata.json)
and the four service lists under review. Derive providers from the verified
Hazelcast JAR. Avoid blanket reflection and broad package exemptions.
One reviewed source of metadata may feed both builds; the new client must
not require the old probe's classpath or resource tree.

### 3. Prove failure behavior and fallback

Run each relevant case in a real generated context as well as focused
unit tests. Distinguish configuration errors from connection failures.

| Case | Expected outcome |
|---|---|
| Ordinary JVM without generated files, or a stray index on its classpath | Existing scanner, Spring resolution and listener discovery. No activation by resource presence alone. |
| Custom scanner, client factory or supplied instance | Prove existing JVM backoff and object identity. Under selected generation either honor the exact supported wiring or reject the override explicitly before connecting. Never replace user beans. |
| Custom registrar, multiple clients, topic, prototype, opaque factory or dynamic listener | Reject at the selection boundary. Do not assume the stock registrar backs off. Keep the existing JVM behavior. |
| Missing, ambiguous or mismatched managed serializer | Name the failing type without data values. No reflective constructor, Java serialization or zero-config Compact fallback for the recipe DTO. |
| Changed root/profile, missing, stale, malformed, duplicated or truncated selected index | Reject before connecting for static input errors. Validate runtime identity before the first registration. No fallback scan or partial registration. |
| Registration fails after one success; removal fails once | Roll back only owned IDs. Preserve the original failure and demonstrate retry without duplicate callbacks. |
| Borrowed-client lifecycle control | Close the context, prove the toolkit callback stops and a separate listener still receives a fresh event. The owner closes the client. This control does not expand the native support boundary. |
| Changed JAR, unexpected regular file, symlink, invalid hint or mismatched compiler input | Reject at the corresponding stage with a specific reason. An unrelated error or timeout is not a passing negative control. |

Document fallback as **a separate ordinary JVM launch** of the same
source without generated output, native flags or special profiles.
Exercise it after a failed selected run. Never start a second client
automatically or use a fallback executable; require `--no-fallback`.

### 4. Verify the exchange and reproducibility

Use a fresh loopback member on an OS-assigned port and a unique request
nonce per attempt. Pass endpoint and cluster name at runtime. Start the
listener before sending the ISBN and nonce. The member verifies the
request, stores a distinct typed reply, then writes a ready marker on
another map. The client must receive exactly one matching entry-added
event and fetch the correct typed reply. Exercise both directions of the
managed codec by writing and reading a typed value on each side. Check
the actual client UUID, a bounded quiet window, clean child exit and
member-observed departure. Match records by nonce and UUID, not by
adjacent log lines. Never log application values or connection secrets.

Keep the existing probe's compiler, plain client, drift, omission,
timeout and cancellation controls. Add a missing-codec and a wrong-map
control to the new recipe, with independent proof of a functioning
connection for delivery failures. Require the exact expected outcome,
including in native execution, without putting test switches in the
production client. Bound all waits and remove children on cancellation.

Build A and B in distinct clean workspaces from the same PR head and
stage, with no reused generated classes, image outputs or build cache.
Run each executable twice without recompiling. Require four distinct
exchanges. Compare dependency inventories, descriptors, generated hints
and compiler inputs. Report executable and adjacent library hashes,
sizes, compile time, peak RSS and per-launch readiness. Investigate
differences; document any nondeterministic binary output. Equivalent
behavior does not establish byte-for-byte reproducibility or a speedup.

### 5. CI and evidence

Keep the existing [Compatibility](../.github/workflows/hazelcast-compatibility.yml)
probe intact. Add two independent recipe jobs after staging, with
`fail-fast: false`, and an aggregate verification job. Include the new
project and verifier in PR path filters. Reuse the pinned compiler,
network isolation and resource limits. Measure the extra runner time
and fail on timeout, missing Docker, a skipped build or absent evidence.

Each job must bind a fresh, sanitized report to the checked-out head,
workflow SHA, stage digest, run ID, attempt and build slot. Include
resolved versions and hashes, toolchain, generated input manifest,
test counts, negative outcomes, compiler statistics, binary identity,
per-launch evidence and cleanup. Retain diagnostics even on failure.
Verify reports before upload and compare A/B after download. Reject
stale, malformed, duplicated or missing records, mixed revisions, a
reused binary passed off as a second build, mismatched nonces, skipped
tests and a plain or JVM process presented as native. Identical binary
hashes alone are not a failure: require independent compilation records.
Add positive and negative verifier fixtures without invoking a compiler.

## Verification and closeout

At implementation time set `0.43.0-SNAPSHOT` and update unreleased
notes. Run the existing baseline below on Java 17 with Docker. Use a
fresh workspace or preserve earlier reports before cleaning. Run Linux
native checks on the specified runner, never count a dry run as evidence.

```bash
set -euo pipefail
HZ_TOOLKIT_TEST_IMAGE=hazelcast/hazelcast:5.7.0 ./gradlew build --no-build-cache
python3 -B scripts/check_meter_tests.py
python3 -B scripts/check_http_tests.py
./gradlew stageCompatibility --no-build-cache
stage="$PWD/build/development-repo"
./gradlew -p experiments/boot4-aot "-PtoolkitStagingRepo=$stage" \
  tamperControl test jvmSmoke aotSmoke negativeControls verifyImage
./gradlew -p experiments/boot4-aot "-PtoolkitStagingRepo=$stage" \
  nativeSmoke -PnativeImage=docker
```

Run the [catalog verification command](../experiments/boot4-native-client/README.md#native-verification)
once in each clean Linux CI workspace against the same downloaded stage,
then require the comparison job. A local run does not satisfy this gate.

Repeat the [staged matrix procedure](plan-0.40.0.md#4-verification-and-stop-conditions)
for 0.43.0. Compare all ten main JARs, 28 frozen inputs, API and metadata
findings against PR #47. Preserve nine JVM cells (264 tests), Maven
variants, upgrade and logging checks, HTTP, lock and Docker proofs,
the three tracing lines and separate integration report, and 22 JMH
smoke cases. Run the [workflow checks](plan-0.42.0.md#delivery-and-review)
when editing CI. The controlled full lookup benchmark is independent
work; do not measure it during native compilation.

Update the example README, C3 decision, compatibility matrix, roadmap,
upgrade guide and unreleased notes with the tested coordinates, commands,
limitations and fallback. Require the automatic Integration Tests and
Compatibility workflows at the reviewed SHA before a merge decision.
No commit, PR, tag, release or Central upload is part of planning.

## Delegation

Planning used two independent read-only reviews on `519f740`:
`gpt-6.3-astra` high for the ownership and override boundary and
`gpt-6.2-sol` medium for CI and reproducibility. The coordinator verified
the runtime graph, reran the JVM controls and checked PR #47 evidence.
Token usage is unknown.

Implementation split the client, harness, discovery controls and docs
between workers in successive rounds. Independent review identified
late listener registration and report reuse as risks. Regression tests
now cover both. The coordinator owns Gradle, shared contracts, workflow
wiring and combined verification. Token usage is unknown. Use a
single read-only GitHub Monitor and no duplicate integration dispatch.
Follow the [multi-agent plan](multi-agent-plan.md).
