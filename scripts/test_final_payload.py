"""Release qualification must fail closed even after a successful rehearsal."""
from copy import deepcopy
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from api_inputs import ARTIFACTS, GROUP, PAYLOADS, read, sha, write
from api_policy import BOOTS
from final_payload import evidence_hashes, extract, failure_details, handoff, example_counts, main, qualify
from test_central_bundle import fixture_files


def qualification_summary(directory, identity):
    files = ["consumer-manifest.json", "api-compatibility/review.json", "direct-api/report.json"]
    for folder in ("api-compatibility", "configuration-metadata"):
        files.extend(f"{folder}/{name}.json" for name in ("status", "report", "findings"))
    for boot in BOOTS:
        files.extend((f"example-spring-boot{boot}.json", f"upgrade/boot{boot}/report.json",
                      f"upgrade/direct/boot{boot}/report.json", f"upgrade/retained/boot{boot}/report.json"))
    files.extend(f"upgrade/logging/{mode}/report.json" for mode in ("module", "pom"))
    for name in files:
        target = directory / name
        target.parent.mkdir(parents=True, exist_ok=True)
        write(target, {})
    return dict(identity, status="complete", manifest=sha(directory / files[0]), historical=3, direct=3, retained=3,
                inputs={name: {} for name in ARTIFACTS}, evidence=evidence_hashes(directory),
                examples={"2": 1, "3": 2, "4": 3}, logging=["module", "pom"])


class FinalPayloadTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.archive = self.root / "fixture.zip"
        with ZipFile(self.archive, "w") as archive:
            for name, data in fixture_files("0.57.0").items():
                archive.writestr(name, data)
        self.identity = dict(inputKind="signed", candidate="0.57.0", candidateRevision="a" * 40,
                             verificationRun="100-2", bundleSha256=sha(self.archive))

    def test_early_failure_identifies_the_comparison_without_command_or_paths(self):
        failure = subprocess.CalledProcessError(1, ["gradlew", "private-argument"], stderr="private-output")
        for folder in ("api-compatibility", "configuration-metadata"):
            result = failure_details(failure, self.root, {"comparisons": 7})
            self.assertEqual(result["step"], folder)
            self.assertIn("input resolution", result["reason"])
            self.assertNotIn("private", str(result))
            (self.root / folder).mkdir()
            write(self.root / folder / "findings.json", [])
            result = failure_details(failure, self.root, {"comparisons": 7})
            self.assertIn("retained findings", result["reason"])
            write(self.root / folder / "review.json", {"status": "complete"})

    def test_direct_report_is_bound_to_attempt_and_both_payloads(self):
        from final_payload import direct_comparison, ROOT
        from direct_inputs import descriptor, descriptor_digest

        pins = descriptor()
        identity = dict(self.identity, manifest="b" * 64)
        hashes = {k: {"jar": "c" * 64} for k in ARTIFACTS}
        name = "direct-api/report.json"
        path = self.root / name
        path.parent.mkdir()
        report = dict(identity, run="same", schema=1, status="complete", findingCount=0,
                      previous=pins["version"], revision=pins["revision"], descriptor=descriptor_digest(),
                      classpathLock=sha(ROOT / "gradle/direct-api-classpaths.json"),
                      modules={k: dict(findings=[], findingCount=0, types=1) for k in ARTIFACTS},
                      inputs={k: dict(previous=dict(hashes=v), candidate=dict(hashes=hashes[k]))
                              for k, v in pins["artifacts"].items()})
        write(path, report)
        verified = direct_comparison(self.root, identity, hashes, "same")
        for change in ({"run": "other"}, {"candidateRevision": "other"}, {"manifest": "other"},
                       {"modules": {}}, {"inputKind": "rehearsal"}, {"findingCount": 1}, {"status": "incomplete"}):
            write(path, dict(report, **change))
            self.assertNotEqual(verified[name], sha(path))
            with self.assertRaises(ValueError):
                direct_comparison(self.root, identity, hashes, "same")
        write(path, report)
        with self.assertRaises(ValueError):
            direct_comparison(self.root, identity, dict.fromkeys(ARTIFACTS, {}), "same")

    def test_extract_only_verified_bytes_into_new_directory(self):
        repo = self.root / "repo"
        with self.assertRaises(ValueError):
            extract(self.archive, repo, dict(self.identity, bundleSha256="0" * 64))
        self.assertFalse(repo.exists())
        manifest = extract(self.archive, repo, self.identity)
        self.assertEqual(len(manifest), 350)
        self.assertEqual(manifest, {p.relative_to(repo).as_posix(): sha(p) for p in repo.rglob("*") if p.is_file()})
        with self.assertRaises(FileExistsError):
            extract(self.archive, repo, self.identity)

    def test_handoff_matches_exact_attempt_and_rechecks_zip(self):
        evidence = self.root / "evidence"
        path = evidence / "report.json"
        report = qualification_summary(evidence, self.identity)
        for key, wrong in (("inputKind", "rehearsal"), ("status", "incomplete"), ("verificationRun", "100-1"),
                           ("candidate", "0.57.0-SNAPSHOT"), ("candidateRevision", "0" * 40),
                           ("manifest", ""), ("bundleSha256", "d" * 64), ("historical", 2), ("direct", 2),
                           ("retained", 2), ("retained", 3.0),
                           ("examples", {"2": 1, "3": 2, "4": 0}), ("logging", ["pom"])):
            with self.subTest(field=key), self.assertRaises(ValueError):
                write(path, {**report, key: wrong})
                handoff(path, self.archive, self.identity, sha(path))
        write(path, {key: value for key, value in report.items() if key != "retained"})
        with self.assertRaisesRegex(ValueError, "Incomplete or stale signed qualification"):
            handoff(path, self.archive, self.identity, sha(path))
        write(path, report)
        digest = sha(path)
        handoff(path, self.archive, self.identity, digest)
        with self.assertRaisesRegex(ValueError, "summary"):
            handoff(path, self.archive, self.identity, "0" * 64)
        for name in ("consumer-manifest.json", "upgrade/direct/boot3/report.json", "api-compatibility/review.json",
                     "direct-api/report.json",
                     *(f"upgrade/retained/boot{boot}/report.json" for boot in "234")):
            target = evidence / name
            write(target, {"changed": True})
            with self.assertRaisesRegex(ValueError, "evidence changed"):
                handoff(path, self.archive, self.identity, digest)
            target.unlink()
            with self.assertRaisesRegex(ValueError, "Missing final evidence"):
                handoff(path, self.archive, self.identity, digest)
            write(target, {})
        self.archive.write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "bundle changed"):
            handoff(path, self.archive, self.identity, digest)

    def test_signed_and_rehearsal_qualification_require_retained_on_exact_inputs(self):
        from retained import verify_final as verify_retained
        from test_direct import DirectReports
        from test_retained import retained_report

        version = self.identity["candidate"]
        files = fixture_files(version)
        hashes = {name: {ext: hashlib.sha256(files[f"{GROUP.replace('.', '/')}/{name}/{version}/"
                                                  f"{name}-{version}.{ext}"]).hexdigest() for ext in PAYLOADS}
                  for name in ARTIFACTS}

        replacements = ("boot2/report.json", "direct/boot3/report.json", "retained/boot4/report.json",
                        "logging/pom/report.json")
        cases = [("signed", change, None) for change in (None, "missing", "other bytes", "rehearsal replay")]
        cases += [("rehearsal", None, None), ("signed", "during verification", replacements[2]),
                  ("signed", "during snapshot verification", replacements[2])]
        cases += [("signed", "during examples", path) for path in replacements]
        for kind, change, replacement in cases:
            with self.subTest(kind=kind, change=change, replacement=replacement):
                identity = dict(self.identity, inputKind=kind, bundleSha256="" if kind == "rehearsal"
                                else self.identity["bundleSha256"])
                work = Path(tempfile.mkdtemp(dir=self.root))
                directory = work / "reports"
                directory.mkdir()
                samples = DirectReports()
                samples.setUp()
                samples.identity, samples.hashes = identity, hashes

                def save(name, report):
                    path = work / "upgrade" / name
                    path.parent.mkdir(parents=True, exist_ok=True)
                    write(path, report)

                def gradle(cmd, **_):
                    if "apiCompatibilityReview" in cmd:
                        self.assertIn("directApiReview", cmd)
                    if "stageFinalRehearsal" in cmd:
                        for name, data in files.items():
                            if name.endswith((".jar", ".pom", ".module")):
                                path = work / "repo" / name
                                path.parent.mkdir(parents=True, exist_ok=True)
                                path.write_bytes(data)
                    if "checkUpgrade" in cmd:
                        self.assertIn("checkCompactEvolution", cmd)
                        self.assertIn("checkMemberBoundary", cmd)
                        self.assertIn("checkDirectUpgrade", cmd)
                        self.assertIn("checkRetainedRollback", cmd)
                        for boot, spring in BOOTS.items():
                            save(f"boot{boot}/report.json", samples.historical(boot))
                            cold = samples.report(boot)
                            for launch in cold["launches"]:
                                if launch["phase"] != "candidate":
                                    for name, origin in launch["loaded"].items():
                                        origin[1] = samples.pins["artifacts"][name]["jar"]
                                        cold["classpaths"]["baseline"][f"{GROUP}:{name}"][1] = origin[1]
                            save(f"direct/boot{boot}/report.json", cold)
                            report_identity, report_hashes = identity, hashes
                            if boot == "3":
                                if change == "missing":
                                    continue
                                if change == "rehearsal replay":
                                    report_identity = dict(identity, inputKind="rehearsal", bundleSha256="")
                                if change == "other bytes":
                                    report_hashes = deepcopy(hashes)
                                    report_hashes["hazelcast-toolkit-core"]["pom"] = "f" * 64
                            save(f"retained/boot{boot}/report.json", retained_report(boot, spring, report_identity,
                                                                                   report_hashes))
                    if "checkLoggingCompatibility" in cmd:
                        mode = "pom" if "-PloggingPomOnly=true" in cmd else "module"
                        save(f"logging/{mode}/report.json", dict(phase="passed", metadata=mode,
                             revision=identity["candidateRevision"], stage=identity["manifest"],
                             verificationRun=identity["verificationRun"], candidate=version,
                             inputKind=kind, bundleSha256=identity["bundleSha256"]))
                    if change == "during examples" and ":example-spring-boot2:qualifyConsumer" in cmd:
                        write(directory / "upgrade" / replacement, {"unverified": True})

                def verify(root, *args):
                    count = verify_retained(root, *args)
                    if change == "during verification":
                        write(directory / "upgrade" / replacement, {"unverified": True})
                    if change == "during snapshot verification":
                        write(root / replacement, {"unverified": True})
                    return count

                counts = dict.fromkeys(BOOTS, 1)
                with patch("final_payload.subprocess.run", side_effect=gradle), patch("final_payload.comparisons", return_value={}), \
                        patch("retained.verify_final", side_effect=verify), \
                        patch("final_payload.example_counts", return_value=counts) as examples:
                    args = directory, self.archive, identity, work, {}
                    if replacement:
                        with self.assertRaisesRegex(ValueError, "Upgrade evidence changed"):
                            qualify(*args)
                        if change != "during examples":
                            examples.assert_not_called()
                    elif change:
                        with self.assertRaisesRegex(ValueError, "retained"):
                            qualify(*args)
                        examples.assert_not_called()
                    else:
                        result, validated = qualify(*args)
                        self.assertEqual((result["historical"], result["direct"], result["retained"]), (3, 3, 3))
                        self.assertEqual(result["inputs"], hashes)
                        self.assertEqual(validated, {path.relative_to(directory).as_posix(): sha(path)
                                                     for path in (directory / "upgrade").rglob("report.json")})

    def test_main_does_not_bind_upgrade_replaced_during_final_evidence_collection(self):
        self.reject_late_replacement("upgrade/retained/boot3/report.json")

    def test_main_does_not_bind_substituted_direct_api_report(self):
        self.reject_late_replacement("direct-api/report.json")

    def reject_late_replacement(self, target):
        identity = self.identity
        output = self.root / "github-output"
        env = dict(BUNDLE_SHA256=identity["bundleSha256"], EXPECTED_SHA=identity["candidateRevision"],
                   POLICY_RUN=identity["verificationRun"], GITHUB_OUTPUT=str(output))

        def finish_qualification(directory, _archive, actual_identity, _work, _timings):
            report = qualification_summary(directory, actual_identity)
            actual_identity["manifest"] = report["manifest"]
            validated = {name: digest for name, digest in report["evidence"].items()
                         if name.startswith(("upgrade/", "direct-api/"))}
            result = {key: report[key] for key in ("historical", "direct", "retained", "logging", "examples", "inputs")}
            return result, validated

        def collect(directory):
            write(directory / target, {"unverified": True})
            return evidence_hashes(directory)

        with patch.dict(os.environ, env), patch("sys.argv", ["final_payload.py", "signed", identity["candidate"]]), \
                patch("final_payload.ROOT", self.root), \
                patch("final_payload.subprocess.check_output", return_value=identity["candidateRevision"]), \
                patch("final_payload.qualify", side_effect=finish_qualification), \
                patch("final_payload.evidence_hashes", side_effect=collect):
            with self.assertRaisesRegex(ValueError, "Upgrade evidence changed before completion"):
                main()
        summary = read(self.root / "build/final-payload" / identity["verificationRun"] / "report.json")
        self.assertEqual(summary["status"], "incomplete")
        self.assertNotIn("evidence", summary)
        self.assertFalse(output.exists())

    def test_omitted_or_skipped_example_is_not_success(self):
        identity = dict(self.identity, manifest="b" * 64)
        def verify(since=0):
            return example_counts(self.root, since, self.root, identity)
        for boot in "234":
            counts = dict(ConsumerOriginTest=2, MinimalConsumerTest=1, HazelcastCompatibilityTest=1, ExampleTest=1)
            write(self.root / f"example-spring-boot{boot}.json", dict(counts=counts, boot=boot, version="0.57.0",
                  verificationRun="100-2", manifest=identity["manifest"]))
            for task in ("test", "minimalTest"):
                folder = self.root / f"example-spring-boot{boot}/build/test-results/{task}"
                folder.mkdir(parents=True)
                xml = folder / "TEST-ConsumerOriginTest.xml"
                xml.write_text('<testsuite name="ConsumerOriginTest" tests="1" failures="0" errors="0" skipped="0">'
                               '<testcase classname="ConsumerOriginTest" name="loadsVerifiedArtifactsOnly()"/>'
                               '</testsuite>', encoding="utf-8")
                other = ["MinimalConsumerTest"] if task == "minimalTest" else ["HazelcastCompatibilityTest", "ExampleTest"]
                for name in other:
                    (folder / f"TEST-{name}.xml").write_text(xml.read_text().replace("ConsumerOriginTest", name))
        self.assertEqual(verify(), {"2": 5, "3": 5, "4": 5})
        with self.assertRaises(ValueError):
            verify(xml.stat().st_mtime_ns)
        xml.write_text(xml.read_text().replace('skipped="0"', 'skipped="1"'))
        with self.assertRaises(ValueError):
            verify()
        xml.write_text(xml.read_text().replace('skipped="1"', 'skipped="0"'))
        (folder / "TEST-MinimalConsumerTest.xml").unlink()
        with self.assertRaises(ValueError):
            verify()
