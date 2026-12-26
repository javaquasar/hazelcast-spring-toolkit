import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

from check_http_tests import check_suite


class HttpChecksTest(unittest.TestCase):
    def test_requires_each_scenario_once(self):
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            report = folder / "TEST-example.Contract.xml"

            def check():
                check_suite(folder, "example.Contract", {"ready", "hidden"})

            with self.assertRaises(ValueError):
                check()
            suite = ET.Element("testsuite", name="example.Contract", tests="0",
                               skipped="0", errors="0", failures="0")

            def reject():
                ET.ElementTree(suite).write(report)
                with self.assertRaises(ValueError):
                    check()

            reject()
            ET.SubElement(suite, "testcase", name="ready()")
            suite.set("tests", "1")
            reject()
            case = ET.SubElement(suite, "testcase", name="ready()")
            suite.set("tests", "2")
            reject()
            case.set("name", "hidden()")
            ET.ElementTree(suite).write(report)
            check()
            for tag in ("failure", "error", "skipped"):
                marker = ET.SubElement(case, tag)
                reject()
                case.remove(marker)
            suite.set("tests", "3")
            ET.SubElement(suite, "testcase", name="ready()")
            reject()


if __name__ == "__main__":
    unittest.main()
