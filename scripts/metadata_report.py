"""Configuration contract checks over verified published and staged toolkit JARs."""

import json
import sys
from pathlib import Path

from api_inputs import ROOT, read, sha, verified_inputs, write
from metadata_compare import compare, scan

FINAL = "META-INF/spring-configuration-metadata.json"
RUNTIME = "hazelcast-toolkit-runtime"
STARTERS = tuple(f"hazelcast-toolkit-spring-boot{n}" for n in (2, 3, 4))
CONTRACT = ROOT / "gradle/configuration-contract.json"


def closures(graph):
    def visit(name, ancestors, excluded):
        if name in ancestors or name not in graph:
            raise ValueError(f"Cyclic or missing toolkit dependency: {name}")
        modules = {name}
        # Maven exclusions apply below this edge, not to other paths to the same module.
        for dependency, extra in graph[name].items():
            if dependency not in excluded:
                modules.update(visit(dependency, ancestors | {name}, excluded | extra))
        return modules

    resolved = {name: sorted(visit(name, set(), set())) for name in graph}
    result = {starter: resolved[starter] for starter in STARTERS}
    if any(RUNTIME not in modules for modules in result.values()):
        raise ValueError("Missing runtime dependency in starter closure")
    return result


def reviewed(inventory, graph, contract, side, version):
    findings = []

    def record(origin, key, category, blocking=True, *, resource=FINAL, kind="properties", **details):
        findings.append(dict(scope="inventory", origin=origin, key=key, category=category,
                             side=side, blocking=blocking, resource=resource, kind=kind, **details))

    def outside_inventory(properties, known):
        return sorted(key for key in properties - known
                      if key.startswith(("hazelcast.toolkit.", "hazelcast.client.")))

    boot2 = STARTERS[0]
    candidate = side == "candidate"
    required_starters = STARTERS if candidate else STARTERS[1:]
    for module in (RUNTIME, *required_starters):
        if FINAL not in inventory[module]:
            record(module, FINAL, "missing-resource", kind="resource")
    final_properties = {name: resources.get(FINAL, {}).get("properties", {})
                        for name, resources in inventory.items()}
    legacy = {"hazelcast.client." + suffix: value for suffix, value in contract["legacyClient"].items()}
    legacy_types = {"hazelcast.client." + suffix: value for suffix, value in contract["legacyClientTypes"].items()}
    if legacy.keys() != legacy_types.keys():
        raise ValueError("Legacy client defaults and types must cover the same keys")

    expected = {}
    for settings in contract["runtime"].values():
        for suffix, default in settings.items():
            key = "hazelcast.toolkit." + suffix
            if key in expected:
                raise ValueError(f"Duplicate reviewed key: {key}")
            expected[key] = default
    runtime = final_properties[RUNTIME]
    typed_runtime = {}
    experimental = contract.get("experimentalStarterProperties", {}) if candidate else {}
    if candidate:
        for suffix, expected_type in contract["candidateRuntimeTypes"].items():
            key = "hazelcast.toolkit." + suffix
            if key in expected:
                raise ValueError(f"Duplicate reviewed key: {key}")
            expected[key] = None
            typed_runtime[key] = expected_type
            if key in runtime and runtime[key].get("type") != expected_type:
                record(RUNTIME, key, "unexpected-runtime-type")
        for key, expected_type in contract.get("firstStartTypes", {}).items():
            owners = STARTERS if key.startswith("hazelcast.client.") else (RUNTIME,)
            for owner in owners:
                # Supplementary input alone is not evidence that the processor merged it.
                item = final_properties[owner].get(key)
                if item is None:
                    if key not in legacy and key not in expected:
                        record(owner, key, "missing-startup-key")
                    continue
                if item.get("type") != expected_type:
                    record(owner, key, "unexpected-startup-type")
                if not item.get("description", "").strip():
                    record(owner, key, "missing-startup-description")
                if key == "hazelcast.toolkit.instance.mode":
                    options = inventory[owner][FINAL].get("hints", {}).get(key, {}).get("values", [])
                    if (sorted(str(option["value"]) for option in options) != ["CLIENT", "MEMBER", "NONE"]
                            or not all(option.get("description", "").strip() for option in options)):
                        record(owner, key, "unexpected-startup-modes", kind="hints")
    for key, default in expected.items():
        if key not in runtime:
            record(RUNTIME, key, "missing-runtime-key")
        else:
            item = runtime[key]
            # In the contract, null denotes omission, never an explicit JSON null.
            if (("defaultValue" in item) != (default is not None)
                    or json.dumps(item.get("defaultValue")) != json.dumps(default)):
                record(RUNTIME, key, "unexpected-metadata-default")

    known_keys = expected.keys() | legacy.keys() | experimental.keys() | {"hazelcast.toolkit.near-cache"}
    if candidate:
        # These additions have no old definition to compare for a change in status.
        active = experimental.keys() | typed_runtime.keys() | legacy.keys()
        for key, spec in experimental.items():
            owner = spec["owner"]
            if owner not in STARTERS:
                raise ValueError("Experimental property owner must be a starter")
            if key not in final_properties[owner]:
                record(owner, key, "missing-experimental-key")
        for name, resources in inventory.items():
            for resource, sections in resources.items():
                properties = sections.get("properties", {})
                for key in outside_inventory(properties.keys(), known_keys):
                    record(name, key, "outside-inventory", resource=resource)
                for key in sorted(active & properties.keys()):
                    item = properties[key]
                    if item.get("deprecated") or "deprecation" in item:
                        record(name, key, "unexpected-deprecation", resource=resource)
                for key in sorted(experimental.keys() & properties.keys()):
                    spec, item = experimental[key], properties[key]
                    if name != spec["owner"]:
                        record(name, key, "wrong-experimental-owner", resource=resource,
                               expectedOwner=spec["owner"])
                        continue
                    if item.get("type") != spec["type"]:
                        record(name, key, "unexpected-experimental-type", resource=resource)
                    if ("defaultValue" not in item
                            or json.dumps(item["defaultValue"]) != json.dumps(spec["defaultValue"])):
                        record(name, key, "unexpected-experimental-default", resource=resource)

    previous_gaps = contract["previousGaps"].get(version, {}) if side == "previous" else {}
    for starter, modules in graph.items():
        visible = {}
        for name in sorted(modules):
            for key, item in final_properties[name].items():
                visible.setdefault(key, {})[name] = item
        for key, expected_type in legacy_types.items():
            definitions = visible.get(key, {})
            for name, item in definitions.items():
                if "defaultValue" in item and (candidate or
                        json.dumps(item["defaultValue"]) != json.dumps(legacy[key])):
                    record(starter, key, "unexpected-legacy-default", origins=[name])
            if candidate:
                other_origins = sorted(definitions.keys() - {starter})
                if other_origins:
                    record(starter, key, "wrong-client-origin", origins=other_origins)
                if not definitions:
                    record(starter, key, "missing-client-key")
                if starter in definitions and definitions[starter].get("type") != expected_type:
                    record(starter, key, "unexpected-legacy-type")
                if starter == boot2:
                    count = sum(key in sections.get("properties", {})
                                for name in modules for sections in inventory[name].values())
                    if count > 1:
                        record(starter, key, "duplicate-client-key")
            elif not definitions:
                known = key.removeprefix("hazelcast.client.") in previous_gaps.get(starter, [])
                record(starter, key, "known-boot2-gap" if known else "missing-client-key", not known)

        if candidate:
            for key, expected_type in typed_runtime.items():
                definitions = visible.get(key, {})
                if not definitions:
                    record(starter, key, "missing-starter-key")
                for name, item in definitions.items():
                    if name == RUNTIME:
                        continue  # The runtime definition was checked at its owner.
                    if item.get("type") != expected_type:
                        record(starter, key, "unexpected-starter-type", origins=[name])
                    if "defaultValue" in item:
                        record(starter, key, "unexpected-starter-default", origins=[name])
            for key, spec in experimental.items():
                if starter != spec["owner"] and key in visible:
                    record(starter, key, "unexpected-experimental-exposure", origins=sorted(visible[key]))
        else:
            for key in outside_inventory(visible.keys(), known_keys):
                record(starter, key, "outside-inventory", False)
    return findings


