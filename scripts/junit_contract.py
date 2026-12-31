"""Named execution checks for Gradle JUnit XML from a specific module and task."""

from xml.etree import ElementTree as ET


def check_suite(folder, suite, required, *, unique=False):
    report = folder / f"TEST-{suite}.xml"
    if not report.is_file():
        raise ValueError(f"{report}: missing JUnit report")
    root = ET.parse(report).getroot()
    if root.tag != "testsuite" or root.get("name") != suite or root.find(".//testsuite") is not None:
        raise ValueError(f"{report}: unexpected suite; expected testsuite {suite}")
    cases = root.findall("testcase")
    if not cases or len(cases) != len(root.findall(".//testcase")) or root.get("tests") != str(len(cases)):
        raise ValueError(f"{report}: invalid testcase count; found {len(cases)} elements")
    for key in ("errors", "failures", "skipped"):
        if root.get(key) != "0":
            raise ValueError(f"{report}: suite {key} must be 0")

    methods = set()
    for case in cases:
        name = case.get("name", "")
        if not name.strip():
            raise ValueError(f"{report}: missing testcase name")
        if case.get("classname") != suite:
            raise ValueError(f"{report}: unexpected testcase owner {case.get('classname')!r} for {name}")
        for outcome in ("error", "failure", "skipped"):
            if case.find(f".//{outcome}") is not None:
                raise ValueError(f"{report}: testcase {name} has {outcome} outcome")
        method = name.removesuffix("()")
        key = method if method.isidentifier() else name  # Preserve parameterized display names.
        if key in methods and (unique or key in required):
            raise ValueError(f"{report}: duplicate scenarios: {name}")
        methods.add(key)
    if set(required) - methods:
        raise ValueError(f"{report}: missing {sorted(set(required) - methods)}")
    return len(cases)


def require_suite(module, suite, *required):
    count = check_suite(module / "build/test-results/test", suite, required)
    print(f"{module.name} {suite.rsplit('.', 1)[-1]}: {count} passed")
