"""Check normalized API findings against the checked-in human review register.

Each group shares one decision across its explicit [fully qualified symbol,
category, JVM descriptor, SHA-256] entries. The artifact is the enclosing
module key. Retained API notes never count as decisions on findings.
Comparison provenance and execution of the referenced evidence are separate.
"""

import hashlib
import json
import re
from collections import Counter


_ARTIFACTS = {"hazelcast-toolkit-" + suffix for suffix in (
    "core", "metrics-spring", "runtime", "scan-api", "scan-reflections",
    "spring-boot2", "spring-boot3", "spring-boot4", "spring-common", "test",
)}
_CLASSIFICATIONS = {"compatibility-candidate", "framework-wiring", "implementation-exposure", "experimental"}
_CATEGORIES = {"class", "constructor", "field", "method", "overload"}
_FLAGS = ("binaryCompatible", "sourceCompatible", "bridge", "synthetic", "deprecated")
_FINDING_FIELDS = {"symbol", "category", "descriptor", "status", "severity", "changes", *_FLAGS}
_DECISION_FIELDS = {"classification", "reason", "evidence", "action", "guidance"}
_IDENTIFIER = r"(?:[^\W\d]|\$)[\w$]*"
_CLASS = rf"{_IDENTIFIER}(?:\.{_IDENTIFIER})+"
_SYMBOL = rf"{_CLASS}(?:#(?:{_IDENTIFIER}|<init>))?"
_OBJECT = rf"L{_IDENTIFIER}(?:/{_IDENTIFIER})*;"
_TYPE = rf"\[*(?:[BCDFIJSZ]|{_OBJECT})"
_METHOD = rf"\((?:{_TYPE})*\)(?:V|{_TYPE})"
_EVIDENCE = r"(?:[A-Za-z0-9_-][A-Za-z0-9_.-]*/)*[A-Za-z0-9_-][A-Za-z0-9_.-]*\.[A-Za-z0-9]+(?:#[A-Za-z0-9_-]+)?"


def fingerprint(finding):
    """Hash the full normalized finding, excluding no state or compatibility flags."""
    normalized = dict(finding)
    # These are sorted collections in api_findings, not ordered arguments.
    for field in ("changes", "details"):
        if field in normalized:
            normalized[field] = sorted(normalized[field])
    data = json.dumps(normalized, sort_keys=True, separators=(",", ":"), ensure_ascii=True)
    return hashlib.sha256(data.encode("ascii")).hexdigest()


def _object(value, required, where, optional=()):
    if not isinstance(value, dict):
        raise ValueError(f"{where} must be an object")
    missing = required - value.keys()
    extra = value.keys() - required - set(optional)
    if missing or extra:
        raise ValueError(f"{where}: missing fields {sorted(missing)}, unexpected fields {sorted(extra)}")


def _list(value, where, *, nonempty=False):
    if not isinstance(value, list) or (nonempty and not value):
        raise ValueError(f"{where} must be {'a nonempty' if nonempty else 'an'} array")


def _text(value, where):
    if not isinstance(value, str) or not value.strip() or value != value.strip():
        raise ValueError(f"{where} must be nonempty trimmed text")


def _matches(pattern, value, where):
    if not isinstance(value, str) or re.fullmatch(pattern, value) is None:
        raise ValueError(f"Invalid {where}: {value!r}")


def _key(artifact, symbol, category, descriptor):
    _matches(_SYMBOL, symbol, f"symbol in {artifact}")
    if not isinstance(category, str) or category not in _CATEGORIES:
        raise ValueError(f"Invalid category for {artifact}: {symbol}")
    owner, _, member = symbol.partition("#")
    if ((category == "class") != (not member)
            or (category == "constructor" and member != "<init>")
            or (member == "<init>" and category not in {"constructor", "overload"})):
        raise ValueError(f"Invalid symbol/category for {artifact}: {symbol} [{category}]")
    pattern = _METHOD if category in {"method", "constructor", "overload"} else _TYPE
    _matches(pattern, descriptor, f"descriptor for {artifact}: {symbol}")
    if ((category == "class" and descriptor != "L" + owner.replace(".", "/") + ";")
            or (member == "<init>" and not descriptor.endswith(")V"))):
        raise ValueError(f"Invalid descriptor for {artifact}: {symbol}: {descriptor}")
    return artifact, symbol, category, descriptor