def inspect(pairs, graph):
    inventory = scan({name: files["jar"] for name, files in pairs.items()})
    starters = closures(graph)
    details = {
        "hashes": {name: {ext: sha(path) for ext, path in files.items()} for name, files in pairs.items()},
        "resources": {name: {path: {kind: sorted(entries) for kind, entries in sections.items()}
                             for path, sections in resources.items()} for name, resources in inventory.items()},
        "closures": starters,
        "visibleProperties": {
            starter: sorted({key for name in modules
                             for key in inventory[name].get(FINAL, {}).get("properties", {})})
            for starter, modules in starters.items()
        },
    }
    return inventory, details


def summary(data):
    rows = ["# Spring configuration metadata", "",
            f"Published {data['previous']} vs staged {data['candidate']}. "
            "These are IDE definitions, not proof of binding or effective defaults.", "",
            f"Baseline revision: `{data['revision']}`. Candidate revision: `{data['candidateRevision']}`. "
            f"Run: `{data['run']}`.", "",
            "| Starter | Previous keys | Candidate keys |", "|---|---:|---:|"]
    for starter in STARTERS:
        counts = [len(side["visibleProperties"][starter]) for side in data["inputs"].values()]
        rows.append(f"| {starter} | {counts[0]} | {counts[1]} |")
    for scope in ("jar", "starter", "inventory"):
        rows.extend(["", f"## {scope.title()}", ""])
        items = [item for item in data["findings"] if item["scope"] == scope]
        if not items:
            rows.append("No differences.")
        for item in items:
            level = "BLOCK" if item["blocking"] else "Review"
            context = " ".join((item["origin"], item["side"])) if "side" in item else item["origin"]
            label = f"{item['kind']} in `{item['resource']}`"
            details = [item["field"]] if "field" in item else []
            if "origins" in item:
                details.append("origins: " + ", ".join(item["origins"]))
            if "expectedOwner" in item:
                details.append("expected owner: " + item["expectedOwner"])
            suffix = f" ({'; '.join(details)})" if details else ""
            rows.append(f"- {level}: {context} `{item['key']}` {item['category']} [{label}]{suffix}")
    return "\n".join(rows) + "\n"


