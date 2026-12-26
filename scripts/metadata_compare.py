"""Scan Spring configuration metadata from verified JARs and compare its contracts."""

import json
import math
import zlib
from decimal import Decimal, InvalidOperation
from zipfile import BadZipFile, ZipFile


RESOURCES = (
    "META-INF/additional-spring-configuration-metadata.json",
    "META-INF/spring-configuration-metadata.json",
)
KINDS = ("groups", "properties", "hints")
CONTRACT_FIELDS = {
    "groups": ("type",),
    "properties": ("type", "defaultValue", "deprecated", "deprecation"),
    "hints": ("values", "providers"),
}
CONFLICT_FIELDS = {
    "groups": ("type",),
    "properties": ("type", "defaultValue"),
    "hints": (),
}


class MetadataError(ValueError):
    """Malformed or unreadable metadata; messages do not include metadata values."""


def _signature(value):
    # Python equality conflates booleans, integers, and floats, even in containers.
    return json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False)


def _object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise MetadataError("duplicate JSON object key")
        result[key] = value
    return dict(sorted(result.items()))


def _finite_float(token):
    value = float(token)
    if not math.isfinite(value):
        raise MetadataError("non-finite JSON number")
    # Reject precision loss instead of silently comparing two different defaults as equal.
    try:
        exact = Decimal(token) == Decimal(repr(value))
    except InvalidOperation:
        exact = False
    if not exact:
        raise MetadataError("JSON number cannot round-trip at float precision")
    return value


def _invalid_constant(_token):
    raise MetadataError("non-finite JSON number")


def _require(condition, message):
    if not condition:
        raise MetadataError(message)


def _nonblank(value):
    return isinstance(value, str) and bool(value.strip())


def _strings(item, fields, context):
    for field in fields:
        if field in item:
            _require(isinstance(item[field], str), f"{context}.{field} must be a string")


def _entries(item, field, context):
    entries = item.get(field, [])
    _require(isinstance(entries, list), f"{context}.{field} must be an array")
    return entries


def _normalize_hint(item, context):
    values = {}
    for value in _entries(item, "values", context):
        _require(isinstance(value, dict) and "value" in value,
                 f"{context}.values entries must be objects with a value")
        _strings(value, ("description",), f"{context}.values")
        signature = _signature(value["value"])
        _require(signature not in values, f"{context}.values has a duplicate value")
        values[signature] = value
    if "values" in item:
        item["values"] = [values[signature] for signature in sorted(values)]

    # Provider order is significant: the IDE uses the first provider it supports.
    names = set()
    for provider in _entries(item, "providers", context):
        _require(isinstance(provider, dict) and _nonblank(provider.get("name")),
                 f"{context}.providers entries must be objects with a name")
        _require(isinstance(provider.get("parameters", {}), dict),
                 f"{context}.providers parameters must be an object")
        _require(provider["name"] not in names, f"{context}.providers has a duplicate name")
        names.add(provider["name"])


def _normalize_item(item, kind, context):
    _require(isinstance(item, dict) and _nonblank(item.get("name")),
             f"{context} must be an object with a nonblank name")
    _strings(item, ("description", "sourceType", "sourceMethod"), context)
    if kind in ("groups", "properties") and "type" in item:
        _require(_nonblank(item["type"]), f"{context}.type must be a nonblank string")
    if kind == "properties":
        if "deprecated" in item:
            _require(isinstance(item["deprecated"], bool),
                     f"{context}.deprecated must be a boolean")
        if "deprecation" in item:
            deprecation = item["deprecation"]
            _require(isinstance(deprecation, dict), f"{context}.deprecation must be an object")
            _strings(deprecation, ("level", "reason", "replacement", "since"),
                     f"{context}.deprecation")
            _require(deprecation.get("level", "warning") in ("warning", "error"),
                     f"{context}.deprecation.level must be warning or error")
    if kind == "hints":
        _normalize_hint(item, context)


def _parse(payload):
    try:
        document = json.loads(payload.decode("utf-8-sig"), object_pairs_hook=_object,
                              parse_constant=_invalid_constant, parse_float=_finite_float)
    except MetadataError:
        raise
    except (ValueError, RecursionError):
        raise MetadataError("invalid UTF-8 or malformed JSON") from None
    _require(isinstance(document, dict), "metadata root must be an object")
    result = {}
    for kind in KINDS:
        items = {}
        for index, item in enumerate(_entries(document, kind, "metadata")):
            context = f"{kind}[{index}]"
            _normalize_item(item, kind, context)
            name = item["name"]
            _require(name not in items, f"{context} has a duplicate definition")
            items[name] = item
        result[kind] = dict(sorted(items.items()))
    return result


