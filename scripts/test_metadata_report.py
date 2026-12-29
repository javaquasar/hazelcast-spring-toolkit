"""Regression controls for consumer reachability and independent inventory checks."""

import unittest

from metadata_report import FINAL, RUNTIME, STARTERS, closures, reviewed


ADDITIONAL = "META-INF/additional-spring-configuration-metadata.json"
BOOT2 = STARTERS[0]
BASELINE = "0.17.0"
CANDIDATE = "0.31.0-SNAPSHOT"


class ReportTest(unittest.TestCase):
    def setUp(self):
        self.graph = {RUNTIME: {}, "bridge": {RUNTIME: set()}, **{s: {"bridge": set()} for s in STARTERS}}
        self.contract = {"runtime": {"shared": {"flag": False, "empty": None}},
                         "candidateRuntimeTypes": {},
                         "legacyClient": {"network.smart-routing": True},
                         "legacyClientTypes": {"network.smart-routing": "java.lang.Boolean"},
                         "previousGaps": {BASELINE: {BOOT2: ["network.smart-routing"]}}}
        self.key = "hazelcast.client.network.smart-routing"
        self.definition = {"type": "java.lang.Boolean"}
        self.runtime = {"hazelcast.toolkit.flag": {"defaultValue": False}, "hazelcast.toolkit.empty": {}}
        self.inventory = {RUNTIME: {FINAL: {"properties": self.runtime}}, "bridge": {}}
        for starter in STARTERS:
            self.inventory[starter] = {FINAL: self.resource()}

    def resource(self):
        return {"properties": {self.key: self.definition.copy()}}

    def check(self, side="candidate", version=None):
        if version is None:
            version = BASELINE if side == "previous" else CANDIDATE
        return reviewed(self.inventory, closures(self.graph), self.contract, side, version)

    def blocking(self, *args):
        return {item["category"] for item in self.check(*args) if item["blocking"]}

    def test_only_pinned_previous_boot2_gap_is_advisory(self):
        self.assertIn(RUNTIME, closures(self.graph)[BOOT2])
        del self.inventory[BOOT2][FINAL]
        gap, = self.check("previous")
        self.assertEqual((BOOT2, self.key, "known-boot2-gap", False),
                         (gap["origin"], gap["key"], gap["category"], gap["blocking"]))
        self.assertEqual({"missing-client-key"}, self.blocking("previous", "0.18.0"))
        for version in (CANDIDATE, BASELINE):
            self.assertEqual({"missing-resource", "missing-client-key"}, self.blocking("candidate", version))

    def test_member_maps_required_only_in_candidate(self):
        self.contract["candidateRuntimeTypes"]["member.maps"] = "java.util.List<Settings>"
        self.assertEqual([], self.check("previous"))
        self.assertEqual({"missing-runtime-key"}, self.blocking())
        key = "hazelcast.toolkit.member.maps"
        self.runtime[key] = {"type": "java.util.Map"}
        self.assertEqual({"unexpected-runtime-type"}, self.blocking())
        self.runtime[key]["type"] = "java.util.List<Settings>"
        self.assertEqual([], self.check())

    def test_candidate_owns_final_definitions(self):
        self.assertEqual([], self.check())
        self.inventory[BOOT2][ADDITIONAL] = self.inventory[BOOT2].pop(FINAL)
        self.assertEqual({"missing-resource", "missing-client-key"}, self.blocking())
        self.inventory[BOOT2][FINAL] = {"properties": {}}
        self.inventory["bridge"][FINAL] = self.resource()
        self.assertIn("missing-client-key", self.blocking())

    def test_candidate_types_are_exact_and_required(self):
        item = self.inventory[BOOT2][FINAL]["properties"][self.key]
        for fields in ({}, {"type": "boolean"}, {"type": "java.lang.String"}):
            with self.subTest(fields=fields):
                item.clear()
                item.update(fields)
                self.assertEqual({"unexpected-legacy-type"}, self.blocking())

    def test_candidate_rejects_duplicate_and_conflicting_definitions(self):
        for module, resource in ((BOOT2, ADDITIONAL), ("bridge", FINAL), ("bridge", ADDITIONAL)):
            for fields in (self.definition, {"type": "java.lang.String", "defaultValue": False}):
                with self.subTest(module=module, resource=resource, fields=fields):
                    self.inventory[module][resource] = {"properties": {self.key: fields}}
                    self.assertIn("duplicate-client-key", self.blocking())
                    del self.inventory[module][resource]

    def test_missing_and_cyclic_dependencies(self):
        for deps in ([], ["missing"], [STARTERS[1]]):
            self.graph["bridge"] = {name: set() for name in deps}
            with self.assertRaises(ValueError):
                closures(self.graph)

    def test_exclusion_only_applies_to_one_path(self):
        self.graph[STARTERS[0]] = {"bridge": {RUNTIME}}
        with self.assertRaisesRegex(ValueError, "Missing runtime"):
            closures(self.graph)
        self.graph[STARTERS[0]][RUNTIME] = set()
        self.assertIn(RUNTIME, closures(self.graph)[STARTERS[0]])
        self.assertIn(RUNTIME, closures(self.graph)[STARTERS[1]])

    def test_new_and_existing_legacy_defaults_must_match(self):
        for starter in STARTERS[:2]:
            self.inventory[starter][FINAL]["properties"][self.key]["defaultValue"] = False
        for side in ("previous", "candidate"):
            self.assertEqual(2, sum(i["blocking"] for i in self.check(side)))
        self.inventory[STARTERS[0]][FINAL]["properties"][self.key]["defaultValue"] = True
        self.assertEqual(1, sum(i["blocking"] for i in self.check()))

    def test_identical_omission_is_not_a_pass(self):
        del self.runtime["hazelcast.toolkit.flag"]
        for side in ("previous", "candidate"):
            self.assertEqual(["missing-runtime-key"], [i["category"] for i in self.check(side) if i["blocking"]])

    def test_default_presence_and_type(self):
        self.runtime["hazelcast.toolkit.flag"]["defaultValue"] = 0
        self.runtime["hazelcast.toolkit.empty"]["defaultValue"] = None
        self.assertEqual(2, sum(item["blocking"] for item in self.check()))

    def test_additional_resource_cannot_replace_final(self):
        starter = self.inventory[STARTERS[1]]
        starter[ADDITIONAL] = starter.pop(FINAL)
        self.assertEqual({"missing-resource", "missing-client-key"},
                         {i["category"] for i in self.check() if i["blocking"]})

    def test_candidate_first_start_descriptions_belong_to_final_owner(self):
        self.contract["firstStartTypes"] = {self.key: "java.lang.Boolean"}
        self.assertIn("missing-startup-description", self.blocking())
        self.assertFalse(self.blocking("previous"))
        for starter in STARTERS:
            self.inventory[starter][FINAL]["properties"][self.key]["description"] = "Client routing."
        self.assertFalse(self.blocking())
        item = self.inventory[STARTERS[1]][FINAL]["properties"][self.key]
        self.inventory[STARTERS[1]][ADDITIONAL] = {"properties": {self.key: item.copy()}}
        item["description"] = "   "
        self.assertIn("missing-startup-description", self.blocking())
        item["type"] = "java.lang.String"
        self.assertIn("unexpected-startup-type", self.blocking())

    def test_candidate_mode_requires_the_runtime_hint_and_all_options(self):
        key = "hazelcast.toolkit.instance.mode"
        self.contract["firstStartTypes"] = {key: "Mode"}
        self.runtime[key] = {"type": "Mode", "description": "Startup mode."}
        self.assertIn("unexpected-startup-modes", self.blocking())
        values = [{"value": v, "description": v} for v in ("CLIENT", "MEMBER", "NONE")]
        self.inventory[RUNTIME][FINAL]["hints"] = {key: {"values": values}}
        self.assertFalse(self.blocking())
        self.inventory[BOOT2][FINAL]["properties"][key] = {"type": "Mode"}
        self.assertFalse(self.blocking())
        values.pop()
        self.assertIn("unexpected-startup-modes", self.blocking())


if __name__ == "__main__":
    unittest.main()
