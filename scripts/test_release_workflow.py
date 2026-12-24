"""Keep release job dependencies and step conditions fail-closed."""
from pathlib import Path
import unittest

import yaml


class ReleaseWorkflowTest(unittest.TestCase):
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