def report(config, repo, output):
    pins, old, new, digest, before, after = verified_inputs(config, repo, consumer=True)
    left, previous = inspect(old, before)
    right, candidate = inspect(new, after)
    contract = read(CONTRACT)
    findings = compare(left, right, previous["closures"], candidate["closures"])
    for side, version, inventory, details in (
            ("previous", pins["version"], left, previous),
            ("candidate", config["version"], right, candidate)):
        findings.extend(reviewed(inventory, details["closures"], contract, side, version))
    findings.sort(key=lambda f: (f["scope"], f["origin"], f["key"], f["category"], f.get("side", ""),
                                 f["resource"], f["kind"], f.get("field", ""), f.get("origins", [])))
    data = {"schema": 1, "previous": pins["version"], "candidate": config["version"],
            "revision": pins["revision"], "candidateRevision": config["candidateRevision"],
            "run": config["run"], "manifest": digest, "contract": sha(CONTRACT),
            "inputs": {"previous": previous, "candidate": candidate}, "findings": findings}
    write(output / "findings.json", findings)
    write(output / "report.json", data)
    (output / "summary.md").write_text(summary(data), encoding="utf-8")
    blocked = sum(item["blocking"] for item in findings)
    print(f"{len(old)} JAR pairs, {len(STARTERS)} starters, {len(findings)} findings, {blocked} blocking")
    if blocked:
        raise ValueError("Review blocking configuration findings in summary.md")
    write(output / "status.json", {"status": "complete", "schema": 1})


if __name__ == "__main__":
    config_file, repository, directory = map(Path, sys.argv[1:])
    report(read(config_file), repository, directory)
