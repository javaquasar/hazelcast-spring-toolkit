import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path
from xml.etree import ElementTree as ET

from check_meter_tests import main, require_suite


class MeterChecksTest(unittest.TestCase):
    @patch("check_meter_tests.require_suite")
    def test_requires_optional_core_coverage_on_every_starter(self, check):
        main()
        suites = {call.args[1]: call.args[2:] for call in check.call_args_list}
        self.assertIn("replacement[true]", suites["HazelcastNearCacheMetricsBinderTest"])
        self.assertIn("replacement[false]", suites["HazelcastNearCacheMetricsBinderTest"])
        self.assertIn("bothOutagesRecoverTheOriginalProxiesListenersAndIndependentMeters",
                      suites["Boot3MultiClusterBindingsTest"])
        self.assertIn("secondRegistrationFailureRollsBackFirstAndAllowsRetry",
                      suites["Boot3MultiClusterValidationTest"])
        for boot in (2, 3, 4):
            with self.subTest(boot=boot):
                optional = suites[f"Boot{boot}OptionalCacheMetricsTest"]
                self.assertIn("missingAdapterKeepsDefaultJCacheManagerWithoutNativeFallback", optional)
                self.assertIn("defaultClientExposesLiveIMapMetricsWithoutJCache", optional)
                self.assertIn("nativeModeExposesLiveMetricsWithAndWithoutJCache", optional)
                self.assertIn("backsOffByConcreteTypeUnderAnotherNameWithOrWithoutApi", optional)
                methods = suites[f"Boot{boot}AutoConfigurationConditionTest"]
                for method in ("clientModeStartsWithoutMicrometerCore",
                               "diagnosticControllerWorksWithoutMicrometerCore",
                               "clientNearCacheMetricsBinderRequiresExplicitOptIn",
                               "clientNearCacheMetricsBinderBacksOffForUserBinder"):
                    self.assertIn(method, methods)

    def test_requires_executed_contract_method(self):
        with tempfile.TemporaryDirectory() as work:
            module = Path(work)
            report = module / "build/test-results/test/TEST-example.Contract.xml"
            report.parent.mkdir(parents=True)
            with self.assertRaisesRegex(ValueError, "one JUnit report"):
                require_suite(module, "Contract", "live")
            suite = ET.Element("testsuite", name="example.Contract", tests="1", skipped="0", errors="0", failures="0")
            case = ET.SubElement(suite, "testcase", name="live()")
            ET.ElementTree(suite).write(report)
            require_suite(module, "Contract", "live")
            with self.assertRaisesRegex(ValueError, "missing"):
                require_suite(module, "Contract", "other")
            suite.set("tests", "2")
            second = ET.SubElement(suite, "testcase", name="live()")
            ET.ElementTree(suite).write(report)
            with self.assertRaisesRegex(ValueError, "missing"):
                require_suite(module, "Contract", "live", "live[jcache]")
            second.set("name", "live[jcache]")
            ET.ElementTree(suite).write(report)
            require_suite(module, "Contract", "live", "live[jcache]")
            suite.remove(second)
            suite.set("tests", "1")
            for tag in ("skipped", "failure", "error"):
                flag = ET.SubElement(case, tag)
                ET.ElementTree(suite).write(report)
                with self.assertRaisesRegex(ValueError, "skipped or failed"):
                    require_suite(module, "Contract", "live")
                case.remove(flag)


if __name__ == "__main__":
    unittest.main()
