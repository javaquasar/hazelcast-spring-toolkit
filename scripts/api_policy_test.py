"""Compatibility policy controls, independent of the historical Java baseline."""

import sys
import unittest
from copy import deepcopy

from api_policy import (BOOTS, HAZELCAST, assess, check_comparisons, check_consumers, check_evidence,
                        check_grid, contract_cases, fingerprint, observations, review_snapshot)
from api_inputs import ROOT, sha, write
from api_review_gate import load
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch


class VersionPolicyTest(unittest.TestCase):
    def setUp(self):
        self.before = {"metrics.enabled": False}
        self.after = {"metrics.enabled": True}
        self.change = dict(id="metrics.enabled", owner="runtime", scope="protected",
                           kind="incompatible", before=False, after=True,
                           evidence="omitted-key", migration="Disable the setting explicitly.")

    def assess(self, target, records=None):
        rows = [self.change] if records is None else records
        return assess("1.9.0", target, self.before, self.after,
                      [dict(previous="1.9.0", target=target, **r) for r in rows], {"omitted-key"})

    def test_explicit_no_change_is_bound_to_both_versions(self):
        record = dict(self.change, id="inventory", previous="1.9.0", target="1.9.1", kind="no-change",
                      before=fingerprint({}), after=fingerprint({}))
        self.assertEqual(assess("1.9.0", "1.9.1", {}, {}, [record], {"omitted-key"}), "patch")
        for invalid in ([], [dict(record, previous="1.8.0")], [dict(record, target="1.10.0")]):
            with self.assertRaises(ValueError):
                assess("1.9.0", "1.9.1", {}, {}, invalid, {"omitted-key"})

    def test_omitted_default_breaks_without_descriptor_change(self):
        with self.assertRaisesRegex(ValueError, "major"):
            self.assess("1.10.0")
        self.assertEqual(self.assess("2.0.0"), "major")
        for kind in ("fix", "addition", "deprecation"):
            with self.subTest(kind=kind), self.assertRaises(ValueError):
                self.assess("1.10.0", [dict(self.change, kind=kind)])

    def test_protected_observations_are_not_just_counts(self):
        for name, old, new in (("readiness", 503, 200), ("bean", True, False),
                               ("meter", ["hits", "kind"], ["hits", "type"]),
                               ("http", ["status", "name"], ["status"])):
            self.before, self.after = {name: old}, {name: new}
            with self.subTest(name=name), self.assertRaises(ValueError):
                self.assess("1.10.0", [dict(self.change, id=name, before=old, after=new, kind="fix")])

    def test_addition_and_deprecation_require_minor(self):
        self.before = {}
        self.change.update(kind="addition", before=None)
        with self.assertRaisesRegex(ValueError, "minor"):
            self.assess("1.9.1")
        self.assertEqual(self.assess("1.10.0"), "minor")
        self.before = self.after.copy()
        self.change.update(kind="deprecation", before=True)
        with self.assertRaisesRegex(ValueError, "minor"):
            self.assess("1.9.1")
        self.assertEqual(self.assess("1.10.0"), "minor")

    def test_mixed_changes_use_strongest_even_when_reordered(self):
        self.before["fix"] = self.after["fix"] = "same contract"
        self.after["new-meter"] = "opt-in"
        fix = dict(self.change, id="fix", before="same contract", after="same contract", kind="fix")
        added = dict(self.change, id="new-meter", before=None, after="opt-in", kind="addition")
        self.assertEqual(assess("1.9.0", "1.9.1", {"fix": fix["before"]}, {"fix": fix["after"]},
                                [dict(fix, previous="1.9.0", target="1.9.1")], {"omitted-key"}), "patch")
        for changes in ([added, fix, self.change], [self.change, fix, added]):
            self.assertEqual(self.assess("2.0.0", changes), "major")
            with self.assertRaisesRegex(ValueError, "major"):
                self.assess("1.10.0", changes)

    def test_invalid_or_incomplete_decisions(self):
        for edits in (dict(owner=" "), dict(kind="none"), dict(evidence="missing"), dict(before=0),
                      dict(scope="unclear"), dict(migration=""), dict(after=False), dict(id="unknown")):
            with self.subTest(edits=edits), self.assertRaises(ValueError):
                self.assess("2.0.0", [dict(self.change, **edits)])
        for records in ([], [self.change, self.change]):
            with self.assertRaises(ValueError):
                self.assess("2.0.0", records)
        for target in ("1.8.0", "1.9.0", "0.55.0-SNAPSHOT"):
            with self.assertRaises(ValueError):
                self.assess(target)

    def test_major_does_not_authorize_removal(self):
        self.after = {}
        with self.assertRaisesRegex(ValueError, "removal"):
            self.assess("2.0.0", [dict(self.change, after=None)])


