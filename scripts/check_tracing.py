"""Verify fresh Boot 3 tracing evidence and publish only allowlisted artifacts."""

import argparse
import hashlib
import html
import json
import os
from pathlib import Path
import re
import stat
import sys
import tempfile
from xml.etree import ElementTree as ET


BUILD = Path("toolkit-spring-boot3/build")
RESULTS = BUILD / "test-results/tracingTest"
REPORT = BUILD / "reports/tests/tracingTest"
RUNTIME = BUILD / "tracing/runtime.json"
SUITE = "sample.tracing.BookLookupTracingTest"
XML_NAME = f"TEST-{SUITE}.xml"
METHODS = frozenset((
    "boundedDiagnostics", "interruptedWait", "lateCompletion", "liveBookLookup",
    "parentedHit", "readFailures", "rejectedSubmission", "reusedThreads",
    "rootMiss", "telemetryIsolation",
))
COUNTS = {"tests": len(METHODS), "failures": 0, "skipped": 0, "errors": 0}
VERSIONS = {"5.5.0", "5.6.0", "5.7.0"}
LIMIT = 2 * 1024 * 1024
MARKER = "synthetic-tracing-"

# Gradle 8.14 success pages, with CRLF, durations, footer dates and log tabs
# normalized. Recheck against real reports when upgrading the wrapper or suite.
HTML_DIGESTS = {
    "index.html": "1f3d72ad6a4bcd9120e1956042da85d77a5d4ed47b802b4972bdd544081cd194",
    f"classes/{SUITE}.html": "f3847f94ae643d0a1d9b159d40678429de2e2f6975f7a5cacf67ea089c311e3f",
    "packages/sample.tracing.html": "533576e0bd6cea5e16326091ac5c91578da3dc8bfa5bb337f82cbdc5c02e38fc",
}
ASSET_DIGESTS = {
    "css/base-style.css": "e80e92985c9e56c3b3ecb437faf360042a7ff45fde849bf4e9f80fd4e0878743",
    "css/style.css": "61866908fd7eb09c79e96239f69db2e8cc5c6526cdb308eba0535ed2a0f6a263",
    "js/report.js": "3365e26776dbfa97b975163b467cc913ca5790b58027473758c8f8dad02e3a31",
}
LOG_LINK = rb'<li>\n<a href="#">Standard (?:output|error)</a>\n</li>\n'
LOG_TAB = (rb'<div class="tab">\n<h2>Standard (?:output|error)</h2>\n<span class="code">\n'
           rb'<pre>[^<]*</pre>\n</span>\n</div>\n')
FOOTER_DATE = rb'(?<=<a href="https://www.gradle.org">Gradle 8\.14</a>) at [^<\n]*(?=</p>)'
DURATION = rb'(?<=>)(?:[0-9]{1,6}[dhm] ?){0,3}[0-9]{1,6}(?:\.[0-9]{1,3})?s(?=</(?:div|td)>)'
DURATION_SLOT = b"DURATION"


def plain_stat(path, is_kind):
    for entry in (*reversed(path.parents), path):
        info = entry.lstat()
        reparse = getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
        if reparse or not (is_kind if entry == path else stat.S_ISDIR)(info.st_mode):
            raise ValueError
    return info


def fresh_bytes(path, marker_ns):
    if plain_stat(path, stat.S_ISREG).st_mtime_ns <= marker_ns:
        raise ValueError
    with path.open("rb") as source:
        data = source.read(LIMIT + 1)
    if not data or len(data) > LIMIT:
        raise ValueError
    if MARKER in html.unescape(data.decode("utf-8")).lower():
        raise ValueError
    return data


