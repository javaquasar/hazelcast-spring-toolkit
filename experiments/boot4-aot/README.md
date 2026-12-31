# Boot 4 AOT probe

An isolated consumer of the staged toolkit, not a starter module or a
supported native configuration. See the [C3 plan](../../docs/plan-0.21.0.md)
and [listener integration](../../docs/plan-0.22.0.md).
Run from the repository root with Java 17 and the root Gradle wrapper.
Keep a single staged snapshot for the experiment and consumer grid.

```bash
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
version="${version%-SNAPSHOT}-SNAPSHOT"
./gradlew clean stageCompatibility "-PreleaseVersion=$version"
./gradlew -p experiments/boot4-aot -PtoolkitStagingRepo="$PWD/build/development-repo" \
  tamperControl test jvmSmoke aotSmoke negativeControls verifyImage
```

On Linux x86-64 with Docker, use the same pinned compiler as CI:

```bash
./gradlew -p experiments/boot4-aot -PtoolkitStagingRepo="$PWD/build/development-repo" \
  nativeSmoke -PnativeImage=docker
```

Alternatively pass the absolute path of a compatible GraalVM 25
`native-image` executable. Do not change the Gradle or member JDK.
The compiler container needs 7 GiB of memory and three CPUs. Compilation
uses a 5 GiB heap limit, no fallback and a 15 minute deadline per binary.
The CI script checks the file list and SHA-256 digests before each build.
Do not place unrelated files in the input trees.

## Interpreting results

- `verifyInputs` compares the resolved toolkit JARs with the manifest;
  `tamperControl` tests rejection using a separate copy. CI verifies the
  manifest against the upstream stage digest before starting Gradle.
- `jvmSmoke` uses normal discovery. `processAot` invokes the Boot 4
  processor directly in a separate JVM. Only generation sets
  `probe.indexed=true`; Spring fixes the bean graph at build time.
  `aotSmoke` requires the indexed scanner and **one original starter
  registrar**. Its generated initializer schedules a definition update
  before singleton creation. The attribute pins the SHA-256 digest of
  `META-INF/hazelcast-toolkit/listeners-v1.tsv`. A resource alone does
  not select this mode. This is a private test protocol, not an SPI.
- The fixture allows directly annotated singleton map listeners and one
  client. It rejects ambiguous factories and topics at generation. The
  starter validates the selected names, interfaces and annotation values
  as one set before registration. Ordinary discovery and destruction are
  still owned by the common registrar. The probe checks for global lookups
  by that registrar, not unrelated discovery by Spring itself.
- `negativeControls` requires specific failures for changed roots, absent
  Compact registration, missing listener and stalled startup. Expected
  child failures are printed; an unexpected failure fails the Gradle task.
  `omitListener` uses `processAotWithoutListener` in a separate output
  directory. The expected bean stays present. A Compact reply and an event
  on a different map must arrive before missing delivery counts as success.
  The alternate descriptor is never copied into the native image.
- `nativeSmoke` first runs a tiny compiler control and then a plain
  Hazelcast client without Spring. The final Spring executable must work
  twice without rebuilding. Look for two distinct `MEMBER_OK native`
  tokens and the matching `CLIENT_OK` records. `READY_MS` measures process
  creation to the member observing the child's readiness message after
  its first write. This is not a startup benchmark.
- All successful exchange runs require a real loopback client and a fresh
  member. Never substitute a successful compile, the plain client or the
  JVM run for the native application.
