"""Regression controls for consumer reachability and independent inventory checks."""

import unittest

from metadata_report import FINAL, RUNTIME, STARTERS, closures, reviewed


class ReportTest(unittest.TestCase):
    def setUp(self):
        self.graph = {RUNTIME: {}, "bridge": {RUNTIME: set()}, **{s: {"bridge": set()} for s in STARTERS}}
        self.contract = {"runtime": {"shared": {"flag": False, "empty": None}},
                         "legacyClient": {"network.smart-routing": True},
                         "knownGaps": {STARTERS[0]: ["network.smart-routing"]}}
        self.key = "hazelcast.client.network.smart-routing"
        self.runtime = {"hazelcast.toolkit.flag": {"defaultValue": False}, "hazelcast.toolkit.empty": {}}
        self.inventory = {RUNTIME: {FINAL: {"properties": self.runtime}}, "bridge": {}, STARTERS[0]: {}}
        for starter in STARTERS[1:]:
            self.inventory[starter] = {FINAL: {"properties": {self.key: {}}}}

    def check(self, side="candidate"):
        return reviewed(self.inventory, closures(self.graph), self.contract, side)

    def test_transitive_runtime_and_known_gap(self):
        self.assertIn(RUNTIME, closures(self.graph)[STARTERS[0]])
        for side in ("previous", "candidate"):
            gap, = self.check(side)
            self.assertEqual((self.key, side, False), (gap["key"], gap["side"], gap["blocking"]))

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
            self.inventory[starter] = {FINAL: {"properties": {self.key: {"defaultValue": False}}}}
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
        starter["META-INF/additional-spring-configuration-metadata.json"] = starter.pop(FINAL)
        self.assertEqual({"missing-resource", "missing-client-key"},
                         {i["category"] for i in self.check() if i["blocking"]})


if __name__ == "__main__":
    unittest.main()