def scan(jars):
    """Return module -> resource -> section -> name -> item, including empty modules.

    Only the two exact classpath resource names are recognized. Raise MetadataError
    on unreadable JARs, duplicate metadata entries, or invalid metadata.
    """
    inventory = {}
    for module, path in sorted(jars.items()):
        resources = inventory[module] = {}
        try:
            with ZipFile(path) as archive:
                entries = {}
                for entry in archive.infolist():
                    if entry.filename in RESOURCES:
                        if entry.filename in entries:
                            raise MetadataError(f"{module}: {entry.filename}: duplicate ZIP resource")
                        entries[entry.filename] = entry
                for resource, entry in sorted(entries.items()):
                    try:
                        resources[resource] = _parse(archive.read(entry))
                    except (MetadataError, RecursionError) as exc:
                        reason = str(exc) if isinstance(exc, MetadataError) else "metadata too deeply nested"
                        raise MetadataError(f"{module}: {resource}: {reason}") from None
                    except (OSError, BadZipFile, RuntimeError, EOFError, zlib.error):
                        raise MetadataError(f"{module}: {resource}: unreadable ZIP resource") from None
        except (OSError, BadZipFile, EOFError):
            raise MetadataError(f"{module}: unreadable JAR") from None
    return inventory


def _view(inventory, modules):
    result = {}
    for module in sorted(modules):
        for resource, sections in inventory[module].items():
            for kind, entries in sections.items():
                for key, item in entries.items():
                    result.setdefault((resource, kind, key), {})[module] = item
    return result


def _contract_value(item, field):
    if field == "values":
        return [entry["value"] for entry in item[field]]
    if field == "providers":
        return [
            {"name": provider["name"], "parameters": provider.get("parameters", {})}
            for provider in item[field]
        ]
    return item[field]


def _explicit_signatures(definitions, field):
    return {module: _signature(_contract_value(item, field))
            for module, item in definitions.items() if field in item}


def _definition_signature(kind, item):
    return _signature({
        field: _contract_value(item, field)
        for field in CONTRACT_FIELDS[kind] if field in item
    })


def _finding(scope, origin, identity, category, blocking, old, new, **details):
    resource, kind, key = identity
    return {
        "scope": scope, "origin": origin, "key": key, "category": category,
        "blocking": blocking, "resource": resource, "kind": kind,
        "beforeOrigins": sorted(old), "afterOrigins": sorted(new), **details,
    }


def _compare_view(scope, origin, before, after, removal_coverage=None):
    findings = []
    for identity in sorted(before.keys() | after.keys()):
        _, kind, _ = identity
        old, new = before.get(identity, {}), after.get(identity, {})

        def add(category, blocking, **details):
            findings.append(_finding(scope, origin, identity, category, blocking, old, new,
                                     **details))

        if not old:
            add("added", False)
        elif not new:
            retained = removal_coverage(identity, old[origin]) if removal_coverage else []
            if retained:
                add("removed-with-coverage", False, retainedBy=retained)
            else:
                add("removed", True)
        else:
            if old.keys() != new.keys():
                moved = bool(old.keys() - new.keys() and new.keys() - old.keys())
                add("moved" if moved else "origins-changed", False)
            for field in CONTRACT_FIELDS[kind]:
                if (set(_explicit_signatures(old, field).values())
                        != set(_explicit_signatures(new, field).values())):
                    add("changed", True, field=field)

        if scope == "starter":
            for field in CONFLICT_FIELDS[kind]:
                prior = _explicit_signatures(old, field)
                current = _explicit_signatures(new, field)
                if len(set(current.values())) > 1:
                    add("contradiction", not current.items() <= prior.items(), field=field,
                        conflictingOrigins=sorted(current))
                elif len(set(prior.values())) > 1:
                    add("contradiction-resolved", False, field=field, conflictingOrigins=sorted(prior))
    return findings


def compare(before, after, closures, after_closures=None):
    """Return sorted, JSON-ready findings for per-JAR and per-starter contracts.

    Closures are already verified and map starters to modules on the specified side.
    Missing fields are not explicit contradictions. Unchanged contradictions stay
    visible; new values or origins in a contradiction block. A JAR removal is
    advisory only when all former consumers retain an equivalent definition.
    """
    if after_closures is None:
        after_closures = closures
    old_views = {starter: _view(before, modules) for starter, modules in closures.items()}
    new_views = {starter: _view(after, modules) for starter, modules in after_closures.items()}
    findings = []
    for module in sorted(before.keys() | after.keys()):
        consumers = sorted(starter for starter, modules in closures.items() if module in modules)

        def removal_coverage(identity, item):
            kind = identity[1]
            expected = _definition_signature(kind, item)
            for starter in consumers:
                survivors = new_views.get(starter, {}).get(identity, {})
                if not any(_definition_signature(kind, other) == expected
                           for other in survivors.values()):
                    return []
            return consumers

        findings.extend(_compare_view(
            "jar", module, _view(before, [module]) if module in before else {},
            _view(after, [module]) if module in after else {}, removal_coverage,
        ))
    for starter in sorted(old_views.keys() | new_views.keys()):
        findings.extend(_compare_view("starter", starter, old_views.get(starter, {}),
                                      new_views.get(starter, {})))
    return sorted(findings, key=lambda finding: (
        finding["scope"], finding["origin"], finding["key"], finding["category"],
        finding["resource"], finding["kind"], finding.get("field", ""),
    ))