def _label(key):
    artifact, symbol, category, descriptor = key
    return f"{artifact}: {symbol} [{category}] {descriptor}"


def _finding(artifact, item):
    _object(item, _FINDING_FIELDS, f"Finding in {artifact}", ("details", "previousDescriptor"))
    key = _key(artifact, item["symbol"], item["category"], item["descriptor"])
    where = _label(key)
    for field in _FLAGS:
        if type(item[field]) is not bool:
            raise ValueError(f"{where}: {field} must be boolean")
    for field in ("changes", "details"):
        if field in item:
            _list(item[field], f"{where}: {field}")
            for entry in item[field]:
                _text(entry, f"{where}: {field} item")
    # A decision, even with an updated fingerprint, cannot waive these risks.
    for side in ("binary", "source"):
        if not item[side + "Compatible"]:
            raise ValueError(f"{side.capitalize()} compatibility risk: {where}")
    status = item["status"]
    if status == "REMOVED":
        raise ValueError(f"Removed declaration: {where}")
    if "previousDescriptor" in item:
        raise ValueError(f"Replaced descriptor: {where}")
    if status not in ("NEW", "UNCHANGED", "MODIFIED"):
        raise ValueError(f"Invalid declaration status for {where}: {status!r}")
    severity = "info" if status == "NEW" and item["category"] != "overload" else "review"
    if item["severity"] != severity:
        raise ValueError(f"Invalid severity for {where}: expected {severity}")
    return key


def _evidence(references, where):
    _list(references, f"{where}: evidence", nonempty=True)
    for ref in references:
        _matches(_EVIDENCE, ref, f"evidence reference for {where}")


def _module_names(modules, where):
    if not isinstance(modules, dict):
        raise ValueError(f"{where} must be an object")
    if modules.keys() != _ARTIFACTS:
        raise ValueError(f"{where}: missing {sorted(_ARTIFACTS - modules.keys())}, "
                         f"unexpected {sorted(modules.keys() - _ARTIFACTS)}")


def _reviews(artifact, groups):
    _list(groups, f"{artifact}: groups")
    reviews, gaps, group_ids = {}, {}, set()
    for group in groups:
        _object(group, _DECISION_FIELDS | {"entries", "id"}, f"Decision in {artifact}", ("wiring", "evidenceGap"))
        group_id = group["id"]
        _matches(r"[a-z][a-z0-9]*(?:-[a-z0-9]+)*", group_id, f"decision id in {artifact}")
        where = f"{artifact}/{group_id}"
        if group_id in group_ids:
            raise ValueError(f"Duplicate decision group: {where}")
        group_ids.add(group_id)
        classification = group["classification"]
        if not isinstance(classification, str) or classification not in _CLASSIFICATIONS:
            raise ValueError(f"Invalid classification for {where}: {classification!r}")
        if group["action"] not in ("no-action", "migrate"):
            raise ValueError(f"Invalid action for {where}: explicit no-action or migration required")
        for field in ("reason", "guidance"):
            _text(group[field], f"{where}: {field}")
        if classification == "framework-wiring" or "wiring" in group:
            _text(group.get("wiring"), f"{where}: wiring")
        if "evidenceGap" in group:
            _text(group["evidenceGap"], f"{where}: evidenceGap")
            gaps[group_id] = group["evidenceGap"]
        _evidence(group["evidence"], where)
        _list(group["entries"], f"{where}: entries", nonempty=True)
        for entry in group["entries"]:
            if not isinstance(entry, list) or len(entry) != 4:
                raise ValueError(f"Invalid review entry in {where}: expected [symbol, category, descriptor, fingerprint]")
            key = _key(artifact, *entry[:3])
            if key in reviews:
                raise ValueError(f"Duplicate review: {_label(key)}")
            _matches(r"[0-9a-f]{64}", entry[3], f"fingerprint for {_label(key)}")
            reviews[key] = (entry[3], classification)
    return reviews, gaps


