"""Negative controls for the link between comparison and review."""

import unittest
from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile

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


if __name__ == "__main__":
    unittest.main()
