import json
from pathlib import Path
import tempfile
import unittest
from subprocess import CalledProcessError, CompletedProcess
from unittest.mock import patch

from verify import check_child, check_reports, maven, read_report, verify_variant


class EvidenceTest(unittest.TestCase):
    def setUp(self):
        self.identity = dict(revision="abc", run="unique", digest="hash", version="1-SNAPSHOT")
        self.profiles = ["boot2", "boot3", "boot4"]
        self.reports = []
        for profile in self.profiles:
            variants = {}
            for name, results in (
                ("no-core", {"no-core-default": "passed", "no-core-false": "passed", "no-core-true": "passed"}),
                ("with-core", {"startup": "passed", "disabled": "rejected", "suppressed": "rejected",
                               "normal": {"events": 1}, "empty": {"events": 0}}),
                ("l2-no-core", {mode: "passed" for mode in (
                    "l2-off", "l2-default", "l2-false", "l2-true", "l2-excluded", "l2-backoff")}),
                ("l2-with-core", {"l2-with-core": "passed"}),
                ("l2free-no-core", {"l2free-" + case: "passed" for case in (
                    "off", "minimal", "extended", "excluded", "annotation-excluded", "backoff")}),
                ("l2free-with-core", {"l2free-core-" + case: "passed" for case in (
                    "off", "minimal", "extended", "excluded", "annotation-excluded", "backoff")}),
                ("nocache-with-core", {"nocache-core-default": "passed", "nocache-core-native": "passed"}),
                ("nocache-no-core", {"nocache-" + mode: "passed" for mode in (
                    "default", "native", "backoff", "excluded", "annotation-excluded",
                    "diagnostics", "live", "missing-spring")}),
            ):
                variants[name] = dict(run="unique", profile=profile, variant=name, phase="complete",
                                      results=results, artifacts=[{"gav": "test:artifact:1"}])
            variants["no-core"]["results"]["adapter-default"] = "passed"
            if profile == "boot3":
                for name, mode in (("with-core", "pair-api"), ("nocache-with-core", "pair-free"),
                                   ("paired-adapter", "pair-adapter")):
                    if name == "paired-adapter":
                        variants[name] = dict(variants["no-core"], variant=name, results={})
                    else:
                        for case in ("legacy-plain", "legacy-named", "legacy-primary", "pair-invalid"):
                            variants[name]["results"][case] = "passed"
                    variants[name]["results"][mode] = dict(ordersBefore=2, ordersAfter=5,
                            catalogBefore=1, catalogAfter=8, ordersEvents=1, catalogEvents=1,
                            outages=2 if mode == "pair-free" else 0, afterDetach=8, afterClose=0)
                variants["transitive-api"] = dict(variants["no-core"], variant="transitive-api",
                                                  results={"adapter-default": "passed"})
            for name, mode in (("with-core", "imap-api"), ("nocache-with-core", "imap-free")):
                variants[name]["results"][mode] = dict(before=1, after=6, counterBefore=1.0, counterAfter=6.0)
            self.reports.append(dict(**self.identity, profile=profile, status="passed", variants=variants))

    def test_paired_evidence_is_fresh_and_directional(self):
        sample = "PAIR_OK 3 run pair-free 2 5 1 8 1 1 2 8 0\n"
        def verify(line):
            return check_child(CompletedProcess([], 0, line, ""), "3", "run", "pair-free")
        self.assertEqual(verify(sample)["outages"], 2)
        for bad in ("", sample + sample, sample.replace("run", "old"), sample.replace("free", "api"),
                    sample.replace("2 5 1 8", "1 8 2 5"), sample.replace("2 8 0", "0 8 0"),
                    sample.replace("2 8 0", "2 8 1"), sample.replace("1 1", "1 0")):
            with self.assertRaises(ValueError):
                verify(bad)

    def test_live_imap_proof(self):
        startup = "STARTER_OK 2 run imap-free\n"
        sample = "IMAP_OK 2 run imap-free orders imap FUNCTION_COUNTER 1 6 1.0 6.0\n"

        def verify(line):
            return check_child(CompletedProcess([], 0, startup + line, ""), "2", "run", "imap-free")

        self.assertEqual(dict(before=1, after=6, counterBefore=1.0, counterAfter=6.0), verify(sample))
        for bad in ("", sample * 2, sample.replace("run", "old"), sample.replace("orders", "other"),
                    sample.replace("imap-free", "imap-api"), sample.replace(" imap ", " jcache "),
                    sample.replace("FUNCTION_COUNTER", "COUNTER"), sample.replace("6.0", "7.0"),
                    sample.replace("1.0", "0.0"), sample.replace("6", "1")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                verify(bad)
        self.reports[1]["variants"]["with-core"]["results"]["imap-api"] = "passed"
        with self.assertRaises(ValueError):
            check_reports(self.reports, self.profiles, self.identity)

    def test_require_variants_and_all_settings(self):
        variants = self.reports[0]["variants"]
        missing = variants.pop("no-core")
        for bad in [None, variants["with-core"], dict(missing, profile="boot4"), dict(missing, run="old"),
                    dict(missing, phase="graph"), dict(missing, artifacts=[]), dict(missing, results={}),
                    dict(missing, results={**missing["results"], "no-core-true": "failed"})]:
            if bad is not None:
                variants["no-core"] = bad
            with self.subTest(bad=bad), self.assertRaisesRegex(ValueError, "variant"):
                check_reports(self.reports, self.profiles, self.identity)

    def test_require_setting_in_startup_proof(self):
        for suffix in ["", " no-core-true", " no-core-default", " no-core-false"]:
            child = CompletedProcess([], 0, "STARTER_OK 2 run" + suffix, "")
            if suffix == " no-core-false":
                self.assertEqual("passed", check_child(child, "2", "run", "no-core-false"))
            else:
                with self.assertRaisesRegex(ValueError, "startup"):
                    check_child(child, "2", "run", "no-core-false")

    def test_persisted_evidence_must_match_verified_results(self):
        report = self.reports[0]
        for name, lane in report["variants"].items():
            lane["seconds"] = 2.5
            lane["artifacts"] = [{"gav": "test:" + name + ":1", "sha256": "a" * 64}]
        raw = json.dumps(report)
        self.assertEqual(report, read_report(raw, report))
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            read_report(raw.replace('"no-core":', '"no-core": {}, "no-core":'), report)
        for key in ("seconds", "artifacts", "sha256", "swap"):
            saved = json.loads(raw)
            lane = saved["variants"]["no-core"]
            if key == "swap":
                lane["artifacts"] = saved["variants"]["with-core"]["artifacts"]
            elif key == "sha256":
                del lane["artifacts"][0][key]
            else:
                del lane[key]
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "differs"):
                read_report(json.dumps(saved), report)

    def test_l2_evidence_cannot_be_omitted_or_replayed(self):
        check_reports(self.reports, self.profiles, self.identity)
        variants = self.reports[0]["variants"]
        results = variants["l2-no-core"]["results"]
        for mode in list(results):
            proof = results.pop(mode)
            with self.subTest(missing=mode), self.assertRaisesRegex(ValueError, "variant"):
                check_reports(self.reports, self.profiles, self.identity)
            results[mode] = proof
        for marker in ("l2-off", "l2-false", "no-core-true", "l2-with-core"):
            with self.subTest(marker=marker), self.assertRaisesRegex(ValueError, "startup"):
                check_child(CompletedProcess([], 0, "STARTER_OK 2 run " + marker, ""), "2", "run", "l2-true")

    def test_no_jcache_proofs_are_bound_to_the_mode_and_run(self):
        check_reports(self.reports, self.profiles, self.identity)
        variants = self.reports[0]["variants"]
        for variant in ("nocache-no-core", "nocache-with-core", "l2free-no-core", "l2free-with-core"):
            results = variants[variant]["results"]
            for mode in list(results):
                if mode == "imap-free":
                    continue
                marker = "STARTER_OK 2 run " + mode
                self.assertEqual("passed", check_child(CompletedProcess([], 0, marker, ""), "2", "run", mode))
                for bad in (marker.replace("run", "old"), marker + "\n" + marker, "STARTER_OK 2 run no-core-default"):
                    with self.assertRaisesRegex(ValueError, "startup"):
                        check_child(CompletedProcess([], 0, bad, ""), "2", "run", mode)
                del results[mode]
                with self.assertRaisesRegex(ValueError, "variant"):
                    check_reports(self.reports, self.profiles, self.identity)
                results[mode] = "passed"

    def test_extended_jcache_requires_exact_child_proof(self):
        variants = self.reports[0]["variants"]
        for mode, other in (("l2free-extended", "l2free-core-extended"),
                            ("l2free-core-extended", "l2free-extended")):
            with self.assertRaises(CalledProcessError):
                check_child(CompletedProcess([], 1, "", "IllegalStateException: unrelated"), "2", "run", mode)
            with self.assertRaisesRegex(ValueError, "startup"):
                check_child(CompletedProcess([], 0, "STARTER_OK 2 run " + other, ""), "2", "run", mode)
        variants["l2free-no-core"]["results"] = variants["l2free-with-core"]["results"]
        with self.assertRaisesRegex(ValueError, "variant"):
            check_reports(self.reports, self.profiles, self.identity)

    def test_require_exact_profiles(self):
        check_reports(self.reports, self.profiles, self.identity)
        for reports in [self.reports[:-1], self.reports + self.reports[:1],
                        self.reports[:2] + self.reports[:1], []]:
            with self.assertRaisesRegex(ValueError, "profiles"):
                check_reports(reports, self.profiles, self.identity)

    @patch("verify.shutil.which", return_value="mvn")
    @patch("verify.subprocess.run", return_value=CompletedProcess([], 0, "ok", ""))
    def test_isolate_maven_launcher(self, run, which):
        work = Path.cwd() / "empty project"
        maven(work, ["-version"], {})
        env = run.call_args.kwargs["env"]
        self.assertEqual("1", env["MAVEN_SKIP_RC"])
        self.assertEqual(str(work), env["MAVEN_BASEDIR"])

    @patch("verify.environment", return_value={"JAVA_HOME": "jdk"})
    @patch("verify.build")
    def test_failed_graph_keeps_selected_coordinates(self, build, environment):
        with tempfile.TemporaryDirectory() as directory:
            work = Path(directory)
            target = work / "target"
            target.mkdir()
            tree = {"children": [{"groupId": "com.hazelcast", "artifactId": "hazelcast-spring",
                                  "version": "5.5.0", "scope": "compile", "type": "jar"}]}
            (target / "tree.json").write_text(json.dumps(tree), encoding="utf-8")
            for name in ("runtime.txt", "compile.txt"):
                (target / name).write_text("private.jar", encoding="utf-8")
            report = {"variant": "with-core"}
            with self.assertRaisesRegex(ValueError, "Missing selected Maven artifact"):
                verify_variant(work, work / "cache", work, {}, "0.29.0-SNAPSHOT", "2", {}, report)
            self.assertEqual("graph", report["phase"])
            self.assertEqual(["com.hazelcast:hazelcast-spring:5.5.0"], report["selected"])

    def test_reject_replays_and_failures(self):
        for key in (*self.identity, "status"):
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "evidence"):
                check_reports([{**self.reports[0], key: "stale"}, *self.reports[1:]],
                              self.profiles, self.identity)

    def test_zero_exit_is_not_evidence(self):
        for output in ["", "STARTER_OK 2 stale", "STARTER_OK 3 run",
                       "STARTER_OK 2 run\nSTARTER_OK 2 run"]:
            with self.assertRaisesRegex(ValueError, "startup"):
                check_child(CompletedProcess([], 0, output, ""), "2", "run", "startup")

    def test_require_specific_failure(self):
        for mode in ["disabled", "suppressed"]:
            for code in (0, 1):
                with self.assertRaisesRegex(ValueError, "control"):
                    check_child(CompletedProcess([], code, "", "unrelated"), "2", "run", mode)

    def test_binding_warning_invalidates_success(self):
        proc = CompletedProcess([], 0, "STARTER_OK 2 run", "SLF4J(W): Ignoring binding")
        with self.assertRaisesRegex(ValueError, "binding"):
            check_child(proc, "2", "run", "startup")

    def test_control_requires_fresh_missing_bean(self):
        for error in ["MISSING_TOOLKIT_BEAN", "MISSING_TOOLKIT_BEAN 3 run", "MISSING_TOOLKIT_BEAN 2 old"]:
            with self.subTest(error=error), self.assertRaisesRegex(ValueError, "control"):
                check_child(CompletedProcess([], 1, "", error), "2", "run", "disabled")

    def test_suppression_requires_marker_and_no_events(self):
        reason = "AssertionError: Expected 1 toolkit INFO events for logging.probe.run, got "
        for output, count in [("", 0), ("APP_MARKER_run", 2), ("APP_MARKER_run" * 2, 0)]:
            error = reason + f"{count} matching and {count} captured"
            with self.subTest(output=output, count=count), self.assertRaisesRegex(ValueError, "control"):
                check_child(CompletedProcess([], 1, output, error), "2", "run", "suppressed")
