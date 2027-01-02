"""Exercise upload and announcement boundaries without GitHub or Portal access."""
import hashlib
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import release_receipt as rr
from test_final_payload import qualification_summary


def pack(files):
    output = io.BytesIO()
    with ZipFile(output, "w") as archive:
        for name, contents in files.items():
            archive.writestr(name, contents)
    return output.getvalue()


class ReceiptTest(unittest.TestCase):
    def setUp(self):
        self.repo = "owner/project"
        self.sha = "a" * 40
        self.notes = b"reviewed notes\n"
        self.receipt = dict(schema=1, repo=self.repo, workflow=self.sha, event="workflow_dispatch",
                            ref="refs/heads/main", run="321", attempt="2", mode="USER_MANAGED",
                            deployment="b716c280-3a5a-4631-bb12-52144ba94a73", version="0.58.0",
                            candidate=self.sha, source="", eventSha=self.sha,
                            provenance=dict(candidate=self.sha, version="0.58.0", repository=self.repo,
                                            event="workflow_dispatch", ref="refs/heads/main",
                                            pullRequest={"number": 67}, workflows=[{}, {}]),
                            bundle="3", digest="b" * 64, evidence="4", report="c" * 64,
                            notes=hashlib.sha256(self.notes).hexdigest())
        self.run = dict(id=321, run_attempt=2, path=".github/workflows/release-central.yml",
                        repository=dict(full_name=self.repo), head_repository=dict(full_name=self.repo),
                        event="workflow_dispatch", head_sha=self.sha, head_branch="main")
        self.jobs = [dict(name=rr.UPLOAD_JOB, conclusion="success", run_attempt=2,
                          steps=[dict(name=rr.SAVE_RECEIPT, conclusion="success")])]
        self.refs = {"refs/tags/central-upload/0.58.0": self.sha}

    def verify(self):
        rr.validate(self.receipt, self.repo, "321", "2", self.run, self.jobs)

    def test_only_successful_upload_from_pinned_attempt(self):
        self.verify()
        for obj, bad in [(self.run, dict(id=3, run_attempt=1, event="pull_request",
                                        repository=dict(full_name="another/project"), head_sha="d"*40,
                                        head_branch="feature", path=".github/workflows/other.yml")),
                         (self.receipt, dict(workflow="d"*40, candidate="d"*40, ref="refs/heads/other",
                                             mode="dry_run", attempt="1", provenance={}, digest="",
                                             version="0.58.0-SNAPSHOT", evidence="", deployment="")),
                         (self.jobs[0], dict(conclusion="failure", steps=[], run_attempt=1))]:
            for key, value in bad.items():
                with self.subTest(key=key), patch.dict(obj, {key: value}), self.assertRaises(ValueError):
                    self.verify()

    def test_tag_and_historical_anchors(self):
        self.run.update(event="push", head_branch="v0.58.0")
        self.receipt.update(event="push", ref="refs/tags/v0.58.0")
        self.receipt["provenance"].update(event="push", ref="refs/tags/v0.58.0")
        self.verify()
        with self.assertRaises(ValueError):
            rr.check_refs(self.receipt, self.refs)
        self.refs["refs/tags/v0.58.0^{}"] = self.sha
        rr.check_refs(self.receipt, self.refs)
        with patch.dict(self.receipt, eventSha="f"*40), patch.dict(self.run, head_sha="f"*40):
            self.verify()
            self.refs["refs/tags/v0.58.0"] = "f"*40
            rr.check_refs(self.receipt, self.refs)
            self.refs["refs/tags/v0.58.0"] = "e"*40
            with self.assertRaises(ValueError):
                rr.check_refs(self.receipt, self.refs)
        self.receipt.update(source="d"*40, candidate="e"*40, provenance={}, evidence="", report="")
        with self.assertRaises(ValueError):
            self.verify()
        self.run.update(event="workflow_dispatch", head_branch="main")
        self.receipt.update(event="workflow_dispatch", ref="refs/heads/main")
        self.verify()
        refs = {"refs/tags/central-upload/0.58.0": "e"*40, "refs/tags/milestone/0.58.0": "d"*40,
                "refs/heads/release/0.58.0": "e"*40}
        rr.check_refs(self.receipt, refs)
        for key in refs:
            with patch.dict(refs, {key: self.sha}), self.assertRaises(ValueError):
                rr.check_refs(self.receipt, refs)

    def test_verify_artifact_identity_and_digest_before_extraction(self):
        archive = io.BytesIO()
        with ZipFile(archive, "w") as z:
            z.writestr("receipt.json", json.dumps(self.receipt))
        data = archive.getvalue()
        meta = dict(id=5, name="receipt-321-2", expired=False,
                    digest="sha256:" + hashlib.sha256(data).hexdigest())
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp)
            for key, val in (("id", 1), ("expired", True), ("digest", "wrong"), ("name", "receipt-321-1")):
                with patch.dict(meta, {key: val}), self.assertRaises(ValueError):
                    rr.extract([meta], "receipt-321-2", "5", dest, lambda _: data)
                self.assertFalse((dest / "receipt.json").exists())
            rr.extract([meta], "receipt-321-2", "5", dest, lambda _: data)
            self.assertEqual(json.loads((dest / "receipt.json").read_bytes()), self.receipt)

    def test_no_overwrite_or_latest_regression(self):
        def payload(existing):
            return rr.announcement(self.receipt, self.notes, self.refs, existing)
        current = payload([])
        self.assertEqual(current["make_latest"], "true")
        self.assertEqual(current["target_commitish"], self.sha)
        self.assertEqual(payload([dict(tag_name="v0.59.0")])["make_latest"], "false")
        with self.assertRaises(ValueError):
            payload([current])
        self.refs["refs/tags/v0.58.0"] = self.sha
        self.assertIsNone(payload([current]))
        for conflict in (dict(draft=True), dict(body="changed"), dict(name="edited")):
            with self.assertRaises(ValueError):
                payload([{**current, **conflict}])
        with patch.dict(self.receipt, dict(source="d"*40)):
            self.assertEqual(payload([])["make_latest"], "false")
        with patch.dict(self.receipt, dict(version="0.60.0-rc.1")):
            self.assertTrue(payload([])["prerelease"])
            self.assertEqual(payload([])["make_latest"], "false")
        with self.assertRaises(ValueError):
            rr.announcement(self.receipt, b"wrong", self.refs, [])

    def test_receipt_round_trip_and_replaced_artifact(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            bundle = b"signed historical payload"
            env = dict(GITHUB_REPOSITORY=self.repo, GITHUB_SHA=self.sha, GITHUB_EVENT_NAME="workflow_dispatch",
                       GITHUB_REF="refs/heads/main", GITHUB_RUN_ID="321", GITHUB_RUN_ATTEMPT="2",
                       PUBLISHING_TYPE="AUTOMATIC", DEPLOYMENT_ID=self.receipt["deployment"],
                       RELEASE_VERSION="0.12.3", BUILD_COMMIT="b"*40, SOURCE_COMMIT="d"*40, PROVENANCE="",
                       BUNDLE_ID="3", BUNDLE_SHA256=hashlib.sha256(bundle).hexdigest(),
                       EVIDENCE_ID="", REPORT_SHA256="", RUNNER_TEMP=tmp, GITHUB_OUTPUT=str(root / "out"))

            def git(*args):
                if args[0] == "rev-list":
                    return (self.sha + "\n" + env["SOURCE_COMMIT"]).encode()
                if args[0] == "show":
                    self.assertEqual(args[1], env["BUILD_COMMIT"] + ":docs/releases/v0.12.3.md")
                    return self.notes
                return self.sha.encode()

            with patch.dict(os.environ, env), patch.object(rr, "git", git):
                for mode in ("prepare", "record"):
                    with patch.object(rr.sys, "argv", ["release_receipt.py", mode]):
                        rr.main()
                digest = (root / "out").read_text().strip().split("=")[1]
                contents = (root / "receipt.json").read_bytes()
                self.assertEqual(hashlib.sha256(contents).hexdigest(), digest)
                self.jobs.append(dict(name=f"Receipt artifact-id 7 sha256 {digest}", run_attempt=2,
                                      conclusion="success"))
                archives = {7: pack({"receipt.json": contents}),
                            3: pack({"hazelcast-toolkit-0.12.3-central-bundle.zip": bundle})}
                artifacts = [dict(id=i, name=name, digest="sha256:" + hashlib.sha256(archives[i]).hexdigest(),
                                  expired=False) for i, name in [(7, "receipt-321-2"), (3, "central-bundle-0.12.3-2")]]

                def api(path):
                    if path.endswith("/zip"):
                        return archives[int(path.split("/")[-2])]
                    values = {"actions/runs/321/attempts/2": self.run,
                              "actions/runs/321/attempts/2/jobs?per_page=100": dict(jobs=self.jobs),
                              "actions/runs/321/artifacts?per_page=100": dict(artifacts=artifacts)}
                    return json.dumps(values[path]).encode()

                with patch.object(rr, "api", api):
                    r, got = rr.load_receipt(root / "valid", "321", "2")
                    self.assertEqual(got, digest)
                    self.assertEqual(r["candidate"], env["BUILD_COMMIT"])
                    self.assertEqual(r["deployment"], env["DEPLOYMENT_ID"])
                    with patch.dict(artifacts[0], id=8), self.assertRaisesRegex(ValueError, "Artifact ID"):
                        rr.load_receipt(root / "replaced", "321", "2")
                    with self.assertRaisesRegex(ValueError, "Receipt changed"):
                        rr.load_receipt(root / "changed", "321", "2", "0"*64)

    def test_ordinary_receipt_replays_retained_handoff_without_rebuilding(self):
        version = "0.59.0"
        bundle = b"original signed bundle"
        digest = hashlib.sha256(bundle).hexdigest()
        identity = dict(inputKind="signed", candidate=version, candidateRevision=self.sha,
                        verificationRun="321-2-release", bundleSha256=digest)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            qualification = root / "qualification"
            summary = qualification_summary(qualification, identity)
            retained = "upgrade/retained/boot3/report.json"
            original = {name: (qualification / name).read_bytes() for name in summary["evidence"]}

            def replay(case, summary, files):
                report = json.dumps(summary).encode()
                receipt = dict(self.receipt, version=version, provenance=dict(self.receipt["provenance"], version=version),
                               digest=digest, report=hashlib.sha256(report).hexdigest())
                contents = json.dumps(receipt).encode()
                seal = hashlib.sha256(contents).hexdigest()
                jobs = [*self.jobs, dict(name=f"Receipt artifact-id 7 sha256 {seal}", run_attempt=2, conclusion="success")]
                artifact_files = {7: ("receipt-321-2", pack({"receipt.json": contents})),
                                  3: (f"central-bundle-{version}-2",
                                      pack({f"hazelcast-toolkit-{version}-central-bundle.zip": bundle})),
                                  4: ("final-payload-321-2", pack({**files, "report.json": report}))}
                artifacts = [dict(id=i, name=name, digest="sha256:" + hashlib.sha256(data).hexdigest(), expired=False)
                             for i, (name, data) in artifact_files.items()]

                def api(path):
                    if path.endswith("/zip"):
                        return artifact_files[int(path.split("/")[-2])][1]
                    return json.dumps({"actions/runs/321/attempts/2": self.run,
                                       "actions/runs/321/attempts/2/jobs?per_page=100": dict(jobs=jobs),
                                       "actions/runs/321/artifacts?per_page=100": dict(artifacts=artifacts)}[path]).encode()

                with patch.dict(os.environ, GITHUB_REPOSITORY=self.repo), patch.object(rr, "api", api), \
                        patch.object(rr, "git", return_value=self.sha.encode()), \
                        patch.object(rr, "notes", return_value=self.notes):
                    self.assertEqual(rr.load_receipt(root / case, "321", "2"), (receipt, seal))

            replay("valid", summary, original)
            with self.assertRaisesRegex(ValueError, "Missing final evidence"):
                replay("missing", summary, {name: data for name, data in original.items() if name != retained})
            with self.assertRaisesRegex(ValueError, "Qualification evidence changed"):
                replay("tampered", summary, {**original, retained: b"{}"})
            with self.assertRaisesRegex(ValueError, "Incomplete or stale signed qualification"):
                replay("legacy-summary", {key: value for key, value in summary.items() if key != "retained"}, original)

    def test_matching_announcement_never_posts_twice(self):
        self.refs["refs/tags/v0.58.0"] = self.sha
        existing = []
        def api(path, body=None):
            if body is None:
                return json.dumps(existing)
            self.assertEqual(path, "releases")
            existing.append(dict(body, html_url="https://example.test/release"))
            return json.dumps(existing[-1])

        with patch.object(rr, "api", api), patch.object(rr, "remote_refs", return_value=self.refs), \
                patch.object(rr, "notes", return_value=self.notes):
            self.assertEqual(rr.announce(self.receipt), rr.announce(self.receipt))
            self.assertEqual(len(existing), 1)
