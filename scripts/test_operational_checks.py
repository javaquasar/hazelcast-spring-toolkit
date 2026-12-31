import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from xml.etree import ElementTree as ET

from check_operational_tests import main
from junit_contract import require_suite


class OperationalChecksTest(unittest.TestCase):
    @patch("check_operational_tests.require_suite")
    def test_requires_shared_and_line_specific_diagnostics(self, check):
        main()
        self.assertEqual(4, check.call_count)
        for boot, call in enumerate(check.call_args_list[:3], 2):
            module, suite, *cases = call.args
            self.assertEqual(f"toolkit-spring-boot{boot}", module.name)
            self.assertEqual(f"io.github.javaquasar.hazelcast.toolkit.springboot{boot}.config."
                             "StartupPropertyDiagnosticsTest", suite)
            self.assertIn("diagnosticsSkipOpaqueSourcesAndOnlyProbeKnownKeys(CapturedOutput)", cases)
            self.assertIn("warningContractRejectsHiddenValues", cases)
            self.assertIn("invalidEffectiveSeedKeepsItsIndexedPath", cases)
            self.assertEqual(boot == 3, "explicitTwoClientStartupDoesNotWarn" in cases)
            self.assertEqual(boot == 4, "generatedDefinitionShapeStillWarnsBeforeItsSupplier" in cases)

    @patch("check_operational_tests.require_suite")
    def test_requires_both_interrupted_read_controls(self, check):
        main()
        module, suite, *required = check.call_args_list[-1].args
        self.assertEqual("toolkit-spring-boot3", module.name)
        self.assertEqual("io.github.javaquasar.hazelcast.toolkit.springboot3.actuator."
                         "HazelcastToolkitHealthIndicatorTest", suite)
        self.assertCountEqual(["reconnectAllowsNewReadButInvalidatesOverlappingRead",
                               "reconnectDuringSocketInspectionRejectsOnlyTheInterruptedRead"], required)
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work) / "build/test-results/test"
            folder.mkdir(parents=True)
            report = folder / f"TEST-{suite}.xml"
            for name in required:
                root = ET.Element("testsuite", name=suite, tests="2", errors="0", failures="0", skipped="0")
                for method in required:
                    case = ET.SubElement(root, "testcase", name=method + "()", classname=suite)
                    if method == name:
                        target = case
                ET.ElementTree(root).write(report)
                require_suite(Path(work), suite, *required)
                target.set("name", "other()")
                ET.ElementTree(root).write(report)
                with self.assertRaisesRegex(ValueError, "missing.*" + name):
                    require_suite(Path(work), suite, *required)
                target.set("name", name + "()")
                ET.SubElement(target, "skipped")
                ET.ElementTree(root).write(report)
                with self.assertRaisesRegex(ValueError, "testcase.*skipped"):
                    require_suite(Path(work), suite, *required)


if __name__ == "__main__":
    unittest.main()