def _retained_notes(notes):
    _list(notes, "retainedNotes")
    seen = set()
    for note in notes:
        _object(note, {"artifact", "symbols", "note", "evidence"}, "Retained note")
        artifact = note["artifact"]
        if not isinstance(artifact, str) or artifact not in _ARTIFACTS:
            raise ValueError(f"Invalid retained note artifact: {artifact!r}")
        _text(note["note"], f"Retained note in {artifact}")
        _evidence(note["evidence"], f"Retained note in {artifact}")
        _list(note["symbols"], f"Retained symbols in {artifact}", nonempty=True)
        for symbol in note["symbols"]:
            _matches(_CLASS, symbol, f"retained symbol in {artifact}")
            key = artifact, symbol
            if key in seen:
                raise ValueError(f"Duplicate retained note: {artifact}: {symbol}")
            seen.add(key)


def validate(modules, register):
    """Return JSON-ready per-artifact review coverage or raise ValueError.

    Both inputs are parsed JSON. This function performs no I/O, generates no
    decisions, and does not attest that cited tests were executed or passed.
    """
    _module_names(modules, "Finding module inventory")
    _object(register, {"schema", "modules", "retainedNotes"}, "Review register")
    if type(register["schema"]) is not int or register["schema"] != 1:
        raise ValueError("Unsupported review register schema")
    _module_names(register["modules"], "Review module inventory")
    _retained_notes(register["retainedNotes"])
    summary = {}
    for artifact in sorted(modules):
        inventory = modules[artifact]
        _object(inventory, {"types", "findings"}, f"Finding inventory for {artifact}")
        types = inventory["types"]
        if type(types) is not int or types < 1:
            raise ValueError(f"Invalid types count for {artifact}")
        _list(inventory["findings"], f"{artifact}: findings")
        findings = {}
        for item in inventory["findings"]:
            key = _finding(artifact, item)
            if key in findings:
                raise ValueError(f"Duplicate finding: {_label(key)}")
            findings[key] = item

        review = register["modules"][artifact]
        _object(review, {"owner", "groups"}, f"Review inventory for {artifact}")
        owner = artifact.removeprefix("hazelcast-")
        if review["owner"] != owner:
            raise ValueError(f"Invalid owner for {artifact}: expected {owner}")
        reviewed, gaps = _reviews(artifact, review["groups"])
        problems = []
        for kind, keys in (("Missing review", findings.keys() - reviewed.keys()),
                           ("Orphaned review", reviewed.keys() - findings.keys())):
            if keys:
                more = f" (and {len(keys) - 1} more)" if len(keys) > 1 else ""
                problems.append(f"{kind}: {_label(min(keys))}{more}")
        if problems:
            raise ValueError("; ".join(problems))
        classifications = Counter()
        for key in sorted(findings):
            digest, classification = reviewed[key]
            if fingerprint(findings[key]) != digest:
                raise ValueError(f"Changed details; fresh review required: {_label(key)}")
            classifications[classification] += 1
        summary[artifact] = {
            "owner": owner, "types": types, "findings": len(findings), "reviewed": len(reviewed),
            "classifications": dict(sorted(classifications.items())), "evidenceGaps": dict(sorted(gaps.items())),
        }
    return {"totalFindings": sum(item["findings"] for item in summary.values()),
            "totalReviewed": sum(item["reviewed"] for item in summary.values()), "modules": summary}
