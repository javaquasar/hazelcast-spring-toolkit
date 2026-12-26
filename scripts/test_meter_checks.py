import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

from check_meter_tests import require_suite


class MeterChecksTest(unittest.TestCase):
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
