"""Regression fixtures for the tracing evidence verifier."""

import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
from unittest.mock import patch
from xml.etree import ElementTree as ET

import check_tracing


SUITE = "sample.tracing.BookLookupTracingTest"
METHODS = (
    "boundedDiagnostics", "interruptedWait", "lateCompletion", "liveBookLookup",
    "parentedHit", "readFailures", "rejectedSubmission", "reusedThreads",
    "rootMiss", "telemetryIsolation",
)
ENV = {
    "CANDIDATE_SHA": "a" * 40, "GITHUB_SHA": "b" * 40,
    "GITHUB_RUN_ID": "123", "GITHUB_RUN_ATTEMPT": "2", "TRACING_RUN": "123-2-job-5.7.0",
}
PRIVATE = "private-payload-/home/runner/credentials"
LOG_TAB = ('<div class="tab">\n<h2>Standard error</h2>\n<span class="code">\n'
           f'<pre>{PRIVATE}</pre>\n</span>\n</div>\n')


class TracingEvidenceTest(unittest.TestCase):
    def setUp(self):
        temp = self.enterContext(tempfile.TemporaryDirectory(dir=Path.cwd()))
        self.root = Path(temp)
        self.marker = self.root / "start"
        self.marker.touch()
        os.utime(self.marker, (1_000_000_000, 1_000_000_000))
        self.output = self.root / "evidence"
        self.step_output = self.root / "github-output"
        build = self.root / "toolkit-spring-boot3/build"
        self.xml = build / f"test-results/tracingTest/TEST-{SUITE}.xml"
        self.runtime = build / "tracing/runtime.json"
        self.html = build / "reports/tests/tracingTest"
        self.write(self.runtime, json.dumps({
            "candidate_sha": ENV["CANDIDATE_SHA"], "run": ENV["TRACING_RUN"],
            "hazelcast": "5.7.0", "opentelemetry": "1.49.0",
        }))
        cases = "".join(f'<testcase classname="{SUITE}" name="{name}()" time="0.01"/>'
                        for name in METHODS)
        self.write(self.xml, f'<testsuite name="{SUITE}" tests="10" skipped="0" '
                   f'failures="0" errors="0" hostname="{PRIVATE}" time="0.1">'
                   f'<properties><property name="path" value="{PRIVATE}"/></properties>'
                   f'{cases}<system-out>{PRIVATE}</system-out><system-err/>'
                   '</testsuite>')
        self.class_page = f"classes/{SUITE}.html"
        index = '<!DOCTYPE html>\n<h1>Test Summary</h1>\n'
        klass = f'<!DOCTYPE html>\n<h1>{SUITE}</h1>\n'
        pkg = '<!DOCTYPE html>\n<h1>Package sample.tracing</h1>\n'
        pages = {"index.html": index, self.class_page: klass, "packages/sample.tracing.html": pkg}
        assets = {"css/base-style.css": "body {}\n", "css/style.css": "a {}\n",
                  "js/report.js": '"use strict";\n'}
        for name, value in (pages | assets).items():
            self.write(self.html / name, value)
        self.write(self.html / self.class_page,
                   klass + ''.join('<li>\n<a href="#">Standard ' + stream + '</a>\n</li>\n'
                                   for stream in ("output", "error")) + LOG_TAB +
                   LOG_TAB.replace("Standard error", "Standard output"))
        for key, files in (("HTML_DIGESTS", pages), ("ASSET_DIGESTS", assets)):
            self.enterContext(patch.object(check_tracing, key, {
                name: hashlib.sha256(body.encode("ascii")).hexdigest() for name, body in files.items()
            }))

    @staticmethod
    def write(path, value):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(value, encoding="utf-8")

    def replace(self, path, before, after):
        text = path.read_text(encoding="utf-8")
        self.assertIn(before, text)
        self.write(path, text.replace(before, after, 1))

    def run_check(self, version="5.7.0", **env):
        self.console = StringIO()
        self.step_output.write_text("", encoding="utf-8")
        with patch.dict(os.environ, ENV | {"GITHUB_OUTPUT": str(self.step_output)} | env, clear=True), \
                patch.object(Path, "cwd", return_value=self.root), \
                redirect_stdout(self.console), redirect_stderr(self.console):
            return check_tracing.main([
                "--since", str(self.marker), "--output", str(self.output), "--hazelcast", version,
            ])

    def summary(self):
        return json.loads((self.output / "summary.json").read_text(encoding="utf-8"))

    def assert_rejected(self, version="5.7.0", *, retain_xml=False, **env):
        self.assertEqual(self.run_check(version, **env), 1)
        expected = {"summary.json"}
        if retain_xml:
            expected.add(f"xml/{self.xml.name}")
        artifacts = {p.relative_to(self.output).as_posix(): p.read_text(encoding="utf-8")
                     for p in self.output.rglob("*") if p.is_file()}
        self.assertEqual(artifacts.keys(), expected)
        if retain_xml:
            cases = ET.fromstring(artifacts[f"xml/{self.xml.name}"])
            self.assertEqual({node.get("name") for node in cases}, {method + "()" for method in METHODS})
        self.assertEqual(self.summary()["outcome"], "failure")
        self.assertEqual(self.step_output.read_text(encoding="utf-8"), f"artifact_path={self.output}\n")
        text = "\n".join((*artifacts.values(), self.console.getvalue()))
        for unsafe in (PRIVATE, "synthetic-tracing-", str(self.root)):
            self.assertNotIn(unsafe, text)

    def test_pass_retains_only_safe_artifacts(self):
        self.output.mkdir()
        self.write(self.xml.parent / "binary/results.bin", PRIVATE)
        self.write(self.html / "ignored.txt", PRIVATE)
        self.assertEqual(self.run_check(), 0)
        self.assertEqual(self.step_output.read_text(encoding="utf-8"), f"artifact_path={self.output}\n")
        summary = self.summary()
        self.assertEqual(summary, {
            "suite": SUITE, "candidate_sha": "a" * 40, "workflow_sha": "b" * 40,
            "run_id": "123", "attempt": "2", "hazelcast": "5.7.0", "opentelemetry": "1.49.0",
            "outcome": "pass", "tests": 10, "failures": 0, "skipped": 0, "errors": 0,
        })
        self.assertEqual({p.relative_to(self.output).as_posix() for p in self.output.rglob("*") if p.is_file()},
                         {"summary.json", f"xml/{self.xml.name}"} |
                         {f"html/{name}" for name in check_tracing.HTML_DIGESTS | check_tracing.ASSET_DIGESTS})
        cases = ET.parse(self.output / "xml" / self.xml.name).getroot()
        self.assertEqual({node.get("name") for node in cases}, {method + "()" for method in METHODS})
        for path in self.output.rglob("*"):
            if path.is_file():
                self.assertNotIn(PRIVATE, path.read_text(encoding="utf-8"))
        self.assertNotIn("Standard error", (self.output / "html" / self.class_page).read_text(encoding="utf-8"))

    def test_wrong_version_despite_ten_passes(self):
        self.assert_rejected("5.5.0")

    def test_wrong_candidate(self):
        self.assert_rejected(CANDIDATE_SHA="c" * 40)

    def test_wrong_invocation(self):
        self.assert_rejected(TRACING_RUN="old job")

    def test_invalid_workflow_metadata_is_not_echoed(self):
        self.assert_rejected(GITHUB_SHA=PRIVATE)

    def test_wrong_opentelemetry(self):
        self.replace(self.runtime, "1.49.0", "1.48.0")
        self.assert_rejected()

    def test_rejects_extra_metadata_key(self):
        self.replace(self.runtime, '{', f'{{"path": "{PRIVATE}", ')
        self.assert_rejected()

    def test_rejects_duplicate_metadata_key(self):
        self.replace(self.runtime, '{', '{"hazelcast": "5.6.0", ')
        self.assert_rejected()

    def test_missing_marker(self):
        self.marker.unlink()
        self.assert_rejected()

    def test_stale_evidence(self):
        for path in (self.runtime, self.xml):
            with self.subTest(path=path.name):
                original = path.stat()
                os.utime(path, ns=(original.st_atime_ns, self.marker.stat().st_mtime_ns))
                self.assert_rejected()
                os.utime(path, ns=(original.st_atime_ns, original.st_mtime_ns))
                (self.output / "summary.json").unlink()

    def test_missing_junit_report(self):
        self.xml.unlink()
        self.assert_rejected()

    def test_duplicate_junit_report(self):
        self.write(self.xml.with_name("TEST-copy.xml"), self.xml.read_text(encoding="utf-8"))
        self.assert_rejected()

    def test_missing_or_extra_method(self):
        self.replace(self.xml, "rootMiss()", "unexpected()")
        self.assert_rejected()

    def test_duplicate_method(self):
        self.replace(self.xml, "rootMiss()", "parentedHit()")
        self.assert_rejected()

    def test_wrong_class(self):
        self.replace(self.xml, f'classname="{SUITE}"', 'classname="wrong"')
        self.assert_rejected()

    def test_partial_failed_suite(self):
        self.write(self.xml, f'<testsuite name="{SUITE}" tests="1" skipped="0" failures="1" errors="0">'
                   f'<testcase name="parentedHit()" classname="{SUITE}">'
                   f'<failure>{PRIVATE} synthetic-tracing-baggage</failure></testcase></testsuite>')
        self.assert_rejected()

    def test_rejects_outcome_even_if_counts_claim_success(self):
        for outcome in ("skipped", "error", "failure"):
            with self.subTest(outcome=outcome):
                xml = self.xml.read_text(encoding="utf-8")
                self.replace(self.xml, 'time="0.01"/>', f'time="0.01"><{outcome}/></testcase>')
                self.assert_rejected()
                self.write(self.xml, xml)
                (self.output / "summary.json").unlink()

    def test_malformed_xml(self):
        self.write(self.xml, f"<invalid>{PRIVATE}")
        self.assert_rejected()

    def test_inconsistent_counts(self):
        self.replace(self.xml, 'tests="10"', 'tests="9"')
        self.assert_rejected()

    def test_rejects_doctype(self):
        self.write(self.xml, '<!DOCTYPE testsuite>' + self.xml.read_text(encoding="utf-8"))
        self.assert_rejected()

    def test_refuses_to_merge_into_nonempty_output(self):
        existing = self.output / "existing.txt"
        self.write(existing, PRIVATE)
        self.assertEqual(self.run_check(), 1)
        self.assertEqual(list(self.output.iterdir()), [existing])
        self.assertEqual(existing.read_text(encoding="utf-8"), PRIVATE)
        self.assertEqual(self.step_output.read_text(encoding="utf-8"), "")

    def test_publish_exception_leaves_no_upload_signal(self):
        def fail_publish(*_):
            self.assertEqual(self.step_output.read_text(encoding="utf-8"), "")
            raise OSError(PRIVATE)

        with patch.object(check_tracing, "publish", side_effect=fail_publish):
            self.assertEqual(self.run_check(), 1)
        self.assertEqual(self.step_output.read_text(encoding="utf-8"), "")
        self.assertNotIn(PRIVATE, self.console.getvalue())

    def test_missing_html_index(self):
        self.html.joinpath("index.html").unlink()
        self.assert_rejected(retain_xml=True)

    def test_stale_html_index(self):
        os.utime(self.html / "index.html", (1, 1))
        self.assert_rejected(retain_xml=True)

    def test_gradle_reuses_byte_identical_static_assets(self):
        os.utime(self.html / "js/report.js", (1, 1))
        self.assertEqual(self.run_check(), 0)

    def test_rejects_tampered_asset(self):
        self.write(self.html / "js/report.js", f"fetch('{PRIVATE}')")
        self.assert_rejected(retain_xml=True)

    def test_rejects_injected_html(self):
        self.replace(self.html / "index.html", "<h1>", f'<h1 onclick="{PRIVATE}">')
        self.assert_rejected(retain_xml=True)

    def test_rejects_marker_even_in_stripped_xml(self):
        self.replace(self.xml, f"<system-out>{PRIVATE}", "<system-out>synthetic&#45;tracing-baggage")
        self.assert_rejected()

    def test_rejects_marker_even_in_stripped_html(self):
        self.replace(self.html / self.class_page, PRIVATE, "synthetic&#x2d;tracing-secret")
        self.assert_rejected(retain_xml=True)


if __name__ == "__main__":
    unittest.main()
