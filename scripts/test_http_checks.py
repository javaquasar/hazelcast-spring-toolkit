import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

import check_http_tests as checker


PACKAGE = "io.github.javaquasar.hazelcast.toolkit.http"
SUMMARY = "SummaryHttpTest"
HEALTH = "HealthHttpTest"
NEW_HEALTH_CASES = (
    "disconnectAndReconnectDuringMembershipReadInvalidatesReadiness",
    "disconnectAndReconnectDuringMembershipReadInvalidatesSummary",
    "connectedEventAloneDoesNotInvalidateMembershipRead",
    "healthReadsArePassiveAndRejectDistributedObjectAccess",
    "healthDetailsRejectUnexpectedVisibleAndHiddenFields",
)


class HttpChecksTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)

    def folder(self, boot=3, task="httpTest"):
        return self.root / f"toolkit-spring-boot{boot}" / "build" / "test-results" / task

    def suite(self, name=SUMMARY):
        owner = f"{PACKAGE}.{name}"
        scenarios = checker.SCENARIOS[name]
        if name == HEALTH:
            scenarios = scenarios.union(NEW_HEALTH_CASES)
        suite = ET.Element("testsuite", name=owner, tests=str(len(scenarios)), skipped="0",
                           errors="0", failures="0")
        for scenario in sorted(scenarios):
            ET.SubElement(suite, "testcase", name=f"{scenario}()", classname=owner, time="0.1")
        return suite

    def write(self, suite, name=SUMMARY, boot=3, task="httpTest"):
        folder = self.folder(boot, task)
        folder.mkdir(parents=True, exist_ok=True)
        ET.ElementTree(suite).write(folder / f"TEST-{PACKAGE}.{name}.xml", encoding="UTF-8")

    def check(self, name=SUMMARY):
        return checker.check_suite(self.folder(), f"{PACKAGE}.{name}", checker.SCENARIOS[name])

    def test_allows_unrelated_passing_cases_and_distinct_parameterized_names(self):
        suite = self.suite()
        for name in ("extra()", "probe(String)[1]", "probe(String)[2]"):
            ET.SubElement(suite, "testcase", name=name, classname=suite.get("name"))
        suite.set("tests", str(len(suite)))
        self.write(suite)
        self.assertEqual(len(suite), self.check())

    def test_requires_expected_module_task_and_report_file(self):
        for boot in (2, 3, 4):
            for name in (SUMMARY, HEALTH):
                self.write(self.suite(name), name, boot)
        self.assertEqual(6, len(list(checker.check_reports(self.root))))
        report_name = f"TEST-{PACKAGE}.{SUMMARY}.xml"
        report = self.folder() / report_name
        for folder, filename in ((self.folder(9), report_name), (self.folder(task="test"), report_name),
                                 (self.folder(), f"TEST-{SUMMARY}.xml")):
            with self.subTest(folder=folder, filename=filename):
                folder.mkdir(parents=True, exist_ok=True)
                moved = report.rename(folder / filename)
                with self.assertRaisesRegex(ValueError, r"toolkit-spring-boot3.*httpTest.*missing JUnit report"):
                    list(checker.check_reports(self.root))
                moved.rename(report)

    def test_rejects_substituted_suite_package(self):
        suite = self.suite()
        suite.set("name", f"other.package.{SUMMARY}")
        self.write(suite)
        with self.assertRaisesRegex(ValueError, "unexpected suite"):
            self.check()

    def test_rejects_substituted_testcase_class_with_valid_method_name(self):
        suite = self.suite()
        suite[0].set("classname", f"other.package.{SUMMARY}")
        self.write(suite)
        with self.assertRaisesRegex(ValueError, "unexpected testcase owner"):
            self.check()

    def test_requires_testcase_name_and_owner_attributes(self):
        for attribute, message in (("name", "missing testcase name"), ("classname", "unexpected testcase owner")):
            with self.subTest(attribute=attribute):
                suite = self.suite()
                del suite[0].attrib[attribute]
                self.write(suite)
                with self.assertRaisesRegex(ValueError, message):
                    self.check()

    def test_rejects_duplicate_required_case_even_with_adjusted_total(self):
        suite = self.suite()
        ET.SubElement(suite, "testcase", attrib=dict(suite[0].attrib))
        suite[-1].set("name", suite[-1].get("name").removesuffix("()"))
        suite.set("tests", str(len(suite)))
        self.write(suite)
        with self.assertRaisesRegex(ValueError, "duplicate scenarios"):
            self.check()

    def test_requires_each_new_case_even_with_a_passing_substitute(self):
        for name in NEW_HEALTH_CASES:
            with self.subTest(name=name):
                suite = self.suite(HEALTH)
                case = next(case for case in suite if case.get("name") == f"{name}()")
                case.set("name", "unrelatedPassingCase()")
                self.write(suite, HEALTH)
                with self.assertRaisesRegex(ValueError, f"missing .*{name}"):
                    self.check(HEALTH)

    def test_rejects_missing_or_incorrect_counts(self):
        for count in (None, "0", "not-a-number"):
            with self.subTest(count=count):
                suite = self.suite()
                if count is None:
                    del suite.attrib["tests"]
                else:
                    suite.set("tests", count)
                self.write(suite)
                with self.assertRaisesRegex(ValueError, "testcase count"):
                    self.check()

    def test_rejects_outcomes_even_if_the_suite_or_the_case_looks_passing(self):
        for tag, count in (("failure", "failures"), ("error", "errors"), ("skipped", "skipped")):
            with self.subTest(tag=tag):
                suite = self.suite()
                ET.SubElement(suite[0], tag)
                self.write(suite)
                with self.assertRaisesRegex(ValueError, f"testcase.*{tag}"):
                    self.check()

                suite = self.suite()
                suite.set(count, "1")
                self.write(suite)
                with self.assertRaisesRegex(ValueError, f"suite.*{count}"):
                    self.check()


if __name__ == "__main__":
    unittest.main()
