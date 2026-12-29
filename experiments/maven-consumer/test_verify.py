import json
import os
from pathlib import Path
import tempfile
import unittest
from subprocess import CalledProcessError, CompletedProcess
from unittest.mock import patch
import xml.etree.ElementTree as ET

from verify import build, check_child, check_reports, maven, probe, read_report, variants_for, verify_variant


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
            variants["minimal"] = dict(variants["no-core"], variant="minimal", results={
                "first-start": {"marker": "FIRST_START_OK", "run": "unique", "boot": profile[-1]}})
            self.reports.append(dict(**self.identity, profile=profile, status="passed", variants=variants))

    def test_minimal_only_cannot_replace_the_full_matrix(self):
        for report in self.reports:
            report["variants"] = {"minimal": report["variants"]["minimal"]}
        check_reports(self.reports, self.profiles, self.identity, minimal_only=True)
        with self.assertRaisesRegex(ValueError, "variant"):
            check_reports(self.reports, self.profiles, self.identity)

    def test_require_three_fresh_first_start_results(self):
        check_reports(self.reports, self.profiles, self.identity)
        self.assertEqual(29, sum(len(report["variants"]) for report in self.reports))
        for report in self.reports:
            variants = report["variants"]
            lane = variants.pop("minimal")
            with self.assertRaisesRegex(ValueError, "variant"):
                check_reports(self.reports, self.profiles, self.identity)
            variants["minimal"] = lane
            proof = lane["results"]["first-start"]
            for bad in (None, "passed", dict(proof, run="other"), dict(proof, boot="1")):
                lane["results"]["first-start"] = bad
                with self.subTest(bad=bad), self.assertRaisesRegex(ValueError, "first-start"):
                    check_reports(self.reports, self.profiles, self.identity)
            lane["results"]["first-start"] = proof

    def test_first_start_requires_exact_marker_and_fresh_origin_proof(self):
        marker = "FIRST_START_OK\n"
        origins = "FIRST_START_ORIGINS_OK 3 run\n"
        self.assertEqual({"marker": "FIRST_START_OK", "boot": "3", "run": "run"},
                         check_child(CompletedProcess([], 0, "Spring logs\n" + marker + origins, ""),
                                     "3", "run", "first-start"))
        for bad in (marker, origins, marker * 2 + origins, marker + origins * 2,
                    marker + origins.replace("run", "old"), marker + origins.replace("3", "2"),
                    marker.rstrip() + " extra\n" + origins):
            with self.subTest(bad=bad), self.assertRaisesRegex(ValueError, "first.start"):
                check_child(CompletedProcess([], 0, bad, ""), "3", "run", "first-start")
        with self.assertRaises(CalledProcessError):
            check_child(CompletedProcess([], 1, marker + origins, ""), "3", "run", "first-start")

    @patch("verify.maven", return_value="Apache Maven 3.9.11 fixture\nJava version: 17.0.1")
    @patch("verify.execute", return_value=CompletedProcess([], 0, "FIRST_START_OK\nFIRST_START_ORIGINS_OK 3 run\n", ""))
    def test_minimal_build_and_launch_use_only_shared_sources_and_real_runtime_list(self, execute, mvn):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve(strict=True)
            work = root / "isolated"
            work.mkdir()
            shared = root / "experiments/first-start/src/main"
            sources = {"java/firststart/FirstStart.java": b"shared source", "resources/application.yml": b"shared YAML"}
            for name, contents in sources.items():
                path = shared / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(contents)
            env = {"JAVA_HOME": "jdk"}
            with patch("verify.ROOT", root):
                build(work, work / "cache", root / "stage", "0.44.0-SNAPSHOT", "3",
                      {"springBoot3Version": "3.5.7", "hazelcastVersion": "5.7.0"}, env,
                      variants_for("3")["minimal"])
            self.assertEqual({**sources, "java/mavenfirststart/Launcher.java":
                              (Path(__file__).parent / "minimal/Launcher.java").read_bytes()},
                             {p.relative_to(work / "src/main").as_posix(): p.read_bytes()
                              for p in (work / "src/main").rglob("*") if p.is_file()})
            args = mvn.call_args.args[1]
            self.assertEqual(["-Pboot3"], [arg for arg in args if arg.startswith("-P")])
            self.assertIn("-Dminimal", args)
            self.assertIn("--ignore-transitive-repositories", args)
            self.assertEqual("process-classes", args[-1])
            self.assertEqual("<settings/>", (work / "settings.xml").read_text(encoding="utf-8"))

            pom = ET.parse(work / "pom.xml").getroot()
            self.assertEqual(["${starter}", "spring-boot-starter", "hazelcast"],
                             [dep.text for dep in pom.findall("{*}dependencies/{*}dependency/{*}artifactId")])
            rich = next(p for p in pom.findall("{*}profiles/{*}profile") if p.findtext("{*}id") == "with-hazelcast-spring")
            self.assertEqual("!minimal", rich.findtext("{*}activation/{*}property/{*}name"))

            classes = work / "target/classes"
            classes.mkdir(parents=True)
            config = classes / "application.yml"
            config.write_bytes(sources["resources/application.yml"])
            runtime = [work / "starter.jar", work / "boot.jar", work / "cache-api.jar"]
            probe(work, "3", {"cache-api": runtime[-1]}, runtime, env, "first-start", run="run")
            launch = execute.call_args.args[2]
            self.assertEqual(os.pathsep.join(map(str, [classes, *runtime])), launch[launch.index("-cp") + 1])
            self.assertEqual(["mavenfirststart.Launcher", "3", "3.5.7", "run"], launch[-4:])
            config.write_bytes(b"not the shared YAML")
            with self.assertRaisesRegex(ValueError, "application.yml changed"):
                probe(work, "3", {}, runtime, env, "first-start", run="run")
            execute.assert_called_once()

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
