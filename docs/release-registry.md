# Release Registry

The JSON block is the reviewed source of truth for historical preparation.
Each SHA is a full merge commit on the first-parent history of `main`.
Status records the last known **Maven Central** outcome, not the presence of
a Git tag or an upload. Always recheck Central and the Portal before uploading.

```json
[
  { "version": "0.12.1", "sha": "7c99a6ef706cb6082112837589a113bc386c916a", "status": "published" },
  { "version": "0.12.3", "sha": "61b5169989640586fa87b9e1856386c35e4dbf50", "status": "published" },
  { "version": "0.13.0", "sha": "5a86066d82ef98fe31d0f6cc11e4ffdcb2e66f34", "status": "published" },
  { "version": "0.14.0", "sha": "7727353809027e36e1883cda13925ecf58f28d66", "status": "published" },
  { "version": "0.15.0", "sha": "b1951efaa6f9fa499f110a75657604855e1e0387", "status": "published" },
  { "version": "0.16.0", "sha": "cd186fd58542dd83c29e58cca70899391c287f53", "status": "published" },
  { "version": "0.17.0", "sha": "b219b94f7eef0e10936c4d662789f221e0342825", "status": "published" },
  { "version": "0.55.0", "sha": "e71e176c900306c886a207edc574fecf6f8a42bb", "status": "published" }
]
```

The 0.12.2 changes were folded into 0.12.3. The original [v0.12.3 tag](https://github.com/javaquasar/hazelcast-spring-toolkit/releases/tag/v0.12.3)
was preserved for the [successful upload](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51367843610).
All nine POMs and JARs were verified on Maven Central, and the
[Boot 2 and 3 consumer tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51371750565/attempts/3)
passed against the published version.

After the [0.13.0 upload](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51374754773),
all nine POMs and nine JARs were downloaded from Maven Central and their
checksums verified. The [Boot 2, 3 and 4 consumer tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51386072899/attempts/1)
passed against the published artifacts on the [v0.13.0 tag](https://github.com/javaquasar/hazelcast-spring-toolkit/releases/tag/v0.13.0).

The [0.14.0 release](https://github.com/javaquasar/hazelcast-spring-toolkit/releases/tag/v0.14.0)
was built from candidate `76777bc` while the registry retains the original
snapshot merge `7727353`. After the [upload](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51388320081),
all nine POMs and nine JARs were downloaded from Maven Central and their
checksums verified. The [Boot 2, 3 and 4 consumer tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51396727297/attempts/1)
passed against the published artifacts.

The [0.15.0 release](https://github.com/javaquasar/hazelcast-spring-toolkit/releases/tag/v0.15.0)
was built from candidate `144ca0d` based on snapshot merge `b1951ef`.
After the [upload](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51398765644),
all nine POMs and nine JARs were downloaded from Maven Central and their
checksums verified. The [Boot 2, 3 and 4 consumer tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51406130938/attempts/2)
passed against the published artifacts.

The [0.16.0 release](https://github.com/javaquasar/hazelcast-spring-toolkit/releases/tag/v0.16.0)
was built from candidate `18e4a48` based on snapshot merge `cd186fd`.
After the [upload](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51409465554),
all nine POMs and nine JARs were downloaded from Maven Central and their
checksums verified. The [Boot 2, 3 and 4 consumer tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51444705669/attempts/1)
passed against the published artifacts.

The [0.17.0 release](https://github.com/javaquasar/hazelcast-spring-toolkit/releases/tag/v0.17.0)
was built from `main` at `b219b94` with Testcontainers 1.21.4.
All ten POMs and ten JARs downloaded from Maven Central matched the SHA-256
checksums of the [uploaded bundle](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51460980158).
The [Boot 2, 3 and 4 consumer tests](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51468454055/attempts/1)
passed against the published artifacts, including `hazelcast-toolkit-test`.

The original `milestone/0.17.0` source
(`636eda81412b7583da2c158f124c4aabe4f05caa`) and frozen `release/0.17.0`
candidate (`f1f2448d047cce22bb78fdf708f53eecc31e6665`) are retained for
audit only. That candidate [failed the Docker suite](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/51445338565)
before upload. Do not dispatch it with `historical_version`.

The [0.55.0 release](https://github.com/javaquasar/hazelcast-spring-toolkit/releases/tag/v0.55.0)
combines [38 milestones](releases/v0.55.0.md) from 0.18.0 through 0.55.0
at `e71e176` on `main`. On 2027-01-01 all ten POMs and ten main JARs
downloaded from Maven Central matched the SHA-256 checksums of the
[signed bundle](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53046818905/attempts/2).
The [published consumer suite](https://github.com/javaquasar/hazelcast-spring-toolkit/actions/runs/53065299285/attempts/2)
passed on the release tag for Boot 2, 3 and 4. All 23 local consumer tests
passed without skips on Java 17 against the same published version.

For uploads with a receipt, link the original run and attempt, the
[successful finalization](release-publishing.md#finalize-release) with
public file and consumer proof, and the matching GitHub Release in the
publication record. Never register the upload alone.

For [ordinary releases](release-publishing.md#hybrid-release-strategy), add
the verified final main SHA after publication. For a deferred standalone
version register the source merge SHA and notes by PR. Do not register
intermediate feature merges or every snapshot. Do not edit recorded SHAs or
reuse versions. Change `unpublished` to `published` only after all expected POMs
and JARs are public and the published consumer checks pass. Preserve the
selected source SHA even when the release commit differs. See the
[historical release procedure](release-publishing.md#historical-releases).
