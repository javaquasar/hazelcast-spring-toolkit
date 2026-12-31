"""Regression controls for consumer reachability and independent inventory checks."""

import json
import unittest
from copy import deepcopy
from pathlib import Path
from unittest.mock import patch

from metadata_report import FINAL, RUNTIME, STARTERS, closures, report, reviewed


ADDITIONAL = "META-INF/additional-spring-configuration-metadata.json"
BOOT2, BOOT3, BOOT4 = STARTERS
OPT_IN = "hazelcast.toolkit.multi-client.enabled"
MEMBER_MAPS = "hazelcast.toolkit.member.maps"
MAP_TYPE = "java.util.List<Settings>"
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

    def reasons(self, key, side="candidate"):
        return {(i["origin"], i["category"], i["resource"])
                for i in self.check(side) if i["blocking"] and i["key"] == key}

    def add_opt_in(self):
        definition = {"type": "java.lang.Boolean", "defaultValue": False}
        self.contract["experimentalStarterProperties"] = {OPT_IN: {"owner": BOOT3, **definition}}
        self.inventory[BOOT3][FINAL]["properties"][OPT_IN] = definition.copy()
        self.inventory[BOOT3][ADDITIONAL] = {"properties": {OPT_IN: definition.copy()}}

    def test_experimental_final_type_and_default(self):
        self.add_opt_in()
        self.assertEqual([], self.check())
        properties = self.inventory[BOOT3][FINAL]["properties"]
        for fields, reason in (
                ({"type": "java.lang.String", "defaultValue": False}, "unexpected-experimental-type"),
                ({"type": "java.lang.Boolean"}, "unexpected-experimental-default"),
                *(({"type": "java.lang.Boolean", "defaultValue": value}, "unexpected-experimental-default")
                  for value in (True, None, 0, "false"))):
            with self.subTest(fields=fields):
                properties[OPT_IN] = fields
                self.assertEqual({(BOOT3, reason, FINAL)}, self.reasons(OPT_IN))

    def test_reviewed_additions_are_not_deprecated(self):
        self.add_opt_in()
        self.contract["candidateRuntimeTypes"]["member.maps"] = MAP_TYPE
        self.runtime[MEMBER_MAPS] = {"type": MAP_TYPE}
        for owner, resource, key in ((BOOT3, FINAL, OPT_IN), (BOOT3, ADDITIONAL, OPT_IN),
                                     (RUNTIME, FINAL, MEMBER_MAPS), (BOOT2, FINAL, self.key)):
            item = self.inventory[owner][resource]["properties"][key]
            for field, value in (("deprecated", True), ("deprecation", {"level": "error"})):
                with self.subTest(owner=owner, resource=resource, field=field):
                    item[field] = value
                    self.assertEqual({(owner, "unexpected-deprecation", resource)}, self.reasons(key))
                    del item[field]

    def test_optional_experimental_input_must_match_when_present(self):
        self.add_opt_in()
        item = self.inventory[BOOT3][ADDITIONAL]["properties"][OPT_IN]
        item.update(type="java.lang.String", defaultValue=None)
        self.assertEqual({(BOOT3, "unexpected-experimental-type", ADDITIONAL),
                          (BOOT3, "unexpected-experimental-default", ADDITIONAL)}, self.reasons(OPT_IN))
        del self.inventory[BOOT3][ADDITIONAL]
        self.assertEqual([], self.check())

    def test_experimental_input_alone_is_not_final_and_old_side_is_clean(self):
        self.add_opt_in()
        del self.inventory[BOOT3][FINAL]["properties"][OPT_IN]
        self.assertEqual({(BOOT3, "missing-experimental-key", FINAL)}, self.reasons(OPT_IN))
        self.assertEqual([], self.check("previous"))

    def test_experimental_move_preserves_count_but_fails_ownership_and_visibility(self):
        self.add_opt_in()
        old_count = sum(len(self.inventory[s][FINAL]["properties"]) for s in STARTERS)
        item = self.inventory[BOOT3][FINAL]["properties"].pop(OPT_IN)
        self.inventory[BOOT4][FINAL]["properties"][OPT_IN] = item
        self.assertEqual(old_count, sum(len(self.inventory[s][FINAL]["properties"]) for s in STARTERS))
        self.assertEqual({(BOOT3, "missing-experimental-key", FINAL),
                          (BOOT4, "wrong-experimental-owner", FINAL),
                          (BOOT4, "unexpected-experimental-exposure", FINAL)}, self.reasons(OPT_IN))

    def test_same_count_substitution_does_not_cover_experimental_key(self):
        self.add_opt_in()
        properties = self.inventory[BOOT3][FINAL]["properties"]
        replacement = "hazelcast.toolkit.multi-client.unreviewed"
        properties[replacement] = properties.pop(OPT_IN)
        self.assertEqual({(BOOT3, "missing-experimental-key", FINAL)}, self.reasons(OPT_IN))
        self.assertEqual({(BOOT3, "outside-inventory", FINAL)}, self.reasons(replacement))

    def test_experimental_wrong_dependency_origin_even_with_correct_type_and_default(self):
        self.add_opt_in()
        self.inventory["bridge"][FINAL] = {
            "properties": {OPT_IN: self.inventory[BOOT3][FINAL]["properties"].pop(OPT_IN)}}
        self.assertEqual({(BOOT3, "missing-experimental-key", FINAL),
                          ("bridge", "wrong-experimental-owner", FINAL),
                          (BOOT2, "unexpected-experimental-exposure", FINAL),
                          (BOOT4, "unexpected-experimental-exposure", FINAL)}, self.reasons(OPT_IN))
        self.assertFalse(self.blocking("previous"))

    def test_experimental_owner_must_not_be_reachable_from_other_boot_lines(self):
        self.add_opt_in()
        self.graph[BOOT4][BOOT3] = set()
        self.assertEqual({(BOOT4, "unexpected-experimental-exposure", FINAL)}, self.reasons(OPT_IN))

    def test_unknown_candidate_properties_require_review_in_both_resources(self):
        self.add_opt_in()
        additional = self.inventory[BOOT3][ADDITIONAL]["properties"]
        additional["hazelcast.client.extra"] = {"deprecated": True}
        final = self.inventory[BOOT3][FINAL]["properties"]
        final["hazelcast.toolkit.extra"] = {}
        final["hazelcast.toolkit.near-cache"] = {}
        final["management.endpoint.hazelcast-toolkit.enabled"] = {"deprecated": True}
        self.assertEqual({("hazelcast.client.extra", "outside-inventory", ADDITIONAL),
                          ("hazelcast.toolkit.extra", "outside-inventory", FINAL)},
                         {(i["key"], i["category"], i["resource"]) for i in self.check() if i["blocking"]})
        self.assertFalse(self.blocking("previous"))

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
        self.contract["candidateRuntimeTypes"]["member.maps"] = MAP_TYPE
        self.assertEqual([], self.check("previous"))
        self.assertEqual({(RUNTIME, "missing-runtime-key", FINAL),
                          *((s, "missing-starter-key", FINAL) for s in STARTERS)}, self.reasons(MEMBER_MAPS))
        self.runtime[MEMBER_MAPS] = {"type": "java.util.Map"}
        self.assertEqual({"unexpected-runtime-type"}, self.blocking())
        self.runtime[MEMBER_MAPS]["type"] = MAP_TYPE
        self.assertEqual([], self.check())

    def test_member_maps_generated_definitions_must_agree_and_do_not_replace_runtime(self):
        self.contract["candidateRuntimeTypes"]["member.maps"] = MAP_TYPE
        self.runtime[MEMBER_MAPS] = {"type": MAP_TYPE}
        for starter in (BOOT3, BOOT4):
            self.inventory[starter][FINAL]["properties"][MEMBER_MAPS] = {"type": MAP_TYPE}
        self.assertEqual([], self.check())
        generated = self.inventory[BOOT4][FINAL]["properties"][MEMBER_MAPS]
        generated.update(type="java.util.Map", defaultValue=None)
        self.assertEqual({(BOOT4, "unexpected-starter-type", FINAL),
                          (BOOT4, "unexpected-starter-default", FINAL)}, self.reasons(MEMBER_MAPS))
        generated.clear()
        generated["type"] = MAP_TYPE
        del self.runtime[MEMBER_MAPS]
        self.inventory[BOOT2][ADDITIONAL] = {"properties": {MEMBER_MAPS: {"type": MAP_TYPE}}}
        self.assertEqual({(RUNTIME, "missing-runtime-key", FINAL),
                          (BOOT2, "missing-starter-key", FINAL)}, self.reasons(MEMBER_MAPS))

    def test_candidate_owns_final_definitions(self):
        self.assertEqual([], self.check())
        self.inventory[BOOT2][ADDITIONAL] = self.inventory[BOOT2].pop(FINAL)
        self.assertEqual({"missing-resource", "missing-client-key"}, self.blocking())
        self.inventory[BOOT2][FINAL] = {"properties": {}}
        self.inventory["bridge"][FINAL] = self.resource()
        for starter in (BOOT3, BOOT4):
            self.inventory[starter][FINAL]["properties"].pop(self.key)
        self.assertEqual({(s, "wrong-client-origin", FINAL) for s in STARTERS}
                         | {(BOOT2, "duplicate-client-key", FINAL)}, self.reasons(self.key))

    def test_candidate_types_are_exact_and_required(self):
        for starter in STARTERS:
            for fields in ({}, {"type": "boolean"}, {"type": "java.lang.String"}):
                with self.subTest(starter=starter, fields=fields):
                    self.inventory[starter][FINAL]["properties"][self.key] = fields
                    self.assertEqual({(starter, "unexpected-legacy-type", FINAL)}, self.reasons(self.key))
            self.inventory[starter][FINAL] = self.resource()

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
        for starter in STARTERS:
            item = self.inventory[starter][FINAL]["properties"][self.key]
            for default in (True, False, None):
                with self.subTest(starter=starter, default=default):
                    item["defaultValue"] = default
                    self.assertEqual({(starter, "unexpected-legacy-default", FINAL)}, self.reasons(self.key))
                    self.assertEqual(set() if default is True else
                                     {(starter, "unexpected-legacy-default", FINAL)},
                                     self.reasons(self.key, "previous"))
            del item["defaultValue"]

    def test_legacy_additional_inputs_are_not_duplicate_boot3_or_boot4_keys(self):
        for starter in (BOOT3, BOOT4):
            self.inventory[starter][ADDITIONAL] = self.resource()
        self.assertEqual([], self.check())
        del self.inventory[BOOT4][FINAL]["properties"][self.key]
        self.assertEqual({(BOOT4, "missing-client-key", FINAL)}, self.reasons(self.key))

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
        self.contract["runtime"]["shared"]["instance.mode"] = None
        self.runtime[key] = {"type": "Mode", "description": "Startup mode."}
        self.assertIn("unexpected-startup-modes", self.blocking())
        values = [{"value": v, "description": v} for v in ("CLIENT", "MEMBER", "NONE")]
        self.inventory[RUNTIME][FINAL]["hints"] = {key: {"values": values}}
        self.assertFalse(self.blocking())
        self.inventory[BOOT2][FINAL]["properties"][key] = {"type": "Mode"}
        self.assertFalse(self.blocking())
        values.pop()
        self.assertIn("unexpected-startup-modes", self.blocking())

    def test_report_labels_resources_and_keeps_run_identity_out_of_raw_findings(self):
        previous = deepcopy(self.inventory)
        self.add_opt_in()
        secret = "synthetic-sensitive-value"
        self.inventory[BOOT3][FINAL]["properties"][OPT_IN]["defaultValue"] = secret
        pins = {"version": BASELINE, "revision": "baseline-sha"}
        pairs = {name: {"jar": Path(name)} for name in self.graph}
        verified = (pins, pairs, pairs, "stage-digest", self.graph, self.graph)
        output = Path("reports")
        raw = []
        for revision, run in (("candidate-sha", "run-one"), ("another-sha", "run-two")):
            files = {}

            def write_text(path, contents, *, encoding):
                files[path.name] = contents.encode(encoding)

            with (patch("metadata_report.verified_inputs", return_value=verified),
                  patch("metadata_report.scan", side_effect=[previous, self.inventory]),
                  patch("metadata_report.read", return_value=self.contract),
                  patch("metadata_report.sha", return_value="contract-digest"),
                  patch.object(Path, "write_text", autospec=True, side_effect=write_text),
                  patch("builtins.print")):
                config = {"version": CANDIDATE, "candidateRevision": revision, "run": run}
                with self.assertRaisesRegex(ValueError, "Review blocking configuration findings") as error:
                    report(config, output, output)
            self.assertNotIn(secret, str(error.exception))
            self.assertNotIn("status.json", files)
            data = json.loads(files["report.json"])
            self.assertEqual(("baseline-sha", revision, run),
                             (data["revision"], data["candidateRevision"], data["run"]))
            raw.append(files["findings.json"])
            self.assertEqual(data["findings"], json.loads(raw[-1]))
            self.assertNotIn(secret.encode(), files["report.json"])
            self.assertNotIn(run.encode(), raw[-1])
            self.assertNotIn(revision.encode(), raw[-1])
            summary = files["summary.md"].decode()
            for resource in (FINAL, ADDITIONAL):
                self.assertTrue(any(f"`{OPT_IN}`" in line and "properties" in line and resource in line
                                    for line in summary.splitlines()))
            self.assertNotIn(secret, summary)
        self.assertEqual(*raw)


if __name__ == "__main__":
    unittest.main()
