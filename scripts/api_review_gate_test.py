"""Controls for comparison evidence and retention of the legacy scanner."""

import subprocess
import unittest
from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
from zipfile import ZipFile

import api_review_gate
from api_review_gate import check_retained, distinct, verify


class GateTest(unittest.TestCase):
    def setUp(self):
        self.status = {"status": "complete", "schema": 1}
        self.pins = {"version": "0.17.0", "revision": "b" * 40, "tool": {"sha256": "pinned"},
                     "artifacts": {"example": {"jar": "old"}}}
        self.hashes = {"example": {"jar": "new"}}
        self.modules = {"example": {"findings": [], "types": 1}}
        self.report = {"schema": 1, "group": "io.github.javaquasar", "previous": "0.17.0",
                       "revision": "b" * 40, "tool": self.pins["tool"], "run": "fresh",
                       "candidateRevision": "a" * 40, "manifest": "stage", "candidate": "0.51.0-SNAPSHOT",
                       "modules": deepcopy(self.modules),
                       "inputs": {"example": {"previous": {"hashes": {"jar": "old"}},
                                              "candidate": {"hashes": {"jar": "new"}}}}}

    def check(self):
        verify(self.status, self.report, self.modules, self.pins, self.hashes,
               "0.51.0-SNAPSHOT", "stage", "a" * 40, "fresh")

    def test_control_and_replay(self):
        self.check()
        for field in ("revision", "previous", "tool", "manifest", "candidate", "candidateRevision",
                      "run", "group", "schema"):
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, field):
                original = self.report[field]
                self.report[field] = "stale"
                try:
                    self.check()
                finally:
                    self.report[field] = original

    def test_incomplete(self):
        self.status["status"] = "incomplete"
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            self.check()

    def test_mixed_inputs(self):
        for lane in ("previous", "candidate"):
            hashes = self.report["inputs"]["example"][lane]["hashes"]
            with self.subTest(lane=lane), self.assertRaisesRegex(ValueError, lane):
                hashes["pom"] = "mixed"
                try:
                    self.check()
                finally:
                    hashes.pop("pom")
        self.report["inputs"].clear()
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.check()

    def test_report_and_normalization_must_match(self):
        self.modules["example"]["types"] += 1
        with self.assertRaisesRegex(ValueError, "Normalized"):
            self.check()

    def test_duplicate_keys(self):
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            distinct([("owner", "first"), ("owner", "second")])

    def test_retained_symbol_must_exist_in_named_jar(self):
        with TemporaryDirectory() as work:
            path = Path(work) / "scanner.jar"
            with ZipFile(path, "w") as jar:
                jar.writestr("scan/api/Scanner.class", b"fixture")
            jars = {"scanner": {"jar": path}}
            note = {"artifact": "scanner", "symbols": ["scan.api.Scanner"]}
            check_retained([note], jars)
            note["symbols"] = ["scan.Scanner"]
            with self.assertRaisesRegex(ValueError, "Missing retained type: scanner: scan.Scanner"):
                check_retained([note], jars)


