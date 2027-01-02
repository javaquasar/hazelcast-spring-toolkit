import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET
from zipfile import ZipFile

from api_findings import normalize


ROOT = Path(__file__).resolve().parents[1]
PILOT = ROOT / "build" / "api-pilot"
JAPICMP = Path(os.environ.get("JAPICMP_JAR", PILOT / "japicmp.jar")).resolve()

SIBLING = """package sibling;
public class Base {
    static { if (true) throw new AssertionError("must not initialize Base"); }
    protected void route(String[] values) {}
    public void same(int[][] values) {}
    private void local(String value) {}
    public interface Contract {
        default void publish(String value) {}
        static void helper(String value) {}
    }
}
"""

CHILD = """package pilot;
public class Child extends sibling.Base implements sibling.Base.Contract {
    static { if (true) throw new AssertionError("must not initialize Child"); }
    // additions
}
"""
ADDITIONS = """
    public void route(Integer value) {}
    public void publish(Integer value) {}
    public void helper(Integer value) {}
    public void local(Integer value) {}
    @Override public void same(int[][] values) {}
"""

OLD = """package pilot;
public class Api implements Contract<String> {
    @Deprecated(since="1") public void annotated() {}
    public Api(String value) {}
    public void send(String value) {}
    private void send(int[][] value) {}
    public java.util.List<java.util.List<String>> nested() { return null; }
    protected void hidden() {}
    @Deprecated public void legacy() {}
    public java.util.List<String> values() { return null; }
    public String get() { return ""; }
    public int count;
    public interface Parent { void call(String arg); }
    public interface Child extends Parent {}
    public static class Generic {
        public void take(java.util.List<String> arg) {}
    }
    public static class Covariant implements Getter {
        public String value() { return ""; }
    }
}
interface Contract<T> { T get(); }
interface Getter { Object value(); }
"""
NEW = """package pilot;
public class Api {
    @Deprecated(since="2") public void annotated() {}
    public Api(String value) {}
    protected Api(Integer value) {}
    public void send(String value) {}
    public void send(Integer value) {}
    public void send(int[][] value) {}
    public java.util.List<java.util.List<Integer>> nested() { return null; }
    public void first() {}
    public java.util.List<Integer> values() { return null; }
    public String get() { return ""; }
    public long count;
    public interface Parent { void call(String arg); }
    public interface Child extends Parent { void call(Integer arg); }
    public static class Generic {
        public void take(java.util.List<Integer> arg) {}
    }
    public static class Covariant implements Getter {
        public Object value() { return ""; }
    }
    public static class Added implements Receiver<String> {
        public void accept(String value) {}
    }
}
interface Receiver<T> { void accept(T value); }
interface Getter { Object value(); }
"""


def compile_jar(work, name, source, sibling=None):
    work.mkdir()
    java = work / (name + ".java")
    java.write_text(source, encoding="ascii")
    classes = work / "classes"
    subprocess.run(["javac", "--release", "17", "-classpath", str(sibling or work),
                    "-d", str(classes), str(java)], check=True)
    jar = work / "api.jar"
    with ZipFile(jar, "w") as archive:
        for entry in sorted(classes.rglob("*.class")):
            archive.write(entry, entry.relative_to(classes).as_posix())
    return jar


def compare(xml, old, new, sibling=None):
    args = ["java", "-jar", str(JAPICMP), "-a", "protected", "--include-synthetic",
            "--old", str(old), "--new", str(new), "--xml-file", str(xml),
            "--report-only-filename"]
    if sibling:
        args.extend(["--old-classpath", str(sibling), "--new-classpath", str(sibling)])
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL)
    return xml


def java_home():
    settings = subprocess.check_output(["java", "-XshowSettings:properties", "-version"],
                                       stderr=subprocess.STDOUT, text=True)
    return next(Path(line.split(" = ", 1)[1]) for line in settings.splitlines()
                if line.strip().startswith("java.home = "))


class RealReportTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        PILOT.parent.mkdir(exist_ok=True)
        temp = tempfile.TemporaryDirectory(prefix="api-findings-",
                                           dir=PILOT if PILOT.is_dir() else PILOT.parent)
        cls.addClassCleanup(temp.cleanup)
        cls.work = Path(temp.name)
        old = compile_jar(cls.work / "old", "Api", OLD)
        cls.new = compile_jar(cls.work / "new", "Api", NEW)
        cls.jdk = java_home()
        cls.changed = compare(cls.work / "changed.xml", old, cls.new)
        cls.identical = compare(cls.work / "identical.xml", old, old)
        cls.scratch = cls.work / "edited.xml"
        cls.result = normalize(cls.changed)
        cls.findings = cls.result["findings"]

    def test_same_annotation_status_different_values(self):
        edited = ET.parse(self.changed)
        value = edited.find(".//method[@name='annotated']//newElementValue")
        self.assertEqual(value.get("value"), "2")
        value.set("value", "3")
        edited.write(self.scratch)
        self.assertNotEqual(self.result, normalize(self.scratch))

    def test_inventory_and_identical_control(self):
        self.assertEqual(normalize(self.identical), {"types": 5, "findings": []})
        inventory = normalize(self.identical, include_names=True)["declarations"]
        self.assertIn("hidden:()V", inventory["pilot.Api"])
        self.assertIn("<init>:(Ljava/lang/String;)V", inventory["pilot.Api"])
        self.assertEqual(len(set(inventory)), 5)
        self.assertEqual(self.result["types"], 6)
        for finding in self.findings:
            for key in ("symbol", "descriptor", "category", "severity"):
                self.assertIsInstance(finding[key], str)
                self.assertTrue(finding[key])
            for key in ("binaryCompatible", "sourceCompatible"):
                self.assertIsInstance(finding[key], bool)

    def test_overloads_independent_of_severity_and_bridge(self):
        overloads = [(f["symbol"], f["descriptor"], f["severity"])
                     for f in self.findings if f["category"] == "overload"]
        self.assertEqual(overloads, [
            ("pilot.Api#<init>", "(Ljava/lang/Integer;)V", "review"),
            ("pilot.Api#send", "(Ljava/lang/Integer;)V", "review"),
            ("pilot.Api#send", "([[I)V", "review"),
            ("pilot.Api$Child#call", "(Ljava/lang/Integer;)V", "source"),
        ])
        added = [f for f in self.findings if f["symbol"] == "pilot.Api$Added#accept"]
        self.assertEqual(sorted(f["bridge"] for f in added), [False, True])

    def test_sibling_ancestors(self):
        sibling = compile_jar(self.work / "sibling jar", "Base", SIBLING)
        old = compile_jar(self.work / "before", "Child", CHILD, sibling)
        new = compile_jar(self.work / "after", "Child",
                          CHILD.replace("// additions", ADDITIONS), sibling)
        xml = compare(self.work / "child.xml", old, new, sibling)
        result = normalize(xml, candidate=new, classpath=[sibling], jdk=self.jdk)
        overloads = [f["symbol"] for f in result["findings"] if f["category"] == "overload"]
        self.assertEqual(overloads, ["pilot.Child#publish", "pilot.Child#route"])
        with self.assertRaisesRegex(ValueError, "sibling[./]Base"):
            normalize(xml, candidate=new, classpath=[], jdk=self.jdk)

    def test_reflection_preserves_local_results_and_skips_unchanged(self):
        self.assertEqual(normalize(self.changed, candidate=self.new, classpath=[], jdk=self.jdk),
                         self.result)
        self.assertEqual(normalize(self.identical, candidate=self.new, classpath=[],
                                   jdk=self.work / "absent-jdk"), normalize(self.identical))

    def test_reject_one_sided_inventory(self):
        for status, side in (("NEW", "old"), ("REMOVED", "new")):
            with self.subTest(status=status):
                tree = ET.parse(self.identical)
                for cls in tree.findall("classes/class"):
                    cls.set("changeStatus", status)
                tree.write(self.scratch)
                with self.assertRaisesRegex(ValueError, f"Empty {side}"):
                    normalize(self.scratch)

    def test_binary_changes(self):
        members = {f["symbol"]: f for f in self.findings}
        for name in ("hidden", "legacy", "get"):
            finding = members["pilot.Api#" + name]
            self.assertFalse(finding["binaryCompatible"])
            self.assertIn("METHOD_REMOVED", finding["changes"])
        self.assertTrue(members["pilot.Api#legacy"]["deprecated"])
        bridge = members["pilot.Api#get"]
        self.assertTrue(bridge["bridge"] and bridge["synthetic"])
        self.assertEqual(bridge["descriptor"], "()Ljava/lang/Object;")
        count = members["pilot.Api#count"]
        self.assertEqual((count["previousDescriptor"], count["descriptor"]), ("I", "J"))
        self.assertIn("INTERFACE_REMOVED", members["pilot.Api"]["changes"])

    def test_removed_bridge_can_share_a_descriptor_with_its_replacement(self):
        pair = [f for f in self.findings if f["symbol"] == "pilot.Api$Covariant#value"]
        self.assertEqual([(f["status"], f["bridge"]) for f in pair],
                         [("MODIFIED", False), ("REMOVED", True)])
        self.assertEqual(pair[0]["previousDescriptor"], "()Ljava/lang/String;")
        self.assertEqual(pair[0]["descriptor"], pair[1]["descriptor"])

    def test_generic_changes_with_unchanged_erasure(self):
        members = {f["symbol"]: f for f in self.findings}
        self.assertNotIn("pilot.Api$Generic", members)
        for name, kind in [("pilot.Api#values", "RETURN_TYPE"), ("pilot.Api$Generic#take", "PARAMETER")]:
            finding = members[name]
            self.assertTrue(finding["binaryCompatible"])
            self.assertFalse(finding["sourceCompatible"])
            self.assertIn(f"METHOD_{kind}_GENERICS_CHANGED", finding["changes"])
        nested = members["pilot.Api#nested"]
        self.assertTrue(nested["sourceCompatible"])
        self.assertEqual(nested["severity"], "review")
        self.assertIn("java.lang.Integer", str(nested["details"]))

    def test_stable_across_order_and_run_metadata(self):
        tree = ET.parse(self.changed)
        tree.getroot().set("creationTimestamp", "later")
        tree.getroot().set("newJar", "some-other-path")
        for node in tree.iter():
            if node.tag in {"classes", "methods", "constructors", "modifiers", "compatibilityChanges"}:
                node[:] = reversed(node)
            if "newLineNumber" in node.attrib:
                node.set("newLineNumber", "500")
        tree.write(self.scratch)
        self.assertEqual(normalize(self.scratch), self.result)

    def test_reject_incomplete_reports(self):
        for data in ("", "<japicmp>", "<other/>"):
            self.scratch.write_text(data, encoding="ascii")
            with self.assertRaises(ValueError):
                normalize(self.scratch)
        for path, key, value in [
                (".", "onlyModifications", "true"),
                ("classes", None, None),
                (".//methods", "tag", "badMethods"),
                (".//method", "sourceCompatible", "unknown"),
                (".//method", "name", ""),
                (".//parameter", "type", ""),
                (".//returnType", "changeStatus", "UNKNOWN"),
                (".//compatibilityChange", "type", ""),
                (".//class", "binaryCompatible", "1")]:
            with self.subTest(path=path, key=key):
                tree = ET.parse(self.changed)
                element = tree.find(path)
                if key is None:
                    element.clear()
                elif key == "tag":
                    element.tag = value
                else:
                    element.set(key, value)
                tree.write(self.scratch)
                with self.assertRaises(ValueError):
                    normalize(self.scratch)

    def test_reject_duplicate_inventory(self):
        for path in ("classes", ".//methods"):
            with self.subTest(path=path):
                tree = ET.parse(self.changed)
                group = tree.find(path)
                group.append(group[0])
                tree.write(self.scratch)
                with self.assertRaises(ValueError):
                    normalize(self.scratch)


if __name__ == "__main__":
    unittest.main()
