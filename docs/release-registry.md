# Release Registry

The JSON block is the reviewed source of truth for historical preparation.
Each SHA is a full merge commit on the first-parent history of `main`.
Status records the last known **Maven Central** outcome, not the presence of
a Git tag or an upload. Always recheck Central and the Portal before uploading.

```json
[
  { "version": "0.12.1", "sha": "7c99a6ef706cb6082112837589a113bc386c916a", "status": "published" },
  { "version": "0.12.3", "sha": "61b5169989640586fa87b9e1856386c35e4dbf50", "status": "unpublished" },
  { "version": "0.13.0", "sha": "5a86066d82ef98fe31d0f6cc11e4ffdcb2e66f34", "status": "unpublished" },
  { "version": "0.14.0", "sha": "7727353809027e36e1883cda13925ecf58f28d66", "status": "unpublished" }
]
```

The 0.12.2 changes were folded into 0.12.3. The existing `v0.12.3` tag
identifies the exact source even though the upload failed. Never move it.
0.12.3 and 0.13.0 already have final versions and notes. 0.14.0 was merged
as a snapshot; its [reviewed notes](releases/v0.14.0.md) are preparation input.

For [ordinary releases](release-publishing.md#hybrid-release-strategy), add
the verified final main SHA after publication. For a deferred standalone
version register the source merge SHA and notes by PR. Do not register
intermediate feature merges or every snapshot. Do not edit recorded SHAs or
reuse versions. Change `unpublished` to `published` only after all expected POMs
and JARs are public and the published consumer checks pass. Preserve the
selected source SHA even when the release commit differs. See the
[historical release procedure](release-publishing.md#historical-releases).