class SnapshotPolicyTest(unittest.TestCase):
    def setUp(self):
        self.review = load(ROOT / "gradle/compatibility-policy.json")
        self.inputs = {name: {"fixtures": []} for name in self.review["inventories"]}
        self.review["inventories"] = {name: fingerprint(data) for name, data in self.inputs.items()}
        self.version = self.review["candidate"]

    def test_inventory_and_review_are_required(self):
        self.assertEqual(self.version, "1.0.0-SNAPSHOT")
        self.assertEqual(self.review["baseline"], "0.70.0-SNAPSHOT")
        for baseline in ("0.55.0-SNAPSHOT", "0.69.0-SNAPSHOT"):
            with self.subTest(baseline=baseline), self.assertRaises(ValueError):
                review_snapshot(dict(self.review, baseline=baseline), self.version, self.inputs)
        for candidate in ("0.70.0-SNAPSHOT", "1.0.0"):
            with self.subTest(candidate=candidate), self.assertRaisesRegex(ValueError, "stale no-change review"):
                review_snapshot(self.review, candidate, self.inputs)
        review_snapshot(self.review, self.version, self.inputs)
        for field in ("candidate", "baseline", "decision"):
            with self.subTest(field=field), self.assertRaises(ValueError):
                review_snapshot(dict(self.review, **{field: "wrong"}), self.version, self.inputs)
        for field in self.inputs:
            drift = deepcopy(self.inputs)
            drift[field]["fixtures"].append("drift")
            with self.subTest(field=field), self.assertRaises(ValueError):
                review_snapshot(self.review, self.version, drift)
        for evidence in ({}, dict(self.review["evidence"], meters=" "), dict(self.review["evidence"], extra="x")):
            with self.assertRaises(ValueError):
                review_snapshot(dict(self.review, evidence=evidence), self.version, self.inputs)

    def test_identity_must_match_every_field(self):
        identity = dict(candidate=self.version, candidateRevision="abc", manifest="hash", verificationRun="100-2")
        report = dict(identity, status="complete")
        check_evidence(report, identity)
        for key in report:
            with self.subTest(key=key), self.assertRaises(ValueError):
                check_evidence(dict(report, **{key: "stale"}), identity)

    def test_incomplete_or_replayed_comparison_is_not_evidence(self):
        identity = dict(candidate=self.version, candidateRevision="abc", manifest="hash", verificationRun="100-2")
        pins = load(ROOT / "gradle/api-baseline.json")
        data = dict(candidate=self.version, candidateRevision="abc", manifest="hash", schema=1,
                    previous=pins["version"], revision=pins["revision"],
                    run="100-2:71265d95-8c11-4127-a093-a85be74252b9")
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            api, metadata = root / "api-compatibility", root / "configuration-metadata"
            for folder in (api, metadata):
                folder.mkdir()
                write(folder / "status.json", dict(status="complete", schema=1))
                write(folder / "findings.json", [])
            write(api / "review.json", dict(data, status="complete", findings=sha(api / "findings.json"),
                                            register=sha(ROOT / "gradle/api-review.json")))
            config = dict(data, findings=[], contract=sha(ROOT / "gradle/configuration-contract.json"))
            write(metadata / "report.json", config)
            check_comparisons(root, identity)
            for edits in (dict(status="incomplete"), dict(run=data["run"].replace("100-2", "100-1"))):
                write(metadata / "report.json", dict(config, **edits))
                with self.subTest(edits=edits), self.assertRaises(ValueError):
                    check_comparisons(root, identity)

    def test_must_have_fresh_xml(self):
        with TemporaryDirectory() as tmp:
            folder = Path(tmp) / "starter/build/test-results/test"
            folder.mkdir(parents=True)
            xml = folder / "TEST-example.xml"
            xml.write_text('<testsuite name="example" tests="1" failures="0" errors="0" skipped="0">'
                           '<testcase classname="example" name="control()"/></testsuite>', encoding="utf-8")
            with patch("api_policy.contract_cases", return_value=[("test", folder, "example", ["control"])]):
                self.assertEqual(observations(0), {"test": ["starter:test:example#control"]})
                with self.assertRaisesRegex(ValueError, "Stale"):
                    observations(xml.stat().st_mtime_ns)

    def test_all_starters_and_manual_imports(self):
        cases = list(contract_cases())
        results = observations()
        expected = load(ROOT / "gradle/compatibility-policy.json")["inventories"]["observations"]
        self.assertEqual(fingerprint(results), expected)
        swapped = deepcopy(results)
        swapped["health"] = [s.replace("boot4:", "boot3:") for s in results["health"]]
        self.assertNotEqual(fingerprint(swapped), expected)
        self.assertEqual(len(set(results["diagnostics"])), 12)
        self.assertEqual(len(set(results["health"])), 6)
        for boot in "234":
            groups = {key for key, path, _, _ in cases if f"toolkit-spring-boot{boot}" in path.parts}
            self.assertEqual(groups, {"settings", "diagnostics", "health"} | ({"wiring"} if boot != "4" else set()))

    def test_grid_is_not_just_a_count(self):
        identity = dict(candidate="0.55.0-SNAPSHOT", candidateRevision="abc", manifest="hash", verificationRun="100-2")
        cells = {(b, hz): dict(boot=b, hazelcast=hz, phase="passed", version=identity["candidate"],
                               revision="abc", stage="hash")
                 for b in "234" for hz in ("5.5.0", "5.6.0", "5.7.0")}
        check_grid(cells, identity)
        cell = ("2", "5.6.0")
        for field in ("boot", "hazelcast", "stage", "phase", "version", "revision"):
            with self.subTest(field=field), self.assertRaises(ValueError):
                check_grid({**cells, cell: dict(cells[cell], **{field: "wrong"})}, identity)
        cells.pop(cell)
        with self.assertRaises(ValueError):
            check_grid(cells, identity)

    def test_consumers_require_retained_reports_on_the_same_attempt_and_inputs(self):
        with patch.object(sys, "path", [str(ROOT / "experiments/upgrade"), str(ROOT / "experiments/maven-consumer"),
                                        *sys.path]), TemporaryDirectory() as tmp:
            from test_direct import DirectReports
            from test_retained import retained_report

            samples = DirectReports()
            samples.setUp()
            identity = dict(samples.identity, candidate=self.version)
            samples.identity = identity
            root = Path(tmp)
            run = identity["verificationRun"]

            def save(name, report):
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                write(path, report)
                return path

            save("api-compatibility/report.json", dict(identity, inputs={
                name: dict(candidate=dict(hashes=pair)) for name, pair in samples.hashes.items()}))
            for boot, spring in BOOTS.items():
                for hz in HAZELCAST:
                    save(f"boot-{boot}-hazelcast-{hz}-{run}/example-spring-boot{boot}/build/logging/report.json",
                         dict(boot=boot, hazelcast=hz, phase="passed", version=self.version,
                              revision=identity["candidateRevision"], stage=identity["manifest"]))
                save(f"maven-consumers-{run}/boot{boot}.json", dict(profile=f"boot{boot}", phase="complete", run="maven"))
                save(f"upgrade-boot-{boot}-{run}/report.json", samples.historical(boot))
                save(f"direct-boot-{boot}-{run}/report.json", samples.report(boot))
                save(f"retained-boot-{boot}-{run}/report.json", retained_report(boot, spring, identity, samples.hashes))

            with patch("verify.check_reports"):
                self.assertEqual(check_consumers(root, identity),
                                 dict(gradle=9, maven=3, upgrade=3, direct=3, retained=3))
                path = root / f"retained-boot-3-{run}/report.json"
                valid = load(path)
                wrong_hashes = deepcopy(samples.hashes)
                wrong_hashes["hazelcast-toolkit-core"]["jar"] = "f" * 64
                cases = {
                    "other attempt": retained_report("3", BOOTS["3"], dict(identity, verificationRun="100-1"),
                                                     samples.hashes),
                    "other line": load(root / f"retained-boot-2-{run}/report.json"),
                    "other bytes": retained_report("3", BOOTS["3"], identity, wrong_hashes),
                    "no negative control": {key: value for key, value in valid.items() if key != "negative"},
                    "cold": samples.report("3"),
                }
                for label, report in cases.items():
                    with self.subTest(label=label), self.assertRaisesRegex(ValueError, "retained"):
                        write(path, report)
                        check_consumers(root, identity)
                path.unlink()
                with self.assertRaisesRegex(ValueError, "retained"):
                    check_consumers(root, identity)
                write(path, valid)
                save(f"retained-boot-3-100-1/report.json", cases["other attempt"])
                with self.assertRaisesRegex(ValueError, "retained"):
                    check_consumers(root, identity)


if __name__ == "__main__":
    unittest.main()
