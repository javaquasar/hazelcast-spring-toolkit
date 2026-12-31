# Standalone direct-binder proof

Run from the repository root with Java 17 and Python. Reuse the same
candidate stage and manifest digest as the other Compatibility consumers.
Skip `clean stageCompatibility` when a matching stage already exists.
Neither `checkDirectBinders` invocation publishes artifacts.

```bash
version=$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')
version="${version%-SNAPSHOT}-SNAPSHOT"
./gradlew clean stageCompatibility "-PreleaseVersion=$version"
digest=$(sha256sum build/consumer-manifest.json | cut -d' ' -f1)
run=$(date +%s)-$$
for path in module pom; do
  ./gradlew -p experiments/direct-binders checkDirectBinders --no-build-cache \
    "-PdirectMetadata=$path" "-PreleaseVersion=$version" \
    "-PtoolkitStagingRepo=$PWD/build/development-repo" \
    "-PexpectedManifestDigest=$digest" "-PdirectVerificationRun=$run" -PapiPython=python3
done
python3 -B experiments/direct-binders/probe.py --check "$(git rev-parse HEAD)" "$version" "$digest" "$run"
```

The build is standalone. The toolkit group resolves exclusively from the
staged repository: `module` requires Gradle Module Metadata, and `pom`
uses only Maven POMs with Gradle metadata redirection disabled. Maven CLI
resolution is not part of this proof. Set `EXPECTED_SHA` in CI to require
the checkout revision to match the run. Successful reports are written to
`experiments/direct-binders/build/proof/{module,pom}/report.json`. Require
`phase: passed` and the matching revision, version and stage digest. Pass
`-PdirectVerificationRun=<run-id-and-attempt>` to both lanes in CI and
match `verificationRun` in the reports. Each lane also has its own `run`
nonce, echoed by its provider JVMs.

For each path the report records the selected metrics variants, resolved compile/runtime JARs, four
independent optional-dependency combinations, eight compiler successes with
constructor descriptors and four specific missing-class diagnostics. The
three provider JVMs observe real Near Cache and Hibernate second-level cache
hits, check names and tags, verify staged class origins, and close their own
resources. Hibernate uses Hazelcast JCache as its real L2 store, so its
provider classpath has JCache as well as toolkit runtime; neither Hibernate
nor H2 participates in the constructor matrix. No starter, test fixtures,
Docker or project outputs are used as libraries.

Run the graph and diagnostic failure controls by themselves with
`python -B experiments/direct-binders/test_probe.py`.
