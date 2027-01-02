"""Keep release job dependencies and step conditions fail-closed."""
import json
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import tempfile
import unittest

import yaml

from test_tracing_workflows import BASH, workflow


class ReleaseWorkflowTest(unittest.TestCase):
    def test_retained_snapshot_evidence_is_required_on_the_exact_attempt(self):
        config = workflow("hazelcast-compatibility")
        self.assertIn("docs/plan-0.59.0.md", config[True]["pull_request"]["paths"])
        upgrade = config["jobs"]["upgrade"]
        self.assertEqual(upgrade["name"], "Historical upgrade and direct rollback / Boot ${{ matrix.boot }}")
        self.assertEqual(upgrade["strategy"]["matrix"]["boot"], [2, 3, 4])
        run, = [step for step in upgrade["steps"] if "checkRetainedRollback" in step.get("run", "")]
        self.assertLess(run["run"].index("retained/boot$BOOT"), run["run"].index("checkRetainedRollback"))
        self.assertIn("phase:\"blocked\"", run["run"])
        self.assertNotIn("if", run)
        self.assertFalse(run.get("continue-on-error"))
        suffix = "-${{ github.run_id }}-${{ github.run_attempt }}"
        name = "retained-boot-${{ matrix.boot }}" + suffix
        save, = [step for step in upgrade["steps"] if step.get("with", {}).get("name") == name]
        self.assertTrue(save["uses"].startswith("actions/upload-artifact@"))
        self.assertEqual(save["if"], "always()")
        self.assertEqual(save["with"]["path"], "experiments/upgrade/build/retained/boot${{ matrix.boot }}/report.json")
        self.assertEqual(save["with"]["if-no-files-found"], "error")
        policy = config["jobs"]["compatibility-policy"]
        self.assertIn("upgrade", policy["needs"])
        download, = [step for step in policy["steps"]
                     if step.get("with", {}).get("pattern") == "retained-boot-*" + suffix]
        verify, = [step for step in policy["steps"] if "api_policy.py" in step.get("run", "")]
        self.assertTrue(download["uses"].startswith("actions/download-artifact@"))
        self.assertEqual(download["with"]["path"], "build/reports")
        self.assertFalse(download["with"].get("merge-multiple"))
        self.assertLess(policy["steps"].index(download), policy["steps"].index(verify))
        for step in (save, download, verify):
            self.assertFalse(step.get("continue-on-error"))

    def test_no_announcement_on_upload(self):
        workflows = Path(__file__).resolve().parents[1] / ".github/workflows"
        release = yaml.safe_load((workflows / "release-central.yml").read_text(encoding="utf-8"))
        jobs = release["jobs"]
        self.assertNotIn("github-release", jobs)
        validation = jobs["release_validation"]
        origin, = [s for s in validation["steps"] if s.get("id") == "origin"]
        self.assertIn("release-provenance.mjs", origin["run"])
        self.assertEqual(origin["env"]["EXPECTED_SHA"], "${{ inputs.expected_sha }}")
        self.assertEqual(validation["permissions"]["pull-requests"], "read")
        self.assertEqual(jobs["release"]["needs"], "release_validation")
        self.assertEqual(jobs["finalize"]["uses"], "./.github/workflows/finalize-release.yml")
        self.assertIn("upload", jobs["finalize"]["needs"])
        self.assertIn("publishing_type == 'AUTOMATIC'", jobs["finalize"]["if"])
        self.assertIn("dry_run == 'false'", jobs["finalize"]["if"])
        steps = jobs["upload"]["steps"]
        ids = [s.get("id") for s in steps]
        self.assertLess(ids.index("upload"), ids.index("receipt"))
        self.assertLess(ids.index("receipt"), ids.index("save_receipt"))
        self.assertLess(ids.index("prepare"), ids.index("reserve"))
        self.assertIn("receipt_id", jobs["seal"]["name"])
        self.assertIn("receipt_digest", jobs["seal"]["name"])
        self.assertIn("seal", jobs["finalize"]["needs"])
        guard = jobs["release"]["steps"][0]
        self.assertEqual(guard["id"], "validated")
        self.assertEqual(guard["env"]["VALIDATED_ATTEMPT"], "${{ needs.release_validation.outputs.validated_attempt }}")
        self.assertNotIn("if", guard)

    def test_resume_only_verifies_and_announces(self):
        workflow = Path(__file__).resolve().parents[1] / ".github/workflows/finalize-release.yml"
        config = yaml.safe_load(workflow.read_text(encoding="utf-8"))
        self.assertEqual(set(config[True]), {"workflow_call", "workflow_dispatch"})
        self.assertEqual(set(config[True]["workflow_dispatch"]["inputs"]), {"source_run", "source_attempt"})
        jobs = config["jobs"]
        self.assertEqual(set(jobs), {"verify", "announce"})
        for forbidden in ("secrets.", "reserve-upload", "publisher/upload", "environment:", "signingKey"):
            self.assertNotIn(forbidden, workflow.read_text(encoding="utf-8"))
        self.assertIn("refs/heads/main", jobs["verify"]["if"])
        self.assertEqual(jobs["verify"]["permissions"], {"actions": "read", "contents": "read"})
        self.assertEqual(jobs["announce"]["needs"], "verify")
        self.assertNotIn("if", jobs["announce"])
        self.assertEqual(jobs["announce"]["permissions"]["contents"], "write")
        for job in jobs.values():
            for step in job["steps"]:
                self.assertFalse(step.get("continue-on-error"))
        verify = jobs["verify"]["steps"]
        ids = [s.get("id") for s in verify]
        self.assertLess(ids.index("evidence"), ids.index("consumers"))
        self.assertNotIn("if", verify[ids.index("consumers")])
        self.assertNotIn("GH_TOKEN", verify[ids.index("consumers")].get("env", {}))
        self.assertIn("release_receipt.py announce", str(jobs["announce"]["steps"]))

    def test_exact_payload_required_before_handoff(self):
        workflows = Path(__file__).resolve().parents[1] / ".github/workflows"
        def steps(file, job):
            return yaml.safe_load((workflows / (file + ".yml")).read_text(encoding="utf-8"))["jobs"][job]["steps"]
        build = steps("release-central", "release")
        verify, = [s for s in build if s.get("id") == "verify"]
        qualify, = [s for s in build if s.get("id") == "qualify"]
        save, = [s for s in build if s.get("name") == "Save Central bundle"]
        self.assertLess(build.index(verify), build.index(qualify))
        self.assertLess(build.index(qualify), build.index(save))
        self.assertEqual(qualify["if"], "inputs.historical_version == ''")
        self.assertEqual(qualify["env"]["BUNDLE_SHA256"], "${{ steps.verify.outputs.sha256 }}")
        self.assertIn("final_payload.py signed", qualify["run"])
        handoff, = [s for s in build if s.get("id") == "handoff"]
        self.assertLess(build.index(qualify), build.index(handoff))
        self.assertLess(build.index(handoff), build.index(save))
        self.assertNotIn("if", handoff)
        self.assertIn("final_payload.py handoff", handoff["run"])
        self.assertEqual(handoff["env"]["BUNDLE_SHA256"], qualify["env"]["BUNDLE_SHA256"])
        self.assertEqual(handoff["env"]["HISTORICAL_VERSION"], "${{ inputs.historical_version }}")
        self.assertFalse(handoff.get("continue-on-error"))
        self.assertNotIn("secrets.", str(qualify))
        self.assertFalse(qualify.get("continue-on-error"))
        rehearsal, = [s for s in steps("hazelcast-compatibility", "final-rehearsal")
                      if "final_payload.py rehearsal" in s.get("run", "")]
        self.assertNotIn("secrets.", str(rehearsal))
        self.assertFalse(rehearsal.get("continue-on-error"))

    @unittest.skipUnless(BASH, "Workflow commands require Bash")
    def test_handoff_commands(self):
        workflow = Path(__file__).resolve().parents[1] / ".github/workflows/release-central.yml"
        steps = yaml.safe_load(workflow.read_text(encoding="utf-8"))["jobs"]["release"]["steps"]
        command, = [s["run"] for s in steps if s.get("id") == "handoff"]
        # Execute the actual shell guard, replacing only the external tools.
        tools = """
        function git { echo candidate; }
        function sha256sum { echo verified; }
        function python3 {
          [[ "$*" == "-B scripts/final_payload.py handoff 0.57.0" ]] || exit 3
          echo ordinary
        }
        """
        for event, historical, outcome, expected in (
            ("push", "", "success", "ordinary"),
            ("workflow_dispatch", "", "success", "ordinary"),
            ("workflow_dispatch", "0.57.0", "skipped", "historical"),
            ("push", "0.57.0", "skipped", "blocked"),
            ("workflow_dispatch", "0.12.3", "skipped", "blocked"),
            ("workflow_dispatch", "", "skipped", "blocked"),
            ("push", "", "failure", "blocked"),
        ):
            with self.subTest(event=event, historical=historical, outcome=outcome):
                env = dict(os.environ, GITHUB_EVENT_NAME=event, HISTORICAL_VERSION=historical,
                           GITHUB_REF="refs/heads/main", SOURCE="pinned" if historical else "",
                           QUALIFIED=outcome, EXPECTED_SHA="candidate", RELEASE_VERSION="0.57.0",
                           BUNDLE_SHA256="verified", GITHUB_OUTPUT="/dev/null", GITHUB_RUN_ID="100", GITHUB_RUN_ATTEMPT="2")
                proc = subprocess.run([BASH, "-eo", "pipefail", "-c", tools + command], env=env,
                                      capture_output=True, text=True)
                self.assertEqual(proc.returncode == 0, expected != "blocked", proc.stderr)
                self.assertEqual(proc.stdout.strip(), "ordinary" if expected == "ordinary" else "")

    @unittest.skipUnless(BASH, "Workflow commands require Bash")
    def test_upload_only_rerun_cannot_reuse_previous_attempt(self):
        workflow = Path(__file__).resolve().parents[1] / ".github/workflows/release-central.yml"
        jobs = yaml.safe_load(workflow.read_text(encoding="utf-8"))["jobs"]
        steps = jobs["upload"]["steps"]
        guard, = [s for s in steps if s.get("id") == "check_attempt"]
        reserve, = [s for s in steps if s.get("id") == "reserve"]
        self.assertLess(steps.index(guard), steps.index(reserve))
        self.assertNotIn("if", guard)
        self.assertFalse(guard.get("continue-on-error"))
        self.assertEqual(guard["env"]["QUALIFIED_ATTEMPT"], "${{ needs.release.outputs.qualified_attempt }}")
        for previous in ("100-1", "100-2", ""):
            env = dict(os.environ, GITHUB_RUN_ID="100", GITHUB_RUN_ATTEMPT="2",
                       QUALIFIED_ATTEMPT=previous, VALIDATED_ATTEMPT=previous)
            self.assertEqual(subprocess.run([BASH, "-c", guard["run"]], env=env).returncode == 0, previous == "100-2")
            check = jobs["release"]["steps"][0]["run"]
            self.assertEqual(subprocess.run([BASH, "-c", check], env=env).returncode == 0, previous == "100-2")

    def test_testkit_proof_is_required_before_clean_only_for_current_candidates(self):
        workflows = Path(__file__).resolve().parents[1] / ".github/workflows"
        for file, job, condition, tools in (
            ("release-central", "release", "inputs.historical_version == ''", "release-tools/"),
            ("integration-tests", "integration-tests", "env.SUITE != 'published-consumer-smoke'", ""),
            ("hazelcast-compatibility", "hazelcast-compatibility", "true", ""),
        ):
            with self.subTest(workflow=file):
                config = yaml.safe_load((workflows / (file + ".yml")).read_text(encoding="utf-8"))
                steps = config["jobs"][job]["steps"]
                run, = [s for s in steps if s.get("id") == "testkit_suite"]
                verify, = [s for s in steps if s.get("id") == "testkit_proof"]
                save, = [s for s in steps if s.get("with", {}).get("name") == "testkit-container-proof"]
                self.assertLess(steps.index(run), steps.index(verify))
                self.assertLess(steps.index(verify), steps.index(save))
                self.assertIn("testkit-start", run["run"])
                self.assertIn(":toolkit-test:clean", run["run"])
                self.assertIn("--no-build-cache", run["run"])
                self.assertIn("hazelcast/hazelcast:5.7.0", run["env"]["HZ_TOOLKIT_TEST_IMAGE"])
                self.assertEqual(verify["env"]["HZ_TOOLKIT_TEST_IMAGE"], run["env"]["HZ_TOOLKIT_TEST_IMAGE"])
                self.assertIn(tools + "scripts/check_testkit_container.py", verify["run"])
                self.assertIn('--since "$RUNNER_TEMP/testkit-start"', verify["run"])
                self.assertIn('--report "$RUNNER_TEMP/testkit.json"', verify["run"])
                guard = "always() && steps.testkit_suite.outcome != 'skipped'"
                self.assertEqual(verify["if"], guard if condition == "true" else guard + " && " + condition)
                self.assertEqual(save["if"], "always() && steps.testkit_proof.outcome != 'skipped'")
                self.assertEqual(save["with"]["if-no-files-found"], "error")
                for step in (run, verify, save):
                    self.assertFalse(step.get("continue-on-error"))
                if job == "release":
                    historical, = [s for s in steps if s.get("if") == "inputs.historical_version != ''"
                                   and "./gradlew test " in s.get("run", "")]
                    self.assertEqual(run["if"], condition)
                    self.assertNotIn("toolkit-test", historical["run"])
                    self.assertNotIn("HZ_TOOLKIT_TEST_IMAGE", historical.get("env", {}))
                    bundle, = [s for s in steps if "collectCentralAggregateBundle" in s.get("run", "")]
                    self.assertLess(steps.index(save), steps.index(bundle))
                    self.assertNotIn("if", bundle)

    def test_release_candidate_fixtures(self):
        # Interpret just the two reviewed branch guards. Execute the actual proof
        # command against disposable candidate trees, never Gradle or signing.
        scripts = Path(__file__).resolve().parent
        workflow = scripts.parent / ".github/workflows/release-central.yml"
        steps = yaml.safe_load(workflow.read_text(encoding="utf-8"))["jobs"]["release"]["steps"]
        tests = [s for s in steps if "./gradlew " in s.get("run", "") and " test " in s["run"]]
        proof, = [s for s in steps if s.get("id") == "testkit_proof"]
        for event, inputs, has_xml, expected in (
            ("workflow_dispatch", {"historical_version": ""}, True, "pass"),
            ("push", {}, True, "pass"),
            ("workflow_dispatch", {"historical_version": "0.12.3"}, False, "historical"),
            ("workflow_dispatch", {"historical_version": ""}, False, "failure"),
        ):
            with self.subTest(event=event, inputs=inputs, xml=has_xml), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                historical = bool(inputs.get("historical_version"))
                guards = {"inputs.historical_version == ''": not historical,
                          "inputs.historical_version != ''": historical}
                selected, = [step for step in tests if guards[step["if"]]]
                if selected.get("id") != "testkit_suite":
                    self.assertEqual(expected, "historical")
                    self.assertFalse((root / "toolkit-test").exists())
                    self.assertNotIn("toolkit-test", selected["run"])
                    continue
                self.assertTrue(guards[proof["if"].split(" && ")[-1]])
                tools = root / "release-tools/scripts"
                tools.mkdir(parents=True)
                shutil.copyfile(scripts / "check_testkit_container.py", tools / "check_testkit_container.py")
                marker = root / "testkit-start"
                marker.touch()
                os.utime(marker, (1_600_000_000, 1_600_000_000))
                if has_xml:
                    reports = root / "toolkit-test/build/test-results/test"
                    reports.mkdir(parents=True)
                    suite = "io.github.javaquasar.hazelcast.toolkit.test.HazelcastTestClusterTest"
                    (reports / "TEST-kit.xml").write_text(
                        f'<testsuite name="{suite}" tests="1" failures="0" errors="0" skipped="0">'
                        f'<testcase classname="{suite}" name="containerUsesMappedAddressAndSingleMemberRouting()"/>'
                        '</testsuite>', encoding="utf-8")
                command = shlex.split(proof["run"].replace("\\\n", " ").replace("$RUNNER_TEMP", "."))
                self.assertEqual(command[0], "python3")
                proc = subprocess.run([sys.executable, *command[1:]], cwd=root, capture_output=True,
                                      env={**os.environ, **proof["env"]}, text=True)
                self.assertEqual(proc.returncode, 0 if expected == "pass" else 1, proc.stderr)
                self.assertEqual(json.loads((root / "testkit.json").read_text())["outcome"], expected)

    def test_release_tooling_runs_the_python_suite(self):
        workflow = Path(__file__).resolve().parents[1] / ".github/workflows/release-tooling.yml"
        steps = yaml.safe_load(workflow.read_text(encoding="utf-8"))["jobs"]["test"]["steps"]
        self.assertTrue(any("unittest discover -s scripts" in step.get("run", "") for step in steps))

    def test_only_the_verified_and_reserved_bundle_can_be_uploaded(self):
        workflow = Path(__file__).resolve().parents[1] / ".github/workflows/release-central.yml"
        jobs = yaml.safe_load(workflow.read_text(encoding="utf-8"))["jobs"]
        build, upload = jobs["release"], jobs["upload"]
        self.assertEqual(set(upload["needs"]), {"release_validation", "release"})
        self.assertEqual(upload["if"], "success() && needs.release_validation.outputs.dry_run == 'false'"
                         " && needs.release.outputs.sha256 != ''")
        self.assertEqual(build["outputs"]["sha256"], "${{ steps.verify.outputs.sha256 }}")
        verify, = [step for step in build["steps"] if step.get("id") == "verify"]
        self.assertIn("release-tools/scripts/verify_bundle.py", verify["run"])
        save, = [step for step in build["steps"] if step.get("with", {}).get("name") == build["outputs"]["artifact"]]
        self.assertLess(build["steps"].index(verify), build["steps"].index(save))
        self.assertNotIn("*", save["with"]["path"])

        steps = upload["steps"]
        download, = [s for s in steps if s.get("uses", "").startswith("actions/download-artifact@")]
        self.assertEqual(download["with"]["name"], "${{ needs.release.outputs.artifact }}")
        reserve, = [s for s in steps if s.get("id") == "reserve"]
        self.assertEqual(reserve["run"], "node scripts/reserve-upload.mjs")
        self.assertEqual(reserve["env"]["BUNDLE_SHA256"], "${{ needs.release.outputs.sha256 }}")
        post, = [s for s in steps if "/publisher/upload" in s.get("run", "")]
        self.assertLess(steps.index(download), steps.index(reserve))
        self.assertLess(steps.index(reserve), steps.index(post))
        self.assertEqual(post["if"], "success() && steps.reserve.outcome == 'success'"
                         " && needs.release_validation.outputs.dry_run == 'false'")
        for step in (verify, save, download, reserve):
            self.assertNotIn("if", step)
            self.assertFalse(step.get("continue-on-error"))