def unique_keys(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError
    return result


def runtime_proof(root, marker_ns, candidate_sha, version):
    run = os.environ.get("TRACING_RUN", "")
    if not run.strip() or MARKER in run.lower() or version not in VERSIONS:
        raise ValueError
    actual = json.loads(fresh_bytes(root / RUNTIME, marker_ns), object_pairs_hook=unique_keys)
    if actual != {"candidate_sha": candidate_sha, "run": run,
                  "hazelcast": version, "opentelemetry": "1.49.0"}:
        raise ValueError
    return {key: actual[key] for key in ("hazelcast", "opentelemetry")}


def sanitized_xml(root, marker_ns):
    results = root / RESULTS
    plain_stat(results, stat.S_ISDIR)
    if {path.name for path in results.glob("TEST-*.xml")} != {XML_NAME}:
        raise ValueError
    data = fresh_bytes(results / XML_NAME, marker_ns)
    if b"<!DOCTYPE" in data:
        raise ValueError
    suite = ET.fromstring(data.decode("utf-8"))
    attrs = {key: str(value) for key, value in COUNTS.items()}
    if suite.tag != "testsuite" or suite.get("name") != SUITE or any(
        suite.get(key) != value for key, value in attrs.items()
    ):
        raise ValueError
    cases = suite.findall("testcase")
    if len(cases) != len(METHODS) or any(
        node.tag not in {"testcase", "properties", "system-out", "system-err"} for node in suite
    ):
        raise ValueError
    if any(node.tag in {"testcase", "testsuite", "skipped", "failure", "error"}
           for entry in suite for node in entry.iter() if node is not entry):
        raise ValueError

    clean = ET.Element("testsuite", {"name": SUITE, **attrs})
    methods = set()
    for case in cases:
        method = case.get("name", "").removesuffix("()")
        if case.get("classname") != SUITE or method not in METHODS or method in methods:
            raise ValueError
        methods.add(method)
        attrs = {"classname": SUITE, "name": method + "()"}
        if "time" in case.attrib and re.fullmatch(r"[0-9]{1,6}(?:\.[0-9]{1,6})?", case.get("time")):
            attrs["time"] = case.get("time")
        ET.SubElement(clean, "testcase", attrs)
    return ET.tostring(clean, encoding="ascii", xml_declaration=True) + b"\n"


def sanitized_html(root, marker_ns):
    for name, digest in (HTML_DIGESTS | ASSET_DIGESTS).items():
        # Gradle reuses static resources across runs. Only their pinned bytes matter.
        since = marker_ns if name in HTML_DIGESTS else -1
        data = fresh_bytes(root / REPORT / name, since).replace(b"\r\n", b"\n")
        if name in HTML_DIGESTS:
            data = re.sub(FOOTER_DATE, b"", re.sub(LOG_TAB, b"", re.sub(LOG_LINK, b"", data)))
            if DURATION_SLOT in data:
                raise ValueError
            canonical = re.sub(DURATION, DURATION_SLOT, data)
        else:
            canonical = data
        if hashlib.sha256(canonical).hexdigest() != digest:
            raise ValueError
        yield f"html/{name}", data


def publish(output, files, summary):
    output = output.absolute()
    plain_stat(output.parent, stat.S_ISDIR)
    if output.exists() or output.is_symlink():
        plain_stat(output, stat.S_ISDIR)
        if any(output.iterdir()):
            raise ValueError
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        staged = Path(temp) / "evidence"
        staged.mkdir()
        for name, data in files.items():
            path = staged / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        (staged / "summary.json").write_text(json.dumps(summary) + "\n", encoding="ascii")
        if output.exists():
            output.rmdir()
        staged.rename(output)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--since", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True, help="new or empty artifact directory")
    parser.add_argument("--hazelcast", required=True)
    args = parser.parse_args(argv)

    root = Path.cwd()
    files = {}
    summary = {"suite": SUITE, "outcome": "failure"}
    reason = "invalid workflow identity"
    try:
        for field, key, pattern in (
            ("candidate_sha", "CANDIDATE_SHA", r"[0-9a-f]{40}"),
            ("workflow_sha", "GITHUB_SHA", r"[0-9a-f]{40}"),
            ("run_id", "GITHUB_RUN_ID", r"[1-9][0-9]{0,19}"),
            ("attempt", "GITHUB_RUN_ATTEMPT", r"[1-9][0-9]{0,19}"),
        ):
            value = os.environ.get(key, "")
            if not re.fullmatch(pattern, value):
                raise ValueError
            summary[field] = value
        reason = "missing or invalid freshness marker"
        marker_ns = plain_stat(args.since.absolute(), stat.S_ISREG).st_mtime_ns
        reason = "missing, stale or invalid runtime metadata"
        summary.update(runtime_proof(root, marker_ns, summary["candidate_sha"], args.hazelcast))
        reason = "missing, stale or invalid JUnit report"
        files[f"xml/{XML_NAME}"] = sanitized_xml(root, marker_ns)
        reason = "missing, stale or unsafe Gradle HTML report"
        # Keep HTML all-or-nothing, including its assets.
        files.update(dict(sanitized_html(root, marker_ns)))
        summary.update(COUNTS, outcome="pass")
    except (OSError, ValueError, ET.ParseError, LookupError, RecursionError):
        summary["reason"] = reason
        print(f"Tracing evidence failed: {reason}.", file=sys.stderr)

    try:
        publish(args.output, files, summary)
    except (OSError, ValueError):
        print("Could not publish tracing evidence to a new or empty directory.", file=sys.stderr)
        return 1
    if github_output := os.environ.get("GITHUB_OUTPUT"):
        try:
            artifact_path = str(args.output.absolute())
            if "\n" in artifact_path or "\r" in artifact_path:
                raise ValueError
            with open(github_output, "a", encoding="utf-8") as step_output:
                step_output.write(f"artifact_path={artifact_path}\n")
        except (OSError, ValueError):
            print("Could not signal the published tracing evidence.", file=sys.stderr)
            return 1
    if summary["outcome"] != "pass":
        return 1
    print(f"Tracing evidence verified: {COUNTS['tests']} tests passed on Hazelcast {args.hazelcast}.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
