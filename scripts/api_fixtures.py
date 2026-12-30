"""Java 17 consumer controls for the API compatibility report."""

import os
import subprocess
from pathlib import Path


def _run(tool: Path, *args, failure: str | None = None) -> None:
    result = subprocess.run([tool, *args], capture_output=True, text=True, errors="replace")
    if failure is None:
        passed = result.returncode == 0
    else:
        passed = result.returncode == 1 and failure in result.stderr
    if not passed:
        raise RuntimeError(
            f"{tool.name} {args}: expected {failure or 'success'}, got exit "
            f"{result.returncode}\n{result.stdout}{result.stderr}"
        )


def _compile(jdk: Path, source: Path, output: Path, cp: Path, failure=None) -> None:
    _run(jdk / "bin" / "javac", "--release", "17", "-proc:none", "-XDrawDiagnostics",
         "-classpath", cp, "-d", output, source, failure=failure)


def _jar(directory: Path, jdk: Path, name: str, declaration: str, cp: Path | None = None) -> Path:
    directory.mkdir()
    source = directory / f"{name}.java"
    source.write_text(f"package fixture; public class {name} {declaration}", encoding="utf-8")
    classes = directory / "classes"
    _compile(jdk, source, classes, cp or classes)
    jar = directory / f"{directory.name}.jar"
    _run(jdk / "bin" / "jar", f"-J-Djava.io.tmpdir={directory.resolve()}",
         "--create", "--file", jar, "-C", classes, ".")
    return jar


def _caller(work: Path, jdk: Path, old: Path | str, new: Path | str, name: str, call: str,
            diagnostic: str, linkage_error: str | None = None) -> None:
    directory = work / name
    directory.mkdir()
    source = directory / "Caller.java"
    source.write_text(
        "public class Caller extends fixture.Api {\n"
        f"    public static void main(String[] args) {{ {call} }}\n"
        "}\n", encoding="utf-8",
    )
    classes = directory / "old"
    _compile(jdk, source, classes, old)
    for api, error in ((old, None), (new, linkage_error)):
        _run(jdk / "bin" / "java", "-cp", f"{classes}{os.pathsep}{api}", "Caller",
             failure=error)
    _compile(jdk, source, directory / "new", new, diagnostic)


def _selection(work, jdk, old, new):
    source = work / "Selection.java"
    source.write_text("""
        public class Selection {
            public static void main(String[] args) {
                String actual = fixture.Api.send("value");
                if (!actual.equals(args[0])) throw new AssertionError(actual);
            }
        }
    """, encoding="utf-8")
    for lane, compile_api, run_api, expected in (
        ("control", old, old, "Object"),
        ("unchanged", None, new, "Object"),
        ("no-change", old, old, "Object"),
        ("rebuilt", new, new, "String"),
    ):
        classes = work / (lane if compile_api else "control")
        if compile_api:
            _compile(jdk, source, classes, compile_api)
        _run(jdk / "bin" / "java", "-cp", f"{classes}{os.pathsep}{run_api}", "Selection", expected)


def _expect(report: dict, member: str, **attributes) -> None:
    for item in report["findings"]:
        if member in item["symbol"] and all(item[key] == value for key, value in attributes.items()):
            return
    raise RuntimeError(f"Missing finding for {member} with {attributes}: {report}")


def _clean(report: dict, case: str) -> None:
    if report["types"] != 1 or report["findings"] != []:
        raise RuntimeError(f"Expected one unchanged API type for {case}: {report}")


def run_fixtures(work: Path, jdk: Path, compare) -> None:
    removals = """
        public static void ping() {}
        protected static void hook() {}
        @Deprecated public static void legacy() {}
    """
    stable = "public static void send(String value) {}"
    generic = "public static java.util.List<String> values() { return java.util.List.of(); }"
    original = removals + stable + generic

    def api(name, members):
        return _jar(work / name, jdk, "Api", f"{{ {members} }}")

    old = api("baseline", original + "private void internal() {}")
    removed = api("removed", stable + generic)
    for member in ("ping", "hook", "legacy"):
        _caller(work, jdk, old, removed, member, f"{member}();",
                "compiler.err.cant.resolve", "java.lang.NoSuchMethodError")
    binary = compare(old, removed, [], [])
    for member in ("ping", "hook", "legacy"):
        _expect(binary, member, binaryCompatible=False, sourceCompatible=False)

    _clean(compare(old, old, [], []), "identical JARs")
    private = api("private", original + "private void renamed() {}")
    _clean(compare(old, private, [], []), "private-only changes")

    changed = api("changed", removals + stable + "public static void send(Integer value) {}"
                  + generic.replace("String", "Integer"))
    _caller(work, jdk, old, changed, "send", "send(null);", "compiler.err.ref.ambiguous")
    _caller(work, jdk, old, changed, "values", "java.util.List<String> result = values();",
            "compiler.err.prob.found.req")
    source = compare(old, changed, [], [])
    _expect(source, "send", category="overload", binaryCompatible=True)
    _expect(source, "values", binaryCompatible=True, sourceCompatible=False)

    wide = 'public static String send(Object value) { return "Object"; }'
    narrow = 'public static String send(String value) { return "String"; }'
    single = api("single", wide)
    additional = api("additional", wide + narrow)
    _selection(work, jdk, single, additional)
    _expect(compare(single, additional, [], []), "send", category="overload",
            binaryCompatible=True, sourceCompatible=True)

    base = _jar(work / "base", jdk, "RequiredBase", "{ public static void send(String value) {} }")
    original_child = _jar(work / "original-child", jdk, "Api", "extends RequiredBase {}", base)
    overloaded = _jar(work / "overloaded", jdk, "Api",
                      "extends RequiredBase { public static void send(Integer value) {} }", base)
    _caller(work, jdk, f"{original_child}{os.pathsep}{base}", f"{overloaded}{os.pathsep}{base}",
            "inherited", "send(null);", "compiler.err.ref.ambiguous")
    _expect(compare(original_child, overloaded, [base], [base]), "send", category="overload")
    child = _jar(work / "child", jdk, "Child", "extends RequiredBase {}", base)
    _clean(compare(child, child, [base], [base]), "resolved superclass")
    # Keep both classpaths nonempty; the unrelated Api JAR cannot supply RequiredBase.
    for side, old_cp, new_cp in (("old", [old], [base]), ("new", [base], [old])):
        try:
            compare(child, child, old_cp, new_cp)
        except RuntimeError as error:
            if "RequiredBase" not in str(error):
                raise RuntimeError(f"Missing {side} superclass not identified: {error}") from error
        else:
            raise RuntimeError(f"Accepted missing {side} superclass fixture.RequiredBase")
