import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from xml.etree import ElementTree as ET

from check_meter_tests import main, require_suite


PACKAGE = "io.github.javaquasar.hazelcast.toolkit"
CONTRACT = f"{PACKAGE}.metrics.test.MeterContractTest"
BINDER = f"{PACKAGE}.metrics.spring.HazelcastNearCacheMetricsBinderTest"
TAGGED_CASES = (
    "invalidClientId[null]", "invalidClientId[empty]", "invalidClientId[leading-space]",
    "invalidClientId[trailing-space]", "invalidClientId[uppercase]", "invalidClientId[leading-digit]",
    "invalidClientId[underscore]", "invalidClientId[dot]", "invalidClientId[33-characters]",
    "taggedRegistration[orders-first]", "taggedRegistration[catalog-first]",
    "taggedConstructorsAccept32CharacterClientId",
)


class MeterChecksTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.module = self.root / "toolkit-metrics-spring"
        self.report = self.module / f"build/test-results/test/TEST-{CONTRACT}.xml"

    def suite(self, owner, *cases):
        suite = ET.Element("testsuite", name=owner, tests=str(len(cases)), skipped="0", errors="0", failures="0",
                           timestamp="2026-01-01T00:00:00.000Z", hostname="fixture", time="0.012")
        ET.SubElement(suite, "properties")
        for name in cases:
            ET.SubElement(suite, "testcase", name=name, classname=owner, time="0.004")
        ET.SubElement(suite, "system-out")
        ET.SubElement(suite, "system-err")
        return suite

    def write(self, suite, report=None):
        report = self.report if report is None else report
        report.parent.mkdir(parents=True, exist_ok=True)
        ET.ElementTree(suite).write(report, encoding="UTF-8", xml_declaration=True)

    @patch("check_meter_tests.require_suite")
    def test_requires_optional_core_coverage_on_every_starter(self, check):
        main()
        suites = {(call.args[0].name, call.args[1]): call.args[2:] for call in check.call_args_list}
        binder = suites["toolkit-metrics-spring", BINDER]
        for case in (*TAGGED_CASES, "replacement[true]", "replacement[false]"):
            self.assertIn(case, binder)
        self.assertIn("renamePreservesCountButBreaksQueries", suites["toolkit-metrics-spring", CONTRACT])
        self.assertIn("bothOutagesRecoverTheOriginalProxiesListenersAndIndependentMeters",
                      suites["toolkit-spring-boot3", f"{PACKAGE}.boot3.Boot3MultiClusterBindingsTest"])
        self.assertIn("secondRegistrationFailureRollsBackFirstAndAllowsRetry",
                      suites["toolkit-spring-boot3", f"{PACKAGE}.boot3.Boot3MultiClusterValidationTest"])
        for boot in (2, 3, 4):
            with self.subTest(boot=boot):
                module = f"toolkit-spring-boot{boot}"
                config = f"{PACKAGE}.springboot{boot}.config"
                starter = f"{PACKAGE}.boot{boot}"
                self.assertIn("publishesHibernateAndNearCacheMetersAndAutoRegistersRuntimeCaches",
                              suites[module, f"{starter}.Boot{boot}MetricsIntegrationTest"])
                self.assertIn("reflectiveStatisticsMetersPreserveInventoryAndReadings",
                              suites[module, f"{starter}.Boot{boot}HibernateMetricsContractTest"])
                optional = suites[module, f"{config}.Boot{boot}OptionalCacheMetricsTest"]
                self.assertIn("missingAdapterKeepsDefaultJCacheManagerWithoutNativeFallback", optional)
                self.assertIn("diagnosticsBackOffWithoutJCacheManager", optional)
                self.assertIn("diagnosticsSeeStarterCreatedManager", optional)
                self.assertIn("diagnosticsAcceptApplicationManager", optional)
                self.assertIn("excludingJCacheWithApiDoesNotSwitchToIMapOnly", optional)
                self.assertEqual(boot != 4, "diagnosticsHonorToolkitExclusions" in optional)
                self.assertIn("defaultClientExposesLiveIMapMetricsWithoutJCache", optional)
                self.assertIn("nativeModeExposesLiveMetricsWithAndWithoutJCache", optional)
                self.assertIn("backsOffByConcreteTypeUnderAnotherNameWithOrWithoutApi", optional)
                methods = suites[module, f"{config}.Boot{boot}AutoConfigurationConditionTest"]
                self.assertIn("diagnosticsRequireAnInstanceAndRespectUserController", methods)
                self.assertEqual(boot == 3, "diagnosticsCompanionRequiresSingleClientEvenWithBothBeans" in methods)
                self.assertEqual(boot != 4, "diagnosticFactoryRetainsDirectCallWithoutRegisteringTwice" in methods)
                for method in ("clientModeStartsWithoutMicrometerCore",
                               "diagnosticControllerWorksWithoutMicrometerCore",
                               "clientNearCacheMetricsBinderRequiresExplicitOptIn",
                               "clientNearCacheMetricsBinderBacksOffForUserBinder"):
                    self.assertIn(method, methods)

    def test_accepts_real_junit_shape_and_unrelated_passing_cases(self):
        self.write(self.suite(CONTRACT, "live()", "replacement[false]", "extra()", "[1] x=true", "[1] x=true"))
        require_suite(self.module, CONTRACT, "live", "replacement[false]")

    def test_requires_exact_module_task_and_filename(self):
        suite = self.suite(CONTRACT, "live()")
        for path in (self.root / "toolkit-spring-boot3/build/test-results/test" / self.report.name,
                     self.module / "build/test-results/httpTest" / self.report.name,
                     self.report.with_name("TEST-substitute.MeterContractTest.xml")):
            self.write(suite, path)
        with self.assertRaisesRegex(ValueError, "missing JUnit report"):
            require_suite(self.module, CONTRACT, "live")
        self.write(suite)
        require_suite(self.module, CONTRACT, "live")

    def test_rejects_substituted_suite_or_testcase_owner(self):
        suite = self.suite(CONTRACT, "live()")
        suite.set("name", "substitute.MeterContractTest")
        self.write(suite)
        with self.assertRaisesRegex(ValueError, "expected testsuite"):
            require_suite(self.module, CONTRACT, "live")
        suite.set("name", CONTRACT)
        case = suite.find("testcase")
        case.set("classname", "substitute.MeterContractTest")
        self.write(suite)
        with self.assertRaisesRegex(ValueError, "expected testcase owner.*substitute"):
            require_suite(self.module, CONTRACT, "live")
        del case.attrib["classname"]
        self.write(suite)
        with self.assertRaisesRegex(ValueError, "expected testcase owner"):
            require_suite(self.module, CONTRACT, "live")

    def test_rejects_duplicate_required_cases_even_with_correct_count(self):
        for names, required in ((("live()", "live"), "live"),
                                (("replacement[false]", "replacement[false]"), "replacement[false]")):
            with self.subTest(required=required):
                self.write(self.suite(CONTRACT, *names))
                with self.assertRaisesRegex(ValueError, "duplicate scenarios"):
                    require_suite(self.module, CONTRACT, required)

    def test_requires_each_tagged_case_independently(self):
        report = self.report.with_name(f"TEST-{BINDER}.xml")
        self.write(self.suite(BINDER, *TAGGED_CASES, "extra()"), report)
        require_suite(self.module, BINDER, *TAGGED_CASES)
        for missing in TAGGED_CASES:
            with self.subTest(missing=missing):
                substitute = f"{missing}()" if missing.endswith("]") else "unrelated()"
                self.write(self.suite(BINDER, *(case for case in TAGGED_CASES if case != missing), substitute), report)
                with self.assertRaisesRegex(ValueError, "missing") as exc:
                    require_suite(self.module, BINDER, *TAGGED_CASES)
                self.assertIn(repr(missing), str(exc.exception))

    def test_rejects_incorrect_counts_and_nonpassing_outcomes(self):
        for key in ("tests", "skipped", "failures", "errors"):
            with self.subTest(count=key):
                suite = self.suite(CONTRACT, "live()", "extra()")
                suite.set(key, "1")
                self.write(suite)
                with self.assertRaisesRegex(ValueError, "testcase count" if key == "tests" else f"suite {key}"):
                    require_suite(self.module, CONTRACT, "live")
        for tag in ("skipped", "failure", "error"):
            with self.subTest(outcome=tag):
                suite = self.suite(CONTRACT, "live()", "extra()")
                ET.SubElement(suite.find("testcase"), tag)
                self.write(suite)
                with self.assertRaisesRegex(ValueError, f"testcase.*{tag}"):
                    require_suite(self.module, CONTRACT, "live")


if __name__ == "__main__":
    unittest.main()
