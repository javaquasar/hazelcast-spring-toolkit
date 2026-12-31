"""Focused failure controls; no repository, Gradle invocation or Java process."""

from pathlib import Path
from subprocess import CompletedProcess
import tempfile
import unittest
from zipfile import ZipFile

from probe import COMMON, JCACHE, PROPERTIES, check_reports, reject_missing, verify_inventory


class DirectBinderControls(unittest.TestCase):
    def test_incomplete_or_stale_proof_is_rejected(self):
        report = dict(phase="passed", metadata="module", revision="sha", version="version", stage="digest",
                      verificationRun="old", run="unique", calls={}, providers={})
        reports = {"module": report, "pom": {}}
        with self.assertRaisesRegex(ValueError, "stale module"):
            check_reports(reports, "sha", "version", "digest", "new")
        with self.assertRaisesRegex(ValueError, "Incomplete module"):
            check_reports(reports, "sha", "version", "digest", "old")

    def test_accidental_jcache_jar_is_not_silently_removed(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "cache-api.jar"
            with ZipFile(path, "w") as archive:
                archive.writestr("javax/cache/CacheManager.class", b"fixture")
            items = [{"gav": JCACHE + ":1.1.1", "file": str(path)}]
            with self.assertRaisesRegex(ValueError, "added/wrong .*javax.cache:cache-api"):
                verify_inventory(items, "neither", "Compile", "0.54.0-SNAPSHOT", {})

    def test_jcache_shaded_into_allowed_jar_is_rejected(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "micrometer-core.jar"
            with ZipFile(path, "w") as archive:
                archive.writestr("META-INF/versions/17/javax/cache/CacheManager.class", b"fixture")
            module = "io.micrometer:micrometer-core"
            items = [{"gav": f"{module}:{COMMON[module]}", "file": str(path)}]
            with self.assertRaisesRegex(ValueError, "Unexpected JCache classes"):
                verify_inventory(items, "neither", "Runtime", "0.54.0-SNAPSHOT", {})

    def test_missing_type_control_rejects_unrelated_or_multiple_errors(self):
        case = "HibernateCall"
        line = (f"{case}.java:7:16: compiler.err.cant.access: {PROPERTIES}, "
                f"(compiler.misc.class.file.not.found: {PROPERTIES})\n")
        reject_missing(CompletedProcess([], 1, "", line + "1 error\n"), case, PROPERTIES)
        for returncode, output in [(0, line + "1 error\n"), (1, line * 2 + "2 errors\n"),
                                   (1, line.replace(PROPERTIES, "javax.cache.CacheManager") + "1 error\n"),
                                   (1, "error: file not found\n")]:
            with self.subTest(returncode=returncode, output=output):
                with self.assertRaisesRegex(ValueError, "Expected only missing"):
                    reject_missing(CompletedProcess([], returncode, "", output), case, PROPERTIES)


if __name__ == "__main__":
    unittest.main()
