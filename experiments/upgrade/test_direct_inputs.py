import copy
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import direct_inputs
import upgrade
from api_inputs import GROUP, read, sha, write


class HistoricalControls(unittest.TestCase):
    def test_only_historical_release_is_accepted_by_historical_comparison(self):
        toolkit = f"{GROUP}:hazelcast-toolkit-core"
        external = {"com.hazelcast:hazelcast": ["5.7.0", "unchanged"]}
        version = "0.56.0-SNAPSHOT"
        candidate = {**external, toolkit: [version, "candidate"]}
        upgrade.compare_graphs({**external, toolkit: ["0.17.0", "baseline"]}, candidate, version)
        with self.assertRaisesRegex(ValueError, f"^Incorrect toolkit version: {toolkit}$"):
            upgrade.compare_graphs({**external, toolkit: ["0.55.0", "baseline"]}, candidate, version)

    def test_successful_historical_pair_does_not_launch_a_rollback(self):
        old, new = object(), object()
        origins = {"origin.core": "core.jar"}
        observed = upgrade.EXPECTED["4"]
        report = {}
        with patch.multiple(upgrade, inventory=lambda config, lane, pins: ({}, {}),
                            materialize=lambda boot, work: {}, git=lambda *args: b"head",
                            compile_once=lambda *args: Path("consumer.jar"),
                            check_resources=lambda *args: None, sha=lambda path: "hash",
                            origins_match=lambda *args: False), \
                patch.object(upgrade, "verified_inputs", return_value=(
                    {"version": "0.17.0"}, old, new, "stage", {}, {})), \
                patch.object(upgrade, "launch", return_value=(observed, origins)) as launch, \
                patch.object(upgrade.callers, "rehearse"), patch.object(upgrade.callers, "validate"), \
                patch("builtins.print"):
            upgrade.rehearse(dict(boot="4", repo="stage", version="0.56.0-SNAPSHOT",
                                  run="test", spring="4.0.0"), Path("work"), report)
        self.assertEqual(report["phase"], "passed")
        self.assertEqual(report["control"], report["upgrade"])
        # The extra old-runtime launch is a pre-candidate negative control.
        self.assertEqual([call.args[-1] for call in launch.call_args_list], [old, old, new])


class DirectInputs(unittest.TestCase):
    def test_reviewed_descriptor(self):
        pins = direct_inputs.descriptor()
        self.assertEqual(pins["version"], "0.55.0")
        self.assertEqual(pins["revision"], "e71e176c900306c886a207edc574fecf6f8a42bb")
        self.assertEqual(len(pins["artifacts"]), 10)
        self.assertEqual(direct_inputs.descriptor_digest(), sha(direct_inputs.DESCRIPTOR))


CORE = "hazelcast-toolkit-core"
RUNTIME = "hazelcast-toolkit-runtime"
RELEASE = "0.55.0"
SNAPSHOT = "0.56.0-SNAPSHOT"


