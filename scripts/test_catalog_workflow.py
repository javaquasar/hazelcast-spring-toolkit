"""Keep the two Native Image jobs and their evidence tied to the same checkout."""
from pathlib import Path
import unittest

import yaml


class CatalogWorkflow(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        path = Path(__file__).resolve().parents[1] / ".github/workflows/hazelcast-compatibility.yml"
        cls.workflow = yaml.safe_load(path.read_text(encoding="utf-8"))
        cls.build = cls.workflow["jobs"]["catalog-native"]
        cls.compare = cls.workflow["jobs"]["catalog-compare"]

    def test_assessment_uses_same_attempt_and_full_history(self):
        steps = self.workflow["jobs"]["final-rehearsal"]["steps"]
        self.assertEqual(steps[0]["with"]["fetch-depth"], 0)
        invocation, = [s for s in steps if "stage_d_assessment.py" in s.get("run", "")]
        self.assertEqual(invocation["shell"], "bash")
        self.assertIn('"$EXPECTED_SHA" "${version%-SNAPSHOT}" "$POLICY_RUN"', invocation["run"])
        self.assertIn("scripts/*stage_d_assessment.py", self.workflow[True]["pull_request"]["paths"])

    def test_isolated_slots_on_staged_head(self):
        filters = self.workflow[True]["pull_request"]["paths"]
        self.assertIn("scripts/*direct_api.py", filters)
        for directory in ("boot4-aot", "boot4-native-client", "boot4-native-support"):
            self.assertIn(f"experiments/{directory}/**", filters)
        self.assertEqual(self.build["needs"], "stage")
        self.assertEqual(self.build["strategy"], {"fail-fast": False, "matrix": {"slot": ["A", "B"]}})
        self.assertEqual(self.build["env"]["BUILD_SLOT"], "${{ matrix.slot }}")
        self.assertEqual(self.build["env"]["STAGE_JDK"], "${{ needs.stage.outputs.java_runtime }}")
        self.assertEqual(self.workflow["jobs"]["stage"]["outputs"]["java_runtime"],
                         "${{ steps.inventory.outputs.java_runtime }}")
        for job in (self.build, self.compare):
            self.assertEqual(job["env"]["CANDIDATE_SHA"], "${{ github.event.pull_request.head.sha || github.sha }}")
            self.assertEqual(job["env"]["STAGE_DIGEST"], "${{ needs.stage.outputs.digest }}")
            checkout, = [s for s in job["steps"] if s.get("uses", "").startswith("actions/checkout@")]
            self.assertEqual(checkout["with"]["ref"], "${{ env.CANDIDATE_SHA }}")
            self.assertFalse(checkout["with"]["persist-credentials"])
        commands = "\n".join(s.get("run", "") for s in self.build["steps"])
        self.assertIn('echo "$STAGE_DIGEST  build/consumer-manifest.json" | sha256sum --check', commands)
        self.assertIn("--no-build-cache --rerun-tasks clean verifyEvidence", commands)

    def test_aggregate_requires_both_current_attempt_reports(self):
        self.assertEqual(set(self.compare["needs"]), {"stage", "catalog-native"})
        self.assertEqual(self.compare["if"], "always()")
        self.assertEqual(self.compare["steps"][0]["run"], 'test "${{ needs.catalog-native.result }}" = success')
        upload, = [s for s in self.build["steps"] if s.get("uses", "").startswith("actions/upload-artifact@")]
        download, = [s for s in self.compare["steps"] if s.get("uses", "").startswith("actions/download-artifact@")]
        suffix = "-${{ github.run_id }}-${{ github.run_attempt }}"
        self.assertEqual(upload["with"]["name"], "catalog-${{ matrix.slot }}" + suffix)
        self.assertEqual(upload["with"]["if-no-files-found"], "error")
        self.assertEqual(download["with"]["pattern"], "catalog-*" + suffix)
        command = self.compare["steps"][-1]["run"]
        self.assertIn("evidence.py compare", command)
        for slot in ("A", "B"):
            self.assertIn("catalog-" + slot + "-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT", command)
