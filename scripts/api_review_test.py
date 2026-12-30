"""Focused API review controls; no build outputs or Java tools required."""

import copy
import json
import unittest
from pathlib import Path

from api_review import fingerprint, validate


ROOT = Path(__file__).resolve().parents[1]
BOOT3 = "hazelcast-toolkit-spring-boot3"
EMPTY = "hazelcast-toolkit-core"
OWNER = "io.github.javaquasar.hazelcast.toolkit.springboot3.config.FixtureConfiguration"
# Keep the test inventory independent of the register, including empty pairs.
ARTIFACTS = ["hazelcast-toolkit-" + suffix for suffix in (
    "core", "metrics-spring", "runtime", "scan-api", "scan-reflections",
    "spring-boot2", "spring-boot3", "spring-boot4", "spring-common", "test",
)]


class ReviewTest(unittest.TestCase):
    def setUp(self):
        self.item = {
            "symbol": OWNER + "#springCacheManager", "category": "method",
            "descriptor": "(Ljavax/cache/CacheManager;)Lorg/springframework/cache/CacheManager;",
            "status": "UNCHANGED", "severity": "review",
            "changes": ["ANNOTATION_ADDED"],
            "details": ["annotation org.springframework.boot.autoconfigure.condition.ConditionalOnClass: NEW",
                        "element value: NEW"],
            "binaryCompatible": True, "sourceCompatible": True,
            "bridge": False, "synthetic": False, "deprecated": False,
        }
        self.modules = {name: {"types": 1, "findings": []} for name in ARTIFACTS}
        self.modules[BOOT3]["findings"] = [self.item]
        self.register = {"schema": 1, "modules": {}, "retainedNotes": []}
        for name in ARTIFACTS:
            self.register["modules"][name] = {"owner": name.removeprefix("hazelcast-"), "groups": []}
        self.decision = {
            "id": "jcache-adapter", "classification": "framework-wiring",
            "reason": "Only create the Spring Cache adapter when the optional adapter class is available.",
            "evidence": ["docs/upgrade-guide.md#optional-jcache"],
            "action": "no-action", "guidance": "No change for callers with the adapter installed.",
            "wiring": "springCacheManager backs off without JCacheCacheManager.",
            "entries": [self.entry(self.item)],
        }
        self.register["modules"][BOOT3]["groups"].append(self.decision)

    @staticmethod
    def entry(item):
        return [item["symbol"], item["category"], item["descriptor"], fingerprint(item)]

    def rejects(self, diagnostic):
        with self.assertRaisesRegex(ValueError, diagnostic):
            validate(self.modules, self.register)

    def test_summary_includes_empty_pairs(self):
        summary = validate(self.modules, self.register)
        self.assertEqual(set(summary["modules"]), set(ARTIFACTS))
        self.assertEqual(summary["totalFindings"], 1)
        self.assertEqual(summary["totalReviewed"], 1)
        self.assertEqual(summary["modules"][EMPTY]["reviewed"], 0)
        self.assertEqual(summary["modules"][BOOT3]["classifications"], {"framework-wiring": 1})
        self.assertEqual(json.loads(json.dumps(summary)), summary)

    def test_drop_review(self):
        self.register["modules"][BOOT3]["groups"].clear()
        self.rejects(r"Missing review.*#springCacheManager")

    def test_duplicate_review_across_groups(self):
        other = copy.deepcopy(self.decision)
        other["id"] = "duplicate"
        self.register["modules"][BOOT3]["groups"].append(other)
        self.rejects(r"Duplicate review.*#springCacheManager")

    def test_duplicate_finding(self):
        self.modules[BOOT3]["findings"].append(copy.deepcopy(self.item))
        self.rejects(r"Duplicate finding.*#springCacheManager")

    def test_drop_finding(self):
        self.modules[BOOT3]["findings"].clear()
        self.rejects(r"Orphaned review.*#springCacheManager")

    def test_swap_symbol_at_equal_count(self):
        self.item["symbol"] = OWNER + "#otherCacheManager"
        self.rejects(r"Missing review.*#otherCacheManager.*; Orphaned review.*#springCacheManager")

    def test_descriptor_drift(self):
        self.item["descriptor"] = "()V"
        self.rejects(r"Missing review.*\(\)V; Orphaned review.*Ljavax/cache/CacheManager;")

    def test_category_drift(self):
        self.item.update(category="overload", status="NEW")
        self.rejects(r"Missing review.*\[overload\].*Orphaned review.*\[method\]")

    def test_annotation_drift_with_same_identity(self):
        self.item["details"][0] = "annotation org.springframework.boot.autoconfigure.condition.ConditionalOnBean: NEW"
        self.rejects(r"Changed details.*#springCacheManager")

    def test_status_and_synthetic_drift(self):
        for field, value in (("status", "MODIFIED"), ("synthetic", True), ("bridge", True),
                             ("deprecated", True), ("changes", ["ANNOTATION_MODIFIED"])):
            with self.subTest(field=field):
                before = self.item[field]
                self.item[field] = value
                self.rejects(r"Changed details.*#springCacheManager")
                self.item[field] = before

    def test_fingerprint_ignores_json_object_and_normalized_detail_order(self):
        other = dict(reversed(list(self.item.items())))
        other["details"] = list(reversed(other["details"]))
        self.assertEqual(fingerprint(other), fingerprint(self.item))
        self.modules[BOOT3]["findings"] = [other]
        validate(self.modules, self.register)

    def test_incompatible_finding_cannot_be_reviewed_even_with_updated_digest(self):
        for flag, severity in (("binaryCompatible", "binary"), ("sourceCompatible", "source")):
            for label in (severity, "review"):
                with self.subTest(flag=flag, label=label):
                    self.item.update({flag: False, "severity": label})
                    self.decision["entries"] = [self.entry(self.item)]
                    self.rejects(rf"{severity.capitalize()} compatibility risk.*#springCacheManager")
                    self.item.update({flag: True, "severity": "review"})

    def test_removed_or_replaced_descriptor_cannot_be_reviewed(self):
        self.item["previousDescriptor"] = "()V"
        self.decision["entries"] = [self.entry(self.item)]
        self.rejects(r"Replaced descriptor.*#springCacheManager")
        del self.item["previousDescriptor"]
        self.item["status"] = "REMOVED"
        self.decision["entries"] = [self.entry(self.item)]
        self.rejects(r"Removed declaration.*#springCacheManager")

    def test_missing_empty_pair_on_both_sides(self):
        del self.modules[EMPTY]
        del self.register["modules"][EMPTY]
        self.rejects(r"Finding module inventory.*hazelcast-toolkit-core")

    def test_decision_fields_are_required_and_valid(self):
        for field, bad in (("classification", "stable"), ("reason", " "), ("evidence", []),
                           ("evidence", ["../test.java"]), ("action", "unresolved"),
                           ("guidance", None), ("wiring", ""), ("entries", [])):
            with self.subTest(field=field, bad=bad):
                before = self.decision[field]
                self.decision[field] = bad
                self.rejects(field)
                self.decision[field] = before
        self.register["modules"][BOOT3]["owner"] = "toolkit-core"
        self.rejects(r"owner.*toolkit-spring-boot3")

    def test_no_wildcard_or_bad_fingerprint(self):
        self.decision["entries"][0][0] = OWNER + "#*"
        self.rejects(r"Invalid symbol")
        self.decision["entries"][0] = self.entry(self.item)
        self.decision["entries"][0][-1] = "abc"
        self.rejects(r"Invalid fingerprint")

    def test_malformed_findings_have_value_error_diagnostics(self):
        self.item["sourceCompatible"] = "true"
        self.rejects("sourceCompatible must be boolean")
        self.item["sourceCompatible"] = True
        self.item["details"] = "not an array"
        self.rejects("details must be an array")
        del self.item["details"]
        self.item["descriptor"] = "(broken)V"
        self.rejects("Invalid descriptor")

    def test_evidence_gaps_are_visible_in_coverage(self):
        self.decision["evidenceGap"] = "No focused test of the combined conditions."
        summary = validate(self.modules, self.register)
        self.assertEqual(summary["modules"][BOOT3]["evidenceGaps"],
                         {"jcache-adapter": self.decision["evidenceGap"]})

    def test_checked_in_register_references_repository_evidence(self):
        register = json.loads((ROOT / "gradle/api-review.json").read_text(encoding="utf-8"))
        self.assertEqual(set(register["modules"]), set(ARTIFACTS))
        retained = {name for note in register["retainedNotes"] for name in note["symbols"]}
        self.assertEqual(retained, {
            "io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner",
            "io.github.javaquasar.hazelcast.toolkit.scan.reflections.compat.CompactClassesScanner",
            "io.github.javaquasar.hazelcast.toolkit.scan.reflections.compat.CompactScanResult",
        })
        groups = [group for module in register["modules"].values() for group in module["groups"]]
        self.assertTrue(groups)
        for decision in groups + register["retainedNotes"]:
            for reference in decision["evidence"]:
                with self.subTest(reference=reference):
                    path, _, anchor = reference.partition("#")
                    source = ROOT / path
                    self.assertTrue(source.is_file(), reference)
                    if anchor and source.suffix == ".java":
                        self.assertRegex(source.read_text(encoding="utf-8"), rf"\b{anchor}\s*\(")


if __name__ == "__main__":
    unittest.main()
