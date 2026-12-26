import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from upgrade import check_resources, compare_graphs, launch, materialize, origins_match, require_result, sha


class UpgradeControls(unittest.TestCase):
    def test_only_frozen_git_blobs_are_packaged(self):
        source = "example-spring-boot2/src/main/resources/application.yml"
        data = b"key: value\n"
        pins = {source: hashlib.sha256(data).hexdigest()}
        tree = (source + "\n").encode()
        with tempfile.TemporaryDirectory() as work, patch("upgrade.read", return_value=pins), \
                patch("upgrade.git") as git:
            dest = Path(work)
            for newline in (b"\n", b"\r\n"):
                resource = dest / "resources/application.yml"
                resource.parent.mkdir(exist_ok=True)
                resource.write_bytes(data.replace(b"\n", newline))
                git.side_effect = [tree, data]
                self.assertEqual(materialize("2", dest), pins)
                self.assertEqual(resource.read_bytes(), data)
            git.side_effect = [tree, b"key: other\n"]
            with self.assertRaisesRegex(ValueError, "differs"):
                materialize("2", dest)
            for paths in (b"", tree + b"extra.java\n"):
                git.side_effect = [paths]
                with self.assertRaisesRegex(ValueError, "inventory"):
                    materialize("2", dest)

    def test_only_toolkit_version_may_change(self):
        old = {"org.example:library": ["1", "hash"],
               "io.github.javaquasar:starter": ["0.17.0", "same"]}
        new = {**old, "io.github.javaquasar:starter": ["0.27.0-SNAPSHOT", "same"]}
        compare_graphs(old, new, "0.27.0-SNAPSHOT")
        with self.assertRaisesRegex(ValueError, "version"):
            compare_graphs(old, old, "0.27.0-SNAPSHOT")
        with self.assertRaisesRegex(ValueError, "external"):
            compare_graphs(old, {**new, "org.example:library": ["2", "hash"]}, "0.27.0-SNAPSHOT")
        with self.assertRaisesRegex(ValueError, "inventory"):
            compare_graphs(old, {"org.example:library": ["1", "hash"]}, "0.27.0-SNAPSHOT")
        with self.assertRaisesRegex(ValueError, "version"):
            compare_graphs({**old, "io.github.javaquasar:core": ["0.17.0", "abc"]},
                           {**new, "io.github.javaquasar:core": ["0.17.0", "abc"]}, "0.27.0-SNAPSHOT")

    def test_missing_stale_and_incomplete_evidence(self):
        expected = {"profile": "native", "cache": "ok"}
        require_result({"run": "new", **expected}, "new", expected)
        for actual in ({}, {"run": "old", **expected}, {"run": "new", "cache": "ok"}):
            with self.assertRaisesRegex(ValueError, "result"):
                require_result(actual, "new", expected)

    def test_equal_jar_bytes_cannot_identify_the_candidate(self):
        with tempfile.TemporaryDirectory() as work:
            baseline = Path(work) / "baseline.jar"
            candidate = Path(work) / "candidate.jar"
            for path in (baseline, candidate):
                path.write_bytes(b"identical sibling")
            observed = {"origin.core": str(baseline)}
            self.assertTrue(origins_match(observed, {"core": {"jar": baseline}}, "3"))
            self.assertFalse(origins_match(observed, {"core": {"jar": candidate}}, "3"))

    def test_modified_binary_and_missing_profile(self):
        profile = "application.yml"
        data = b"key: value\n"
        expected = {"example/src/main/resources/" + profile: hashlib.sha256(data).hexdigest()}
        with tempfile.TemporaryDirectory() as work:
            jar = Path(work) / "consumer.jar"
            with ZipFile(jar, "w") as archive:
                archive.writestr(profile, data)
            check_resources(jar, expected)
            digest = sha(jar)
            with ZipFile(jar, "w") as archive:
                archive.writestr("unrelated.yml", data)
            with self.assertRaisesRegex(ValueError, "resource"):
                check_resources(jar, expected)
            with self.assertRaisesRegex(ValueError, "application bytes"):
                launch({}, work, {}, jar, digest, {}, {}, {})


if __name__ == "__main__":
    unittest.main()
