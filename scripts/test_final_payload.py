"""Release qualification must fail closed even after a successful rehearsal."""
from pathlib import Path
import subprocess
import tempfile
import unittest
from zipfile import ZipFile

from api_inputs import ARTIFACTS, sha, write
from final_payload import evidence_hashes, extract, failure_details, handoff, example_counts
from test_central_bundle import fixture_files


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
        files = ["consumer-manifest.json", "api-compatibility/review.json"]
        for folder in ("api-compatibility", "configuration-metadata"):
            files.extend(f"{folder}/{name}.json" for name in ("status", "report", "findings"))
        for boot in "234":
            files.extend((f"example-spring-boot{boot}.json", f"upgrade/boot{boot}/report.json",
                          f"upgrade/direct/boot{boot}/report.json"))
        files.extend(f"upgrade/logging/{mode}/report.json" for mode in ("module", "pom"))
        for name in files:
            (evidence / name).parent.mkdir(parents=True, exist_ok=True)
            write(evidence / name, {})
        path = evidence / "report.json"
        report = dict(self.identity, status="complete", manifest=sha(evidence / files[0]), historical=3, direct=3,
                      inputs={name: {} for name in ARTIFACTS}, evidence=evidence_hashes(evidence),
                      examples={"2": 1, "3": 2, "4": 3}, logging=["module", "pom"])
        for key, wrong in (("inputKind", "rehearsal"), ("status", "incomplete"), ("verificationRun", "100-1"),
                           ("candidate", "0.57.0-SNAPSHOT"), ("candidateRevision", "0" * 40),
                           ("manifest", ""), ("bundleSha256", "d" * 64), ("historical", 2), ("direct", 2),
                           ("examples", {"2": 1, "3": 2, "4": 0}), ("logging", ["pom"])):
            with self.subTest(field=key), self.assertRaises(ValueError):
                write(path, {**report, key: wrong})
                handoff(path, self.archive, self.identity, sha(path))
        write(path, report)
        digest = sha(path)
        handoff(path, self.archive, self.identity, digest)
        with self.assertRaisesRegex(ValueError, "summary"):
            handoff(path, self.archive, self.identity, "0" * 64)
        for name in ("consumer-manifest.json", "upgrade/direct/boot3/report.json", "api-compatibility/review.json"):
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
