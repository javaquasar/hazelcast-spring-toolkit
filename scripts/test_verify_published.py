import hashlib
import json
import os
from pathlib import Path
import runpy
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from test_central_bundle import fixture_files


SCRIPT = Path(__file__).with_name("verify-published.py")
CENTRAL = "https://repo.maven.apache.org/maven2/"
HEAD = "a" * 40
RECEIPT = "b" * 64


class PublishedVerificationTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name).resolve()
        self.candidate = self.root / "candidate"
        self.candidate.mkdir()
        self.java = self.root / "jdk"
        (self.java / "bin").mkdir(parents=True)
        for command in ("java", "javac"):
            (self.java / "bin" / (command + (".exe" if os.name == "nt" else ""))).touch()
        (self.candidate / "gradlew").touch()
        self.output = self.root / "proof"
        self.bundle = self.root / "candidate.zip"
        self.env = dict(EXPECTED_SHA=HEAD, RECEIPT_SHA256=RECEIPT, JAVA_HOME=str(self.java),
                        GRADLE_OPTS="-Duntrusted=true", ORG_GRADLE_PROJECT_toolkitStagingRepo="local",
                        GRADLE_USER_HOME="pre-existing", NODE_OPTIONS="--untrusted")
        self.head = HEAD
        self.dirty = ""
        self.java_version = "17.0.12"
        self.central_failure = False
        self.incomplete_central = False
        self.gradle_failure = False
        self.scenario = "pass"
        self.calls = []
        self.api = runpy.run_path(str(SCRIPT))

    def pack(self, version):
        files = fixture_files(version)
        with ZipFile(self.bundle, "w") as archive:
            for name, data in files.items():
                archive.writestr(name, data)
        self.env["BUNDLE_SHA256"] = hashlib.sha256(self.bundle.read_bytes()).hexdigest()

    def mock_run(self, args, **kwargs):
        self.calls.append(args[0])
        self.assertTrue(kwargs["check"])
        self.assertGreater(kwargs["timeout"], 0)
        result = subprocess.CompletedProcess(args, 0, stdout="", stderr="")
        if args[0] == "git":
            self.assertEqual(kwargs["cwd"], self.candidate)
            if "--show-toplevel" in args:
                result.stdout = str(self.candidate) + "\n"
            elif "rev-parse" in args:
                result.stdout = self.head + "\n"
            else:
                self.assertIn("--ignored=matching", args)
                result.stdout = self.dirty
            return result
        if args[-1] == "-version":
            result.stderr = f'openjdk version "{self.java_version}"\n'
            return result
        if args[0] == "node":
            self.assertNotIn("NODE_OPTIONS", kwargs["env"])
            self.assertIn("--verify-bytes", args)
            if self.central_failure:
                raise subprocess.CalledProcessError(1, args, stderr="Missing on Maven Central: fixture.jar")
            self.manifest = json.loads(kwargs["input"])
            with ZipFile(self.bundle) as archive:
                self.assertEqual(len(self.manifest), 18 if args[-2] == "0.12.3" else 20)
                for path, digest in self.manifest.items():
                    data = archive.read(path)
                    self.assertRegex(path, r"/hazelcast-toolkit-[\w-]+-[\d.]+\.(pom|jar)$")
                    self.assertEqual(digest, dict(sha256=hashlib.sha256(data).hexdigest(), size=len(data)))
            result.stdout = json.dumps(dict(repository=CENTRAL, version=args[-2], files=self.manifest))
            if self.incomplete_central:
                result.stdout = "{}"
            return result
        self.assertEqual(args[:2], ["bash", "./gradlew"])
        self.assertEqual(kwargs["cwd"], self.candidate)
        if self.gradle_failure:
            raise subprocess.CalledProcessError(1, args)
        env = kwargs["env"]
        for key in ("GRADLE_OPTS", "ORG_GRADLE_PROJECT_toolkitStagingRepo", "BUNDLE_SHA256", "RECEIPT_SHA256"):
            self.assertNotIn(key, env)
        for flag in ("--rerun-tasks", "--no-build-cache", "--no-configuration-cache",
                     "--project-cache-dir", "--init-script", "-PusePublishedToolkit=true"):
            self.assertIn(flag, args)
        self.assertFalse(any("toolkitStagingRepo" in flag for flag in args))
        home = Path(env["GRADLE_USER_HOME"])
        self.assertTrue(home.is_dir())
        self.assertFalse(list(home.iterdir()))
        work = Path(env["PUBLISHED_PROOF_DIR"])
        version = next(arg.split("=", 1)[1] for arg in args if arg.startswith("-PtoolkitReleaseVersion="))
        self.assertEqual(json.loads((work / "central-input.json").read_bytes()),
                         dict(repository=CENTRAL, version=version, files=self.manifest))
        boots = ("2", "3") if version == "0.12.3" else ("2", "3", "4")
        self.assertEqual([arg for arg in args if arg.startswith(":")],
                         [f":example-spring-boot{boot}:test" for boot in boots])
        for boot in boots:
            reports = work / "junit" / boot / "test"
            reports.mkdir(parents=True)
            xml = reports / "TEST-example.Smoke.xml"
            if self.scenario == "empty" and boot == "3":
                pass
            else:
                skipped = '<skipped/>' if self.scenario == "skipped" and boot == "3" else ""
                xml.write_text('<testsuite name="example.Smoke" tests="1" failures="0" errors="0" skipped="0">'
                               f'<testcase classname="example.Smoke" name="works()">{skipped}</testcase>'
                               '</testsuite>', encoding="utf-8")
            if self.scenario == "stale" and boot == "3":
                os.utime(xml, (5, 5))
            artifact = f"hazelcast-toolkit-spring-boot{boot}"
            path = f"io/github/javaquasar/{artifact}/{version}/{artifact}-{version}.jar"
            jar = dict(path=path, sha256=self.manifest[path]["sha256"], repository=CENTRAL)
            if self.scenario == "wrong_origin" and boot == "3":
                jar["repository"] = "file:///local-repo/"
            if self.scenario == "wrong_hash" and boot == "3":
                jar["sha256"] = "0" * 64
            if self.scenario == "wrong_version" and boot == "3":
                jar["path"] = path.replace(version, "0.0.0")
            classpaths = {scope: [jar] for scope in ("compileClasspath", "runtimeClasspath",
                                                     "testCompileClasspath", "testRuntimeClasspath")}
            origin = work / "origin" / boot / "test.json"
            if self.scenario != "missing_origin" or boot != "3":
                origin.parent.mkdir(parents=True)
                origin.write_text(json.dumps(dict(boot=boot, task="test", version=version,
                                                  classpaths=classpaths)), encoding="utf-8")
        return result

    def verify(self, version="0.58.0"):
        with patch("subprocess.run", side_effect=self.mock_run):
            return self.api["verify"](version, self.candidate, self.bundle, self.output, self.env)

    def assert_blocked(self, pattern, version="0.58.0"):
        with self.assertRaisesRegex((ValueError, subprocess.SubprocessError), pattern):
            self.verify(version)
        self.assertFalse((self.output / "report.json").exists())

    def test_receipt_bundle_origin_and_junit_evidence_for_both_candidate_layouts(self):
        for version, count, boots in [("0.12.3", 18, {"2", "3"}), ("0.58.0", 20, {"2", "3", "4"})]:
            with self.subTest(version=version):
                self.output = self.root / version
                self.pack(version)
                self.verify(version)
                report = json.loads((self.output / "report.json").read_text())
                self.assertEqual(report["status"], "complete")
                self.assertEqual(report["version"], version)
                self.assertEqual(report["candidateRevision"], HEAD)
                self.assertEqual(report["bundleSha256"], self.env["BUNDLE_SHA256"])
                self.assertEqual(report["receiptSha256"], RECEIPT)
                self.assertEqual(report["centralPaths"], count)
                self.assertEqual(report["examples"], {boot: {"test": 1} for boot in boots})
                self.assertEqual(len(report["evidence"]), 1 + 2 * len(boots))
                for path, expected in report["evidence"].items():
                    self.assertEqual(hashlib.sha256((self.output / path).read_bytes()).hexdigest(), expected)

    def test_never_runs_gradle_when_public_bytes_are_unavailable(self):
        self.pack("0.58.0")
        self.central_failure = True
        self.assert_blocked("Missing on Maven Central")
        self.assertNotIn("bash", self.calls)

    def test_incomplete_central_proof_cannot_reach_gradle(self):
        self.pack("0.58.0")
        self.incomplete_central = True
        self.assert_blocked("Incomplete Central byte proof")
        self.assertNotIn("bash", self.calls)

    def test_gradle_failure_retains_public_proof_but_blocks_announcement(self):
        self.pack("0.58.0")
        self.gradle_failure = True
        self.assert_blocked("Published on Maven Central; announcement blocked")
        self.assertTrue((self.output / "central.json").is_file())

    def test_rejects_mismatched_trusted_inputs_before_public_requests(self):
        self.pack("0.58.0")
        self.head = "c" * 40
        self.assert_blocked("candidate revision")
        self.head = HEAD
        self.dirty = "!! gradle-local.properties\n"
        self.assert_blocked("clean")
        self.dirty = ""
        self.java_version = "21.0.1"
        self.assert_blocked("Java 17")
        self.java_version = "17.0.12"
        digest = self.env["BUNDLE_SHA256"]
        self.env["BUNDLE_SHA256"] = "1" * 64
        self.assert_blocked("bundle digest")
        self.env["BUNDLE_SHA256"] = digest
        self.env["RECEIPT_SHA256"] = "bad"
        self.assert_blocked("RECEIPT_SHA256")
        self.assertNotIn("node", self.calls)

    def test_successful_gradle_without_fresh_passing_xml_or_central_origin_is_not_proof(self):
        self.pack("0.58.0")
        for scenario, pattern in [("empty", "Missing JUnit"), ("skipped", "skipped"), ("stale", "Stale JUnit"),
                                  ("missing_origin", "Missing.*origin"), ("wrong_origin", "Central origin"),
                                  ("wrong_hash", "Central origin"), ("wrong_version", "Central origin")]:
            with self.subTest(scenario=scenario):
                self.scenario = scenario
                self.output = self.root / scenario
                self.assert_blocked(pattern)

    def test_does_not_replace_an_existing_output_directory(self):
        self.pack("0.58.0")
        self.output.mkdir()
        self.assert_blocked("output directory")
        self.assertNotIn("node", self.calls)


if __name__ == "__main__":
    unittest.main()