class DirectInputControls(unittest.TestCase):
    def setUp(self):
        self.pins = copy.deepcopy(direct_inputs.descriptor())
        self.historical = read(upgrade.ROOT / "gradle/api-baseline.json")
        self.tmp = self.enterContext(tempfile.TemporaryDirectory(dir=upgrade.ROOT))
        root = Path(self.tmp).resolve()
        self.repo = root / "stage"
        self.manifest = root / "consumer-manifest.json"
        self.descriptor = root / "direct-baseline.json"
        self.registry = root / "release-registry.md"
        self.examples = root / "examples.json"
        self.examples.write_bytes(direct_inputs.EXAMPLES.read_bytes())
        self.enterContext(patch.multiple(direct_inputs, DESCRIPTOR=self.descriptor,
                                         REGISTRY=self.registry, EXAMPLES=self.examples))
        self.old = self.make_repo(root / "central", RELEASE)
        self.new = self.make_repo(self.repo, SNAPSHOT)
        self.config = dict(group=GROUP, repo=str(self.repo), version=SNAPSHOT, modules={})
        self.bind_release(RELEASE)
        self.bind_stage()

    def make_repo(self, root, version):
        pairs = {}
        for name in self.pins["artifacts"]:
            folder = root / "io/github/javaquasar" / name / version
            folder.mkdir(parents=True)
            logical = f"{name}-{version}"
            stem = logical.removesuffix("SNAPSHOT") + "20270101.000000-1" if version == SNAPSHOT else logical
            pair = pairs[name] = {ext: folder / f"{stem}.{ext}" for ext in ("jar", "pom", "module")}
            # Identical sibling JAR bytes across lanes must remain valid at distinct paths.
            pair["jar"].write_bytes(name.encode())
            def gav(artifact):
                return f"<groupId>{GROUP}</groupId><artifactId>{artifact}</artifactId><version>{version}</version>"
            deps = ([dict(group=GROUP, module=CORE, version={"requires": version})] if name == RUNTIME else [])
            pom_deps = f"<dependency>{gav(CORE)}</dependency>" if deps else ""
            pair["pom"].write_text(f"<project>{gav(name)}<dependencies>{pom_deps}</dependencies></project>")
            write(pair["module"], dict(component=dict(group=GROUP, module=name, version=version), variants=[
                dict(name=variant, files=[dict(name=logical + ".jar", url=logical + ".jar", sha256=sha(pair["jar"]))],
                     dependencies=deps) for variant in ("apiElements", "runtimeElements")
            ]))
        return pairs

    def bind_release(self, version):
        self.pins.update(version=version, artifacts={name: {ext: sha(path) for ext, path in pair.items()}
                                                    for name, pair in self.old.items()})
        write(self.descriptor, self.pins)
        self.row = dict(version=version, sha=self.pins["revision"], status="published")
        self.write_registry([self.row])
        self.config["modules"] = {name: {ext: str(path) for ext, path in pair.items()}
                                  for name, pair in self.old.items()}

    def write_registry(self, rows):
        self.registry.write_text(f"# Release registry\n\n```json\n{json.dumps(rows)}\n```\n", encoding="utf-8")

    def bind_stage(self):
        write(self.manifest, {path.relative_to(self.repo).as_posix(): sha(path)
                              for path in self.repo.rglob("*") if path.is_file()})
        self.config["expectedDigest"] = sha(self.manifest)

    def test_valid_inputs_and_reviewed_rotation(self):
        for version in (RELEASE, "0.55.1"):
            with self.subTest(version=version):
                if version != RELEASE:
                    self.old = self.make_repo(Path(self.tmp) / "rotated", version)
                    self.pins["revision"] = "1" * 40
                    self.bind_release(version)
                pins, old, new, digest, before, after = direct_inputs.verified_direct(self.config)
                self.assertEqual((pins, old, new, digest), (self.pins, self.old, self.new, sha(self.manifest)))
                self.assertEqual(before, after)
                self.assertEqual(before[RUNTIME], {CORE: set()})
                self.assertEqual(before[CORE], {})
        self.assertEqual(read(upgrade.ROOT / "gradle/api-baseline.json"), self.historical)
        self.assertEqual(self.historical["version"], "0.17.0")

    def test_example_inventory_is_required_and_checkout_newlines_are_neutral(self):
        example = self.examples.read_bytes().replace(b"\r\n", b"\n")
        self.examples.write_bytes(example.replace(b"\n", b"\r\n"))
        self.assertEqual(direct_inputs.descriptor(), self.pins)
        self.examples.write_bytes(example + b" ")
        with self.assertRaisesRegex(ValueError, "example inventory digest"):
            direct_inputs.descriptor()

    def test_registry_rejects_missing_unpublished_wrong_or_ambiguous_release(self):
        later = {**self.row, "version": "99.0.0"}
        self.write_registry([self.row, later])
        self.assertEqual(direct_inputs.descriptor()["version"], RELEASE)
        for rows in ([later], [{**self.row, "status": "unpublished"}],
                     [{**self.row, "sha": "0" * 40}], [self.row, self.row]):
            with self.subTest(rows=rows), self.assertRaisesRegex(ValueError, "published registry record"):
                self.write_registry(rows)
                direct_inputs.descriptor()

    def test_descriptor_rejects_missing_pin_wrong_identity_and_moving_version(self):
        missing = copy.deepcopy(self.pins)
        del missing["artifacts"][CORE]["module"]
        wrong_name = copy.deepcopy(self.pins)
        wrong_name["artifacts"]["fake-module"] = wrong_name["artifacts"].pop(CORE)
        for pins in (missing, wrong_name, {**self.pins, "version": "latest"}):
            with self.subTest(pins=pins.keys()), self.assertRaisesRegex(ValueError, "Invalid direct baseline"):
                write(self.descriptor, pins)
                direct_inputs.descriptor()

    def test_baseline_rejects_swapped_and_altered_payloads_of_every_kind(self):
        for ext in ("jar", "pom", "module"):
            for swapped in (True, False):
                with self.subTest(ext=ext, swapped=swapped):
                    path = self.old[CORE][ext]
                    original = path.read_bytes()
                    path.write_bytes(self.old[RUNTIME][ext].read_bytes() if swapped else original + b" ")
                    try:
                        with self.assertRaisesRegex(ValueError, rf"Unverified baseline: {CORE}\.{ext}$"):
                            direct_inputs.verified_direct(self.config)
                    finally:
                        path.write_bytes(original)

    def test_input_inventory_rejects_missing_extra_duplicate_and_mixed_sources(self):
        for name, ext, value, reason in (
                (CORE, "module", None, "inventory"),
                (CORE, "sources", "extra.jar", "inventory"),
                (CORE, "jar", str(self.old[RUNTIME]["jar"]), "Duplicate or mixed-source"),
                (CORE, "jar", str(self.new[CORE]["jar"]), "Duplicate or mixed-source")):
            with self.subTest(ext=ext, value=value):
                config = copy.deepcopy(self.config)
                if value is None:
                    del config["modules"][name][ext]
                else:
                    config["modules"][name][ext] = value
                with self.assertRaisesRegex(ValueError, reason):
                    direct_inputs.verified_direct(config)

    def test_stage_manifest_is_independently_required_and_checked(self):
        for expected in (None, "0" * 64):
            with self.subTest(expected=expected), self.assertRaisesRegex(ValueError, "manifest digest"):
                direct_inputs.verified_direct({**self.config, "expectedDigest": expected})
        self.new[CORE]["jar"].write_bytes(b"not in manifest")
        with self.assertRaisesRegex(ValueError, "differs from manifest"):
            direct_inputs.verified_direct(self.config)

    def test_default_candidate_mode_remains_snapshot_only(self):
        with self.assertRaisesRegex(ValueError, "Expected snapshot version"):
            direct_inputs.verified_direct({**self.config, "version": RELEASE})

    def test_final_candidate_uses_the_same_pinned_baseline(self):
        version = "0.57.0-rc.1+build.2"
        self.repo = Path(self.tmp) / "final"
        self.new = self.make_repo(self.repo, version)
        self.config.update(repo=str(self.repo), version=version)
        self.bind_stage()
        for kind in ("rehearsal", "signed"):
            with self.subTest(kind=kind):
                config = {**self.config, "inputKind": kind}
                pins, old, new, digest, before, after = direct_inputs.verified_direct(config)
                self.assertEqual((pins, old, new, digest), (self.pins, self.old, self.new, sha(self.manifest)))
                self.assertEqual(before, after)
                config["modules"] = {name: {ext: str(path) for ext, path in pair.items()}
                                     for name, pair in self.new.items()}
                with self.assertRaisesRegex(ValueError, "Duplicate or mixed-source"):
                    direct_inputs.verified_direct(config)

    def test_stage_rejects_swapped_jars_even_with_rewritten_manifest(self):
        core, runtime = self.new[CORE]["jar"], self.new[RUNTIME]["jar"]
        a, b = core.read_bytes(), runtime.read_bytes()
        core.write_bytes(b)
        runtime.write_bytes(a)
        self.bind_stage()
        with self.assertRaisesRegex(ValueError, "Wrong API binary"):
            direct_inputs.verified_direct(self.config)

    def test_stage_rejects_duplicate_and_missing_payloads(self):
        pom = self.new[CORE]["pom"]
        duplicate = pom.with_name(pom.name.replace("-1.pom", "-2.pom"))
        duplicate.write_bytes(pom.read_bytes())
        self.bind_stage()
        with self.assertRaisesRegex(ValueError, "Duplicate or mixed snapshot"):
            direct_inputs.verified_direct(self.config)
        duplicate.unlink()
        pom.unlink()
        self.bind_stage()
        with self.assertRaisesRegex(ValueError, "Incomplete staged pair"):
            direct_inputs.verified_direct(self.config)

    def test_both_pom_graphs_reject_wrong_coordinates_and_sibling_versions(self):
        for pairs, version, bind in ((self.old, RELEASE, lambda: self.bind_release(RELEASE)),
                                     (self.new, SNAPSHOT, self.bind_stage)):
            path = pairs[RUNTIME]["pom"]
            original = path.read_text()
            for before, after, reason in ((RUNTIME, CORE, "Wrong POM coordinates"),
                                          (f"<version>{version}", "<version>0.17.0", "Invalid sibling")):
                with self.subTest(version=version, reason=reason):
                    # Replace the last version element, which is the sibling declaration.
                    path.write_text(after.join(original.rsplit(before, 1)))
                    bind()
                    with self.assertRaisesRegex(ValueError, reason):
                        direct_inputs.verified_direct(self.config)
            path.write_text(original)
            bind()

    def test_metadata_rejects_cross_version_siblings_and_wrong_runtime_binary(self):
        for pairs, bind in ((self.old, lambda: self.bind_release(RELEASE)), (self.new, self.bind_stage)):
            path = pairs[RUNTIME]["module"]
            original = read(path)
            for field, reason in (("dependencies", "Invalid Gradle sibling"), ("files", "Wrong Gradle binary")):
                with self.subTest(path=path, field=field):
                    broken = copy.deepcopy(original)
                    runtime = broken["variants"][1]
                    if field == "dependencies":
                        runtime[field][0]["version"]["requires"] = "0.17.0"
                    else:
                        runtime[field][0]["sha256"] = sha(pairs[CORE]["jar"])
                    write(path, broken)
                    bind()
                    with self.assertRaisesRegex(ValueError, reason):
                        direct_inputs.verified_direct(self.config)
            write(path, original)
            bind()


if __name__ == "__main__":
    unittest.main()
