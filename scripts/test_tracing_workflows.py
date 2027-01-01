"""Exercise dispatch routing and require tracing evidence on the tested checkout."""
import os
from pathlib import Path
import shutil
import subprocess
import unittest

import yaml


ROOT = Path(__file__).resolve().parents[1]
WORKFLOWS = ROOT / ".github/workflows"
BASH = shutil.which("bash")
if os.name == "nt":
    git_bash = Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "Git/bin/bash.exe"
    BASH = str(git_bash) if git_bash.is_file() else None


def workflow(name):
    return yaml.safe_load((WORKFLOWS / (name + ".yml")).read_text(encoding="utf-8"))


def step(job, key):
    match, = [item for item in job["steps"] if item.get("id") == key]
    return match


class TracingWorkflows(unittest.TestCase):
    def test_published_smoke_stays_separate_from_release_proof(self):
        manual = workflow("integration-tests")["jobs"]["integration-tests"]
        command = step(manual, "testkit_suite")["run"]
        self.assertIn("published-consumer-smoke)", command)
        self.assertIn("-PusePublishedToolkit=true", command)
        finalizer = workflow("finalize-release")["jobs"]["verify"]
        consumers = step(finalizer, "consumers")
        self.assertIn("verify-published.py", consumers["run"])
        for key, field in (("EXPECTED_SHA", "commit"), ("RECEIPT_SHA256", "digest"), ("BUNDLE_SHA256", "bundle")):
            self.assertEqual(consumers["env"][key], "${{ steps.evidence.outputs." + field + " }}")
        self.assertIn("finalize-release.yml", str(workflow("hazelcast-compatibility")[True]))
        self.assertIn(".github/workflows/*release*.yml", str(workflow("release-tooling")[True]))

    def test_auto_integration(self):
        config = workflow("integration-tests")
        events = config[True]  # PyYAML reads the unquoted 'on' key as a boolean.
        self.assertEqual(set(events), {"pull_request", "workflow_dispatch"})
        self.assertIsNone(events["pull_request"])
        self.assertEqual(config["permissions"], {"contents": "read"})
        self.assertIn("pull_request.number", config["concurrency"]["group"])
        self.assertEqual(config["concurrency"]["cancel-in-progress"], "${{ github.event_name == 'pull_request' }}")
        choice = events["workflow_dispatch"]["inputs"]["suite"]
        self.assertEqual(choice["default"], "docker")
        self.assertEqual(set(choice["options"]), {"docker", "all-tests", "release-confidence", "published-consumer-smoke"})
        job = config["jobs"]["integration-tests"]
        self.assertEqual(job["env"]["SUITE"], "${{ github.event_name == 'pull_request' && 'all-tests' || inputs.suite }}")
        self.assertEqual(step(job, "testkit_proof")["env"]["CANDIDATE_SHA"], "${{ env.CANDIDATE_SHA }}")
        self.assertIn("env.SUITE != 'published-consumer-smoke'", step(job, "tracing_report")["if"])

    @unittest.skipUnless(BASH, "Bash required for the Linux runner script")
    def test_route_actual_shell_without_gradle(self):
        job = workflow("integration-tests")["jobs"]["integration-tests"]
        script = step(job, "testkit_suite")["run"]
        self.assertNotIn("${{", script)
        fake = """set -eu
function gradle { echo "selected $*"; }
function node { echo "central $*"; }
function touch { :; }
RUNNER_TEMP=/tmp
TOOLKIT_VERSION=0.17.0
SUITE=$1
"""
        for suite, expected in (("all-tests", "clean test"), ("release-confidence", "clean test"),
                                ("docker", ":toolkit-spring-boot3:test"),
                                ("published-consumer-smoke", "central scripts/check-central"), ("bad", None)):
            with self.subTest(suite=suite):
                run = subprocess.run([BASH, "-c", fake + script.replace("./gradlew", "gradle"), "ci", suite],
                                     capture_output=True, text=True)
                if expected:
                    self.assertEqual(run.returncode, 0, run.stderr)
                    self.assertIn(expected, run.stdout)
                    self.assertEqual("central " in run.stdout, suite == "published-consumer-smoke")
                else:
                    self.assertNotEqual(run.returncode, 0)
                    self.assertNotIn("selected ", run.stdout)

    @unittest.skipUnless(BASH, "Bash required for the Linux runner script")
    def test_revision_guard_rejects_mismatch(self):
        guard = workflow("integration-tests")["jobs"]["integration-tests"]["steps"][1]["run"]
        for expected, success in (("current", True), ("other", False)):
            run = subprocess.run([BASH, "-c", 'function git { echo current; }; ' + guard],
                                 env={**os.environ, "CANDIDATE_SHA": expected})
            self.assertEqual(run.returncode == 0, success)

    def test_version_matrix_and_checks(self):
        jobs = workflow("hazelcast-compatibility")["jobs"]
        matrix = jobs["tracing"]["strategy"]
        self.assertFalse(matrix["fail-fast"])
        self.assertEqual(matrix["matrix"]["hazelcast"], ["5.5.0", "5.6.0"])
        self.assertIn(":toolkit-spring-boot3:tracingTest", step(jobs["tracing"], "testkit_suite")["run"])
        negative, = [s for s in jobs["tracing"]["steps"] if "wrong-version.init.gradle" in s.get("run", "")]
        self.assertEqual(negative["if"], "matrix.hazelcast == '5.5.0'")
        self.assertIn("Expected Hazelcast 5.5.0, resolved [com.hazelcast:hazelcast:5.7.0]", negative["run"])
        self.assertIn("-PhazelcastVersion=5.7.0", step(jobs["hazelcast-compatibility"], "testkit_suite")["run"])
        for job in (jobs["tracing"], jobs["hazelcast-compatibility"],
                    workflow("integration-tests")["jobs"]["integration-tests"]):
            self.assertEqual(job["env"]["CANDIDATE_SHA"], "${{ github.event.pull_request.head.sha || github.sha }}")
            self.assertEqual(job["steps"][0]["with"]["ref"], "${{ env.CANDIDATE_SHA }}")
            self.assertIn('test "$(git rev-parse HEAD)" = "$CANDIDATE_SHA"', job["steps"][1]["run"])
            self.assertFalse(job["steps"][0]["with"]["persist-credentials"])

    def test_report_order_and_historical_exclusion(self):
        for file, key in (("integration-tests", "integration-tests"), ("hazelcast-compatibility", "tracing"),
                          ("hazelcast-compatibility", "hazelcast-compatibility"), ("release-central", "release")):
            job = workflow(file)["jobs"][key]
            run, report = step(job, "testkit_suite"), step(job, "tracing_report")
            self.assertIn("tracing-start", run["run"])
            self.assertIn("always() && steps.testkit_suite.outcome != 'skipped'", report["if"])
            self.assertLess(job["steps"].index(run), job["steps"].index(report))
            self.assertFalse(report.get("continue-on-error"))
            if key == "release":
                self.assertIn("inputs.historical_version == ''", report["if"])
                self.assertEqual(report["uses"], "./release-tools/scripts/tracing-report")
                self.assertEqual(job["env"]["CANDIDATE_SHA"], "${{ needs.release_validation.outputs.commit }}")
                bundle, = [s for s in job["steps"] if "collectCentralAggregateBundle" in s.get("run", "")]
                self.assertLess(job["steps"].index(report), job["steps"].index(bundle))
            else:
                self.assertEqual(report["uses"], "./scripts/tracing-report")
        action = yaml.safe_load((ROOT / "scripts/tracing-report/action.yml").read_text(encoding="utf-8"))
        verify, upload, summary = action["runs"]["steps"]
        self.assertIn("check_tracing.py", verify["run"])
        self.assertIn('mktemp -d', verify["run"])
        self.assertEqual(verify["if"], "always()")
        output = f"steps.{verify['id']}.outputs.artifact_path"
        self.assertEqual(upload["if"], f"always() && {output} != ''")
        self.assertEqual(upload["with"]["path"], "${{ " + output + " }}")
        self.assertEqual(upload["with"]["if-no-files-found"], "error")
        self.assertIn("artifact-url", summary["env"]["ARTIFACT_URL"])
        self.assertFalse(any(s.get("continue-on-error") for s in (verify, upload)))
