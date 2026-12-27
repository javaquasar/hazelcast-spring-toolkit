from contextlib import chdir, redirect_stderr, redirect_stdout
from io import StringIO
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from xml.etree import ElementTree as ET

from check_testkit_container import main


SCRIPT = Path(__file__).with_name("check_testkit_container.py").resolve()
SUITE = "io.github.javaquasar.hazelcast.toolkit.test.HazelcastTestClusterTest"
METHOD = "containerUsesMappedAddressAndSingleMemberRouting"
IMAGE = "hazelcast/hazelcast:5.7.0"
RESULTS = Path("toolkit-test/build/test-results/test")


class TestKitContainerProofTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        (self.root / RESULTS).mkdir(parents=True)
        self.xml = self.root / RESULTS / f"TEST-{SUITE}.xml"
        self.marker = self.root / "before-gradle"
        self.marker.touch()
        os.utime(self.marker, ns=(1_700_000_000_000_000_000,) * 2)
        self.suite = ET.Element("testsuite", name=SUITE, tests="2",
                                skipped="0", failures="0", errors="0")
        self.target = ET.SubElement(self.suite, "testcase", name=f"{METHOD}()", classname=SUITE)
        self.other = ET.SubElement(self.suite, "testcase", name="embeddedExample()", classname=SUITE)
        self.write_xml()

    def write_xml(self, path=None):
        ET.ElementTree(self.suite).write(path or self.xml, encoding="utf-8")

    def check(self, *args, script=None, image=IMAGE, ci=False):
        env = os.environ.copy()
        for key in ("HZ_TOOLKIT_TEST_IMAGE", "GITHUB_SHA", "CANDIDATE_SHA", "GITHUB_RUN_ATTEMPT"):
            env.pop(key, None)
        if image is not None:
            env["HZ_TOOLKIT_TEST_IMAGE"] = image
        if ci:
            env.update(GITHUB_SHA="workflow-revision", CANDIDATE_SHA="candidate-revision",
                       GITHUB_RUN_ATTEMPT="3")
        if script is not None:
            return subprocess.run([sys.executable, "-B", str(script.relative_to(self.root)), *args],
                                  cwd=self.root, env=env, capture_output=True, text=True, check=False)
        stdout, stderr = StringIO(), StringIO()
        with (chdir(self.root), patch.dict(os.environ, env, clear=True),
              redirect_stdout(stdout), redirect_stderr(stderr)):
            status = main(args)
        return subprocess.CompletedProcess(args, status, stdout.getvalue(), stderr.getvalue())

    def assert_rejected(self, reason, *args, **kwargs):
        result = self.check(*args, **kwargs)
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn(reason, result.stderr)
        self.assertNotIn("Traceback", result.stderr)

    def test_candidate_root_can_use_standalone_release_tools_copy(self):
        script = self.root / "release-tools/scripts" / SCRIPT.name
        script.parent.mkdir(parents=True)
        shutil.copyfile(SCRIPT, script)
        result = self.check("--since", self.marker.name, "--report", "proof/container.json",
                            script=script, ci=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        proof = json.loads((self.root / "proof/container.json").read_text(encoding="utf-8"))
        for key, value in {
            "workflow_sha": "workflow-revision", "candidate_sha": "candidate-revision",
            "attempt": "3", "image": IMAGE, "suite": SUITE, "method": METHOD, "outcome": "pass",
        }.items():
            self.assertEqual(proof[key], value)

    def test_failed_check_replaces_pass_proof_with_local_failure(self):
        path = self.root / "container.json"
        result = self.check("--report", path.name)
        self.assertEqual(result.returncode, 0, result.stderr)
        ET.SubElement(self.target, "skipped")
        self.write_xml()
        self.assert_rejected("skipped", "--report", path.name)
        proof = json.loads(path.read_text(encoding="utf-8"))
        for key in ("workflow_sha", "candidate_sha", "attempt"):
            self.assertEqual(proof[key], "local")
        self.assertEqual(proof["outcome"], "failure")
        self.assertIn("skipped", proof["reason"])

    def test_image_must_be_set_to_one_reference(self):
        for image in (None, "", "  ", "hazelcast/hazelcast:5.7.0 extra", "https://example.com/image"):
            with self.subTest(image=image):
                self.assert_rejected("HZ_TOOLKIT_TEST_IMAGE", image=image)

    def test_missing_and_malformed_xml(self):
        self.xml.unlink()
        self.assert_rejected("one JUnit report")
        self.xml.write_text("<testsuite", encoding="utf-8")
        self.assert_rejected("malformed XML")
        self.xml.write_text('<?xml version="1.0" encoding="not-an-encoding"?><testsuite/>',
                            encoding="utf-8")
        self.assert_rejected("malformed XML")

    def test_report_from_a_different_module_is_not_evidence(self):
        other_results = self.root / "other-module" / Path("build/test-results/test")
        other_results.mkdir(parents=True)
        self.xml.rename(other_results / self.xml.name)
        self.assert_rejected("one JUnit report")

    def test_wrong_suite_or_testcase_class(self):
        self.suite.set("name", "other.HazelcastTestClusterTest")
        self.write_xml()
        self.assert_rejected("one JUnit report")
        self.suite.set("name", SUITE)
        self.target.set("classname", "other.HazelcastTestClusterTest")
        self.write_xml()
        self.assert_rejected("classname")

    def test_duplicate_suite_under_different_report_name(self):
        self.write_xml(self.xml.with_name("TEST-duplicate.xml"))
        self.assert_rejected("one JUnit report")

    def test_duplicate_case_in_wrong_suite(self):
        self.suite.set("name", "other.HazelcastTestClusterTest")
        self.write_xml(self.xml.with_name("TEST-other.xml"))
        self.assert_rejected("testcase outside its suite")

    def test_missing_or_duplicate_method(self):
        self.target.set("name", METHOD + "Extra()")
        self.write_xml()
        self.assert_rejected("expected one " + METHOD)
        self.target.set("name", METHOD)
        self.other.set("name", f"{METHOD}()")
        self.write_xml()
        self.assert_rejected("duplicate testcase")

    def test_inconsistent_or_invalid_counts(self):
        for key, value in (("tests", "1"), ("tests", "two"), ("skipped", "1"), ("errors", "-1"),
                           ("failures", None)):
            with self.subTest(key=key, value=value):
                original = self.suite.attrib.pop(key)
                if value is not None:
                    self.suite.set(key, value)
                self.write_xml()
                self.assert_rejected(f"suite {key}")
                self.suite.set(key, original)

    def test_failures_errors_and_skips_cannot_hide_behind_zero_summary(self):
        for case in (self.target, self.other):
            for tag in ("failure", "error", "skipped"):
                with self.subTest(case=case.get("name"), tag=tag):
                    outcome = ET.SubElement(case, tag)
                    self.write_xml()
                    self.assert_rejected(tag)
                    case.remove(outcome)

    def test_stale_equal_and_missing_marker(self):
        marker_ns = self.marker.stat().st_mtime_ns
        for stamp in (marker_ns - 1_000_000_000, marker_ns):
            with self.subTest(stamp=stamp):
                os.utime(self.xml, ns=(stamp, stamp))
                self.assert_rejected("not newer", "--since", self.marker.name)
        self.marker.unlink()
        self.assert_rejected("freshness marker", "--since", self.marker.name)


if __name__ == "__main__":
    unittest.main()