class ScannerRetentionTest(unittest.TestCase):
    artifact = "hazelcast-toolkit-scan-reflections"
    package = "io.github.javaquasar.hazelcast.toolkit.scan.reflections.compat"
    types = ("CompactClassesScanner", "CompactScanResult")
    annotations = {
        "valid": '@Deprecated(since = "0.9.0", forRemoval = false)',
        "default": '@Deprecated(since = "0.9.0")',
        "missing": "",
        "since": '@Deprecated(since = "0.9.1", forRemoval = false)',
        "removal": '@Deprecated(since = "0.9.0", forRemoval = true)',
    }

    @classmethod
    def setUpClass(cls):
        cls.work = Path(cls.enterClassContext(TemporaryDirectory()))
        (cls.work / "findings.json").write_text("{}", encoding="utf-8")
        cls.classes = {}
        for case, annotation in cls.annotations.items():
            directory = cls.work / case
            directory.mkdir()
            sources = []
            for name in cls.types:
                source = directory / f"{name}.java"
                sources.append(source)
                source.write_text(f"""
                    package {cls.package};
                    {annotation}
                    public class {name} extends {name}Dependency {{
                        @Deprecated(since = "0.9.0", forRemoval = false)
                        public void member() {{}}
                    }}
                    class {name}Dependency {{}}
                """, encoding="utf-8")
            subprocess.run(["javac", "--release", "17", "-proc:none", "-d", directory, *sources],
                           check=True)
            # The JAR deliberately omits the superclasses: this check must work on bytecode alone.
            cls.classes[case] = {name: (directory / cls.entry(name)).read_bytes() for name in cls.types}

    @classmethod
    def entry(cls, name):
        return cls.package.replace(".", "/") + f"/{name}.class"

    def pairs(self, label, entries, artifact=None):
        path = self.work / f"{label}.jar"
        with ZipFile(path, "w") as jar:
            for name, data in entries.items():
                jar.writestr(self.entry(name), data)
        return {artifact or self.artifact: {"jar": path}}

    def check(self, baseline, candidate, notes, *, input_kind=None):
        inputs = {"api-baseline.json": {"artifacts": {}}, "api-review.json": {"retainedNotes": notes},
                  "inputs.json": {"modules": {}}, "findings.json": {}}
        version = "0.55.0-SNAPSHOT"
        if input_kind is not None:
            inputs["inputs.json"]["inputKind"] = input_kind
            version = "0.57.0"
        with (patch.object(api_review_gate, "load", side_effect=lambda path: inputs.get(path.name)),
              patch.object(api_review_gate, "candidate_inputs", return_value=(candidate, None)) as reader,
              patch.object(api_review_gate, "published", return_value=baseline),
              patch.object(api_review_gate, "verify", return_value={}),
              patch.object(api_review_gate, "validate", return_value={"totalReviewed": 0}),
              patch.object(api_review_gate.subprocess, "check_output", return_value="head"),
              patch.dict(api_review_gate.os.environ, {"EXPECTED_SHA": "head"})):
            api_review_gate.main(self.work, self.work, version, "digest", "run", "inputs.json")
        reader.assert_called_once_with(self.work, version, {}, "digest", input_kind or "snapshot")

    def test_explicit_final_modes_are_read_from_inputs_config(self):
        valid = self.pairs("final", self.classes["valid"])
        for kind in ("rehearsal", "signed"):
            with self.subTest(kind=kind):
                self.check(valid, valid, [], input_kind=kind)

    def test_candidate_annotations_are_required_on_both_types(self):
        baseline = self.pairs("baseline", self.classes["missing"])
        notes = [{"artifact": self.artifact, "symbols": [f"{self.package}.{name}" for name in self.types]}]
        for case in ("valid", "default"):
            with self.subTest(case=case):
                self.check(baseline, self.pairs("candidate", self.classes[case]), notes)
        for case in ("missing", "since", "removal"):
            for name in self.types:
                with self.subTest(case=case, name=name), self.assertRaisesRegex(ValueError, name):
                    entries = dict(self.classes["valid"], **{name: self.classes[case][name]})
                    self.check(baseline, self.pairs("candidate", entries), notes)

    def test_retention_does_not_depend_on_register_notes(self):
        valid = self.pairs("valid", self.classes["valid"])
        self.check(valid, valid, [])
        for name in self.types:
            entries = self.classes["valid"].copy()
            moved = {name: entries.pop(name)}
            incomplete = self.pairs("incomplete", entries)
            misplaced = incomplete | self.pairs("other", moved, artifact="another-artifact")
            for baseline, candidate in ((valid, incomplete), (valid, misplaced), (misplaced, valid)):
                with self.subTest(name=name, baseline=baseline, candidate=candidate), \
                        self.assertRaisesRegex(ValueError, f"Missing retained type: {self.artifact}: .*{name}"):
                    self.check(baseline, candidate, [])
            entries[name] = self.classes["removal"][name]
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, name):
                self.check(valid, self.pairs("candidate", entries), [])


if __name__ == "__main__":
    unittest.main()
