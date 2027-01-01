import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from upgrade import (check_resources, compare_graphs, launch, materialize, origins_match, require_result,
                     report_identity, runner_identity, sha, verify_historical)
from logging_checks import check_output
from logging_upgrade import API, check_export


class UpgradeControls(unittest.TestCase):
    def test_explicit_snapshot_accepts_null_attempt(self):
        config = dict(inputKind="snapshot", bundleSha256="", verificationRun=None, version="0.57.0-SNAPSHOT")
        identity = runner_identity(config, "b" * 64, "a" * 40)
        self.assertNotIn("inputKind", report_identity(identity))
        self.assertIsNone(report_identity(identity)["verificationRun"])

    def test_final_runner_identity_requires_attempt_and_supports_semver(self):
        config = dict(inputKind="signed", bundleSha256="c" * 64, verificationRun="100-2",
                      version="0.57.0-rc.1+build.2", expectedDigest="b" * 64)
        def verify(**changes):
            return report_identity(runner_identity(dict(config, **changes), "b" * 64, "a" * 40))

        self.assertEqual(verify()["candidate"], config["version"])
        self.assertEqual(verify(inputKind="rehearsal", bundleSha256="")["inputKind"], "rehearsal")
        for changes in (dict(verificationRun=None), dict(expectedDigest="d" * 64), dict(bundleSha256=""),
                        dict(inputKind="rehearsal"), dict(version="0.57.0-SNAPSHOT")):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                verify(**changes)

    def test_historical_header_does_not_prove_a_pair(self):
        header = dict(phase="passed", revision="abc", boot="3.5.7", stage="digest",
                      candidate="0.56.0-SNAPSHOT", published="0.17.0")
        with self.assertRaisesRegex(ValueError, "historical"):
            verify_historical(header, "3")

    def test_direct_comparison_does_not_replace_the_frozen_baseline(self):
        key = "io.github.javaquasar:starter"
        old = {key: ["0.55.0", "same"]}
        new = {key: ["0.56.0-SNAPSHOT", "same"]}
        compare_graphs(old, new, "0.56.0-SNAPSHOT", published="0.55.0")
        with self.assertRaisesRegex(ValueError, "version"):
            compare_graphs(old, new, "0.56.0-SNAPSHOT")
        with self.assertRaisesRegex(ValueError, "version"):
            compare_graphs(old, old, "0.55.0", published="0.55.0")

    def test_runtime_only_is_not_an_api_export(self):
        runtime = {API: ["2.0.16", "abc"]}
        check_export(runtime, runtime)
        for compile_graph in ({}, {API: ["1.7.36", "def"]}, {API: ["2.0.16", "def"]}):
            with self.assertRaisesRegex(ValueError, "API export"):
                check_export(compile_graph, runtime)

    def test_logging_requires_one_fresh_event_and_console_marker(self):
        prefix = "LOGGING_OK current normal ch.qos.logback.classic.LoggerContext "
        good = "APP_MARKER_current\n" + prefix + "1\n"
        self.assertEqual(check_output(good, "current", "normal")["events"], 1)
        for invalid in ("", good + good, good.replace("current", "stale"), prefix + "1",
                        good.replace("1", "0"), good.replace("normal", "empty"),
                        good + "APP_MARKER_current", good + "LOGGING_OK extra"):
            with self.assertRaises(ValueError):
                check_output(invalid, "current", "normal")

    def test_nop_and_empty_are_not_logging_success(self):
        nop = "LOGGING_OK n nop org.slf4j.helpers.NOPLoggerFactory 0"
        empty = "APP_MARKER_n\nLOGGING_OK n empty ch.qos.logback.classic.LoggerContext 0"
        for mode, output in (("nop", nop), ("empty", empty)):
            self.assertEqual(check_output(output, "n", mode)["events"], 0)
            with self.assertRaises(ValueError):
                check_output(output, "n", "normal")
        with self.assertRaises(ValueError):
            check_output(nop + "\nAPP_MARKER_n", "n", "nop")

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
