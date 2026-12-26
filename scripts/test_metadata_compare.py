import json
import tempfile
import unittest
from pathlib import Path
from warnings import catch_warnings, simplefilter
from zipfile import ZipFile

from metadata_compare import MetadataError, compare, scan


FINAL = "META-INF/spring-configuration-metadata.json"
ADDITIONAL = "META-INF/additional-spring-configuration-metadata.json"
KEY = "hazelcast.toolkit.mode"
OTHER = "hazelcast.toolkit.spring-cache.mode"


def prop(name=KEY, **fields):
    return {"name": name, "type": "java.lang.String", **fields}


class MetadataComparisonTests(unittest.TestCase):
    def jar(self, *resources):
        with tempfile.NamedTemporaryFile(suffix=".jar", delete=False) as fixture:
            path = Path(fixture.name)
        self.addCleanup(path.unlink, missing_ok=True)
        with ZipFile(path, "w") as archive:
            for name, payload in resources:
                archive.writestr(name, payload if isinstance(payload, str) else json.dumps(payload))
        return path

    def metadata(self, *properties, **sections):
        return self.jar((FINAL, {"properties": properties, **sections}))

    def test_inventory_preserves_origins_and_original_fields(self):
        modules = scan({
            "runtime": self.jar(
                (FINAL, {"properties": [prop(defaultValue=None)]}),
                (ADDITIONAL, {"properties": [prop(defaultValue=False)]}),
                ("nested/" + FINAL, "not a classpath resource"),
            ),
            "boot2": self.jar(),
        })
        self.assertEqual({}, modules["boot2"])
        self.assertEqual({FINAL, ADDITIONAL}, modules["runtime"].keys())
        self.assertEqual(
            {"groups": {}, "properties": {KEY: prop(defaultValue=None)}, "hints": {}},
            modules["runtime"][FINAL],
        )
        self.assertIs(modules["runtime"][ADDITIONAL]["properties"][KEY]["defaultValue"], False)
        self.assertEqual(modules, json.loads(json.dumps(modules)))

    def test_unordered_inventories_hint_values_and_parameters(self):
        first = {"name": KEY, "values": [{"value": "A"}, {"value": "B"}],
                 "providers": [{"name": "any", "parameters": {"x": 1, "y": True}}]}
        second = {"name": KEY, "values": list(reversed(first["values"])),
                  "providers": [{"parameters": {"y": True, "x": 1}, "name": "any"}]}
        before = scan({"runtime": self.metadata(prop(), prop(OTHER), hints=[first])})
        after = scan({"runtime": self.metadata(prop(OTHER), prop(), hints=[second])})
        self.assertEqual(before, after)
        self.assertEqual([], compare(before, after, {"boot2": ["runtime"]}))

    def test_hint_removal_is_scoped_to_its_key(self):
        def hints(keep):
            return [{"name": KEY, "values": [{"value": v} for v in keep]},
                    {"name": OTHER, "values": [{"value": "NONE"}]}]

        before = scan({"runtime": self.metadata(hints=hints(["CLIENT", "NONE"]))})
        after = scan({"runtime": self.metadata(hints=hints(["CLIENT"]))})
        findings = compare(before, after, {"boot2": ["runtime"]})
        self.assertEqual({"jar", "starter"}, {f["scope"] for f in findings})
        self.assertTrue(all(f["key"] == KEY and f["blocking"] for f in findings))
        self.assertNotIn("NONE", json.dumps(findings))

    def test_default_presence_and_types_are_not_coerced(self):
        cases = [
            ({}, {"defaultValue": value}) for value in (False, 0, "", None, [])
        ] + [
            ({"defaultValue": left}, {"defaultValue": right})
            for left, right in ((False, 0), (1, 1.0), (1, "1"), ([False], [0]),
                                ([1, 2], [2, 1]))
        ]
        for left, right in cases:
            with self.subTest(left=left, right=right):
                before = scan({"runtime": self.metadata(prop(**left))})
                after = scan({"runtime": self.metadata(prop(**right))})
                findings = compare(before, after, {"boot2": ["runtime"]})
                self.assertEqual({"jar", "starter"}, {f["scope"] for f in findings})
                self.assertTrue(all(f["field"] == "defaultValue" and f["blocking"]
                                    for f in findings))

    def test_types_groups_deprecation_and_providers(self):
        def inventory(element_type, reason, parameter):
            return scan({"runtime": self.metadata(
                prop(type=f"java.util.List<{element_type}>",
                     deprecation={"level": "warning", "reason": reason, "replacement": OTHER}),
                groups=[{"name": KEY, "type": element_type}],
                hints=[{"name": KEY, "providers": [{"name": "handle-as",
                        "parameters": {"target": parameter}}]}],
            )})

        findings = compare(inventory("String", "synthetic-old", "A"),
                           inventory("Integer", "synthetic-new", "B"), {})
        self.assertEqual({("groups", "type"), ("properties", "type"),
                          ("properties", "deprecation"), ("hints", "providers")},
                         {(f["kind"], f["field"]) for f in findings})
        self.assertNotIn("synthetic-", json.dumps(findings))

    def test_descriptions_and_source_attribution_do_not_change_contract(self):
        before = scan({"runtime": self.metadata(prop(description="old", sourceType="Old"))})
        after = scan({"runtime": self.metadata(prop(description="new", sourceType="New"))})
        self.assertEqual([], compare(before, after, {"boot2": ["runtime"]}))

    def test_provider_precedence_is_preserved(self):
        providers = [{"name": "class-reference"}, {"name": "any"}]
        before = scan({"runtime": self.metadata(hints=[{"name": KEY, "providers": providers}])})
        after = scan({"runtime": self.metadata(hints=[{"name": KEY, "providers": providers[::-1]}])})
        findings = compare(before, after, {})
        self.assertEqual([("providers", True)], [(f["field"], f["blocking"]) for f in findings])

    def test_starter_conflicts_preserve_origins_and_baseline_status(self):
        before = scan({"runtime": self.metadata(prop(defaultValue=False)),
                       "boot3": self.metadata(prop()),
                       "boot4": self.metadata(prop(defaultValue=0))})
        after = scan({"runtime": self.metadata(prop(defaultValue=False)),
                      "boot3": self.metadata(prop(type="java.lang.Integer", defaultValue=None)),
                      "boot4": self.metadata(prop(defaultValue=0))})
        closures = {"boot2": ["runtime"], "boot3": ["boot3", "runtime"],
                    "boot4": ["runtime", "boot4"]}
        conflicts = [f for f in compare(before, after, closures)
                     if f["category"] == "contradiction"]
        self.assertEqual(
            {("boot3", "type", True), ("boot3", "defaultValue", True),
             ("boot4", "defaultValue", False)},
            {(f["origin"], f["field"], f["blocking"]) for f in conflicts},
        )
        self.assertEqual(["boot3", "runtime"],
                         next(f for f in conflicts if f["origin"] == "boot3")["afterOrigins"])
        self.assertEqual([], compare(before, before, {"boot3": closures["boot3"]}))
        reversed_closures = {k: list(reversed(v)) for k, v in reversed(list(closures.items()))}
        self.assertEqual(compare(before, after, closures),
                         compare(dict(reversed(list(before.items()))), after, reversed_closures))

    def test_conflict_spread_and_resolution_when_only_closures_change(self):
        inventory = scan({"runtime": self.metadata(prop(defaultValue=False)),
                          "extra": self.metadata(prop(defaultValue=0)),
                          "boot3": self.metadata(prop(defaultValue=0))})
        before = {"boot3": ["runtime", "boot3"]}
        spread = {"boot3": ["runtime", "boot3", "extra"]}
        findings = compare(inventory, inventory, before, spread)
        conflict = next(f for f in findings if f["category"] == "contradiction")
        self.assertTrue(conflict["blocking"])
        self.assertEqual(["boot3", "extra", "runtime"], conflict["conflictingOrigins"])

        findings = compare(inventory, inventory, before, {"boot3": ["boot3"]})
        resolution = next(f for f in findings if f["category"] == "contradiction-resolved")
        self.assertFalse(resolution["blocking"])

    def test_move_with_changed_closure_vs_last_definition_lost(self):
        before = scan({"runtime": self.metadata(prop()), "boot3": self.jar()})
        after = scan({"runtime": self.jar(), "boot3": self.metadata(prop())})
        findings = compare(before, after, {"boot3": ["runtime"], "boot2": ["runtime"]},
                           {"boot3": ["boot3"], "boot2": ["runtime"]})
        starters = [f for f in findings if f["scope"] == "starter"]
        self.assertEqual({("boot3", "moved", False), ("boot2", "removed", True)},
                         {(f["origin"], f["category"], f["blocking"]) for f in starters})
        self.assertTrue(next(f for f in findings if f["scope"] == "jar"
                             and f["origin"] == "runtime")["blocking"])
        retained = compare(before, after, {"boot3": ["runtime", "boot3"]})
        self.assertFalse(any(f["blocking"] for f in retained))

    def test_additional_metadata_cannot_cover_a_final_definition(self):
        before = scan({"runtime": self.metadata(prop())})
        after = scan({"runtime": self.jar((ADDITIONAL, {"properties": [prop()]}))})
        findings = compare(before, after, {"boot2": ["runtime"]})
        self.assertEqual({(FINAL, "removed", True), (ADDITIONAL, "added", False)},
                         {(f["resource"], f["category"], f["blocking"]) for f in findings
                          if f["scope"] == "starter"})

    def test_malformed_and_duplicate_definitions_are_rejected_without_values(self):
        fixtures = [
            '{"properties": [',
            '[]',
            '{"properties": null}',
            '{"properties": [true]}',
            '{"properties": [{}]}',
            '{"properties": [{"name": "", "type": "x"}]}',
            '{"properties": [{"name": "a", "type": 42}]}',
            '{"properties": [{"name": "a", "deprecated": 1}]}',
            '{"properties": [{"name": "a", "deprecation": {"level": "synthetic-sensitive"}}]}',
            '{"properties": [{"name": "a", "defaultValue": NaN}]}',
            '{"properties": [{"name": "a", "defaultValue": 1.0000000000000001}]}',
            '{"properties": [{"name": "a", "defaultValue": {"synthetic-sensitive": 1,'
            ' "synthetic-sensitive": 2}}]}',
            '{"properties": [], "properties": []}',
            '{"properties": [{"name": "a"}, {"name": "a"}]}',
            '{"groups": [{"name": "a"}, {"name": "a"}]}',
            '{"hints": [{"name": "a"}, {"name": "a"}]}',
            '{"hints": [{"name": "a", "values": [{}]}]}',
            '{"hints": [{"name": "a", "values": [{"value": 1}, {"value": 1}]}]}',
            '{"hints": [{"name": "a", "providers": [{"name": "any", "parameters": []}]}]}',
        ]
        for fixture in fixtures:
            with self.subTest(fixture=fixture):
                with self.assertRaises(MetadataError) as error:
                    scan({"runtime": self.jar((FINAL, fixture))})
                self.assertIn(FINAL, str(error.exception))
                self.assertNotIn("synthetic-sensitive", str(error.exception))

    def test_duplicate_zip_resources_are_rejected(self):
        for resource in (FINAL, ADDITIONAL):
            with self.subTest(resource=resource), catch_warnings():
                simplefilter("ignore", UserWarning)
                path = self.jar((resource, {}), (resource, {}))
                with self.assertRaisesRegex(MetadataError, "duplicate ZIP resource"):
                    scan({"runtime": path})


if __name__ == "__main__":
    unittest.main()
