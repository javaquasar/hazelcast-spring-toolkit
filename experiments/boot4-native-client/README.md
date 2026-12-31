# Boot 4 Native Image catalog client

This standalone experiment sends one ISBN lookup to a JVM Hazelcast
member, waits for one map entry-added event, reads a typed Compact reply
and exits. The starter owns the client and listener registration; the
application supplies a Spring-managed `BookCodec`. This is a staged
`0.43.0-SNAPSHOT` recipe, not a released artifact or a supported native
starter configuration. See the [C3 decision](../../docs/aot-native-decision.md#0420-evidence-and-0430-scope).

## Prerequisites

Run the commands from the repository root in Bash with a Java 17 JDK and
the repository Gradle wrapper. The recipe pins Boot 4.0.0, Spring Context
7.0.1, Hazelcast 5.7.0 and Reflections 0.10.2. Toolkit artifacts come only
from the local stage: keep `build/development-repo` with its sibling
`build/consumer-manifest.json`. Skip the staging command if you already
have both from this snapshot:

```bash
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
version="${version%-SNAPSHOT}-SNAPSHOT"
./gradlew stageCompatibility "-PreleaseVersion=$version" --no-build-cache
project=experiments/boot4-native-client
stage="$PWD/build/development-repo"
```

## Ordinary JVM and fallback

`jvmSmoke` runs the same client source on the ordinary JVM classpath
with an isolated JVM member supplied by the test harness:

```bash
./gradlew -p "$project" "-PtoolkitStagingRepo=$stage" jvmSmoke
```

To launch just the JVM client, point `runClient` at a running member that
implements the [catalog protocol](src/harness/java/fixture/CatalogHarness.java).
A bare Hazelcast member does not process ISBN requests. Pass the cluster
name, `host:port`, a fresh canonical UUID and the ISBN at launch:

```bash
./gradlew -p "$project" "-PtoolkitStagingRepo=$stage" runClient \
  --args="catalog-dev 127.0.0.1:5701 713ef8c8-212f-4dea-92ff-c2cb3a6e3a9d 9780000000002"
```

Use a new UUID for each request. When a selected or native run fails,
start a separate ordinary JVM process with this same command and no
generated classes, AOT flags or special profiles. There is no automatic
JVM fallback and no fallback executable.

## Native verification

Use Linux on an x86-64-v3 capable host, Python **3.11+** (`python3` on
`PATH`) and Docker. The [pinned images and flags](evidence.py) use
GraalVM CE 25.0.2 with `--no-fallback` and a separate Java 17 member
container. Allow 7 GiB of memory and three CPUs for the container build.

```bash
python3 -B -m unittest discover -s "$project" -p 'test_*.py'
./gradlew -p "$project" "-PtoolkitStagingRepo=$stage" \
  --no-daemon --no-build-cache --rerun-tasks clean verifyEvidence
```

`verifyEvidence` runs the JVM, generated AOT, negative and image-input
checks, compiles the client and exercises it against fresh loopback JVM
members. It checks `experiments/boot4-native-client/build/evidence/report.json`;
the native executable is temporary. For local diagnostics only, set
`CATALOG_KEEP_BUILD=1` to retain the fresh compiler directory under
`build/`. Verification never reuses a saved binary. To check the discovery gap without
a native build, replace `clean verifyEvidence` with `discoveryControl`
and `indexedControl`. These compare Reflections discovery without the
recipe processor to indexed discovery, stopping before either client connects.

A compile or a local report does not qualify the recipe.
[Compatibility CI](../../.github/workflows/hazelcast-compatibility.yml)
must compare two independent clean Linux builds of the same reviewed
inputs, each with two successful native exchanges. [PR #48](../../docs/upgrade-guide.md#ci-confirmation-for-0430)
passed this check; the output hashes differed.

## Limits

One starter-created client, one JVM member, one explicitly typed Compact
model and one directly annotated singleton map listener. The generated
indexes and version-specific hints are private to this recipe. Native
members, multiple clients, topics, arbitrary scanning, Windows and ARM
native builds and other Boot or Hazelcast lines are out of scope. See the
[full boundary](../../docs/plan-0.43.0.md#supported-boundary-to-evaluate)
and the unchanged [JVM matrix](../../docs/compatibility-matrix.md#boot-4-notes).
