import json
from pathlib import Path
import tempfile
import unittest
from subprocess import CompletedProcess
from unittest.mock import patch

from verify import check_child, check_reports, maven, verify_profile


class EvidenceTest(unittest.TestCase):
    def setUp(self):
        self.identity = dict(revision="abc", run="unique", digest="hash", version="1-SNAPSHOT")
        self.profiles = ["boot2", "boot3", "boot4"]
        self.reports = [dict(**self.identity, profile=p, status="passed") for p in self.profiles]

    def test_require_exact_profiles(self):
        check_reports(self.reports, self.profiles, self.identity)
        for reports in [self.reports[:-1], self.reports + self.reports[:1],
                        self.reports[:2] + self.reports[:1], []]:
            with self.assertRaisesRegex(ValueError, "profiles"):
                check_reports(reports, self.profiles, self.identity)

    @patch("verify.shutil.which", return_value="mvn")
    @patch("verify.subprocess.run", return_value=CompletedProcess([], 0, "ok", ""))
    def test_isolate_maven_launcher(self, run, which):
        work = Path.cwd() / "empty project"
        maven(work, ["-version"], {})
        env = run.call_args.kwargs["env"]
        self.assertEqual("1", env["MAVEN_SKIP_RC"])
        self.assertEqual(str(work), env["MAVEN_BASEDIR"])

    @patch("verify.environment", return_value={"JAVA_HOME": "jdk"})
    @patch("verify.build")
    def test_failed_graph_keeps_selected_coordinates(self, build, environment):
        with tempfile.TemporaryDirectory() as directory:
            work = Path(directory)
            target = work / "target"
            target.mkdir()
            tree = {"children": [{"groupId": "com.hazelcast", "artifactId": "hazelcast-spring",
                                  "version": "5.5.0", "scope": "compile", "type": "jar"}]}
            (target / "tree.json").write_text(json.dumps(tree), encoding="utf-8")
            for name in ("runtime.txt", "compile.txt"):
                (target / name).write_text("private.jar", encoding="utf-8")
            report = {}
            with self.assertRaisesRegex(ValueError, "Missing selected Maven artifact"):
                verify_profile(work, work, {}, "0.29.0-SNAPSHOT", "2", {}, report)
            self.assertEqual({"phase": "graph", "selected": ["com.hazelcast:hazelcast-spring:5.5.0"]}, report)

    def test_reject_replays_and_failures(self):
        for key in (*self.identity, "status"):
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "evidence"):
                check_reports([{**self.reports[0], key: "stale"}, *self.reports[1:]],
                              self.profiles, self.identity)

    def test_zero_exit_is_not_evidence(self):
        for output in ["", "STARTER_OK 2 stale", "STARTER_OK 3 run",
                       "STARTER_OK 2 run\nSTARTER_OK 2 run"]:
            with self.assertRaisesRegex(ValueError, "startup"):
                check_child(CompletedProcess([], 0, output, ""), "2", "run", "startup")

    def test_require_specific_failure(self):
        for mode in ["disabled", "suppressed"]:
            for code in (0, 1):
                with self.assertRaisesRegex(ValueError, "control"):
                    check_child(CompletedProcess([], code, "", "unrelated"), "2", "run", mode)

    def test_binding_warning_invalidates_success(self):
        proc = CompletedProcess([], 0, "STARTER_OK 2 run", "SLF4J(W): Ignoring binding")
        with self.assertRaisesRegex(ValueError, "binding"):
            check_child(proc, "2", "run", "startup")

    def test_control_requires_fresh_missing_bean(self):
        for error in ["MISSING_TOOLKIT_BEAN", "MISSING_TOOLKIT_BEAN 3 run", "MISSING_TOOLKIT_BEAN 2 old"]:
            with self.subTest(error=error), self.assertRaisesRegex(ValueError, "control"):
                check_child(CompletedProcess([], 1, "", error), "2", "run", "disabled")

    def test_suppression_requires_marker_and_no_events(self):
        reason = "AssertionError: Expected 1 toolkit INFO events for logging.probe.run, got "
        for output, count in [("", 0), ("APP_MARKER_run", 2), ("APP_MARKER_run" * 2, 0)]:
            error = reason + f"{count} matching and {count} captured"
            with self.subTest(output=output, count=count), self.assertRaisesRegex(ValueError, "control"):
                check_child(CompletedProcess([], 1, output, error), "2", "run", "suppressed")
