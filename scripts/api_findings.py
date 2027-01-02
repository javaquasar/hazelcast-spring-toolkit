"""Normalize full protected-access japicmp 0.23.1 XML reports."""

import json
import subprocess
from collections import defaultdict
from pathlib import Path
from xml.etree import ElementTree as ET


_MEMBERS = ("constructors", "fields", "methods")
_VISIBLE = {"PUBLIC", "PROTECTED"}
_PRIMITIVES = {
    "boolean": "Z", "byte": "B", "char": "C", "short": "S",
    "int": "I", "long": "J", "float": "F", "double": "D", "void": "V",
}


def _attr(node, key):
    value = node.get(key)
    if not value or value.strip() != value:
        raise ValueError(f"Missing or invalid {node.tag}.{key}")
    return value


def _bool(node, key):
    value = _attr(node, key)
    if value not in ("true", "false"):
        raise ValueError(f"Invalid {node.tag}.{key}")
    return value == "true"


def _one(node, tag):
    matches = node.findall(tag)
    if len(matches) != 1:
        raise ValueError(f"Expected one {node.tag}/{tag}")
    return matches[0]


def _items(node, tag):
    group = _one(node, tag)
    if any(item.tag != tag.removesuffix("s") for item in group):
        raise ValueError(f"Unexpected element in {tag}")
    return group


def _type(name, *, allow_void=False):
    dimensions = 0
    while name.endswith("[]"):
        name = name[:-2]
        dimensions += 1
    if (not name or name == "n.a." or any(c in "[];/()" or c.isspace() for c in name)
            or (name == "void" and (dimensions or not allow_void))):
        raise ValueError(f"Invalid Java type: {name!r}")
    return "[" * dimensions + _PRIMITIVES.get(name, "L" + name.replace(".", "/") + ";")


def _parameters(node):
    return "".join(_type(_attr(p, "type")) for p in _items(node, "parameters"))


def _descriptor(node, side):
    if node.tag == "class":
        return _type(_attr(node, "fullyQualifiedName"))
    if node.tag == "field":
        return _type(_attr(_one(node, "type"), side))
    result = "V" if node.tag == "constructor" else _type(
        _attr(_one(node, "returnType"), side), allow_void=True)
    return f"({_parameters(node)}){result}"


def _generics(group):
    types = []
    for item in group:
        wildcard = _attr(item, "genericWildCard")
        if wildcard not in {"NONE", "UNBOUNDED", "EXTENDS", "SUPER"}:
            raise ValueError(f"Unknown wildcard: {wildcard}")
        name = _attr(item, "type")
        if wildcard in {"EXTENDS", "SUPER"}:
            name = f"? {wildcard.lower()} {name}"
        types.append(name + _generics(_items(item, "genericTypes")))
    return "<" + ", ".join(types) + ">" if types else ""


def _generic_changes(node):
    slots = [node] if node.tag == "field" else node.findall("parameters/parameter")
    slots += node.findall("returnType") + node.findall("genericTemplates/genericTemplate")
    for index, slot in enumerate(slots):
        label = f"parameter[{index}]" if slot.tag == "parameter" else slot.tag
        suffixes = ["GenericTypes"]
        if slot.tag == "genericTemplate":
            label = _attr(slot, "name")
            suffixes.append("InterfaceTypes")
        for suffix in suffixes:
            old = _generics(_items(slot, "old" + suffix))
            new = _generics(_items(slot, "new" + suffix))
            if old != new:
                yield f"{label}.{suffix}: {old} -> {new}"


def _annotation_values(annotation):
    # Keep array order and nested values. Bind each value to its annotation,
    # not just to a common element name such as "value".
    def value(item):
        nested = [value(child) for child in _one(item, "values")]
        return [item.attrib, nested] if nested else item.attrib

    for element in _items(annotation, "elements"):
        if _status(element) == "UNCHANGED":
            continue
        sides = [[value(item) for item in _items(element, side + "ElementValues")]
                 for side in ("old", "new")]
        label = _attr(annotation, "fullyQualifiedName") + "." + _attr(element, "name")
        yield label + ": " + " -> ".join(json.dumps(s, sort_keys=True) for s in sides)


def _evidence(node):
    # Class compatibility is aggregated over members. Keep their evidence on
    # their own symbols, including changes under parameters and return types.
    changes = set()
    # Nested type arguments can differ even with UNCHANGED and both flags true.
    details = list(_generic_changes(node))
    for group in node:
        if group.tag in _MEMBERS:
            continue
        for item in group.iter():
            if item.tag == "compatibilityChange":
                changes.add(_attr(item, "type"))
            if item.tag in {"compatibilityChange", "interface", "superclass", "annotation",
                            "element", "genericTemplate", "parameter", "returnType"}:
                _bool(item, "binaryCompatible")
                _bool(item, "sourceCompatible")
                if item.tag != "compatibilityChange":
                    _items(item, "compatibilityChanges")
            if item.tag in {"annotation", "interface"}:
                _attr(item, "fullyQualifiedName")
            if item.tag in {"element", "exception", "genericTemplate"}:
                _attr(item, "name")
            if item.tag in {"annotation", "interface", "superclass", "modifier", "attribute",
                            "classType", "genericTemplate", "parameter", "returnType",
                            "type", "exception", "element", "classFileFormatVersion"}:
                status = _status(item)
                if status == "UNCHANGED":
                    continue
                if item.tag in {"attribute", "modifier", "returnType", "type", "classFileFormatVersion"}:
                    if status != "MODIFIED":
                        continue
                label = item.get("fullyQualifiedName") or item.get("name") or ""
                if item.tag == "modifier":
                    label = f"{_attr(item, 'oldValue')}->{_attr(item, 'newValue')}"
                elif item.tag == "annotation":
                    details.extend(_annotation_values(item))
                elif item.tag == "superclass":
                    label = f"{_attr(item, 'superclassOld')}->{_attr(item, 'superclassNew')}"
                elif item.tag in {"classType", "genericTemplate"}:
                    label += f" {_attr(item, 'oldType')}->{_attr(item, 'newType')}"
                details.append(f"{item.tag} {label}".rstrip() + f": {status}")
    return sorted(changes), sorted(details)


def _status(node):
    status = _attr(node, "changeStatus")
    if status not in {"NEW", "REMOVED", "MODIFIED", "UNCHANGED"}:
        raise ValueError(f"Invalid {node.tag}.changeStatus")
    return status


def _modifiers(node, side):
    return {_attr(m, side) for m in _items(node, "modifiers")}


def _ancestor_signatures(queries, candidate, classpath, jdk):
    if not queries:
        return {}
    helper = Path(__file__).with_name("ApiOverloads.java")
    result = subprocess.run(
        [jdk / "bin/java", "--source", "17", helper, candidate, *classpath],
        input="".join(f"{owner}\t{name}\n" for owner, name in queries),
        capture_output=True, encoding="utf-8", errors="replace",
    )
    if result.returncode:
        reason = next((line for line in result.stderr.splitlines()
                       if line.startswith(("Exception in thread", "Error:", "Caused by:"))),
                      f"Java exited with status {result.returncode}")
        raise ValueError("Cannot inspect candidate ancestors: " + reason)
    lines = result.stdout.splitlines()
    if len(lines) != len(queries):
        raise ValueError("Incomplete ancestor method inventory")
    return {key: set(line.split("\t")) if line else set()
            for key, line in zip(queries, lines)}


def _overloads(classes, candidate, classpath, jdk):
    # A bridge with different erased arguments is not a source overload.
    signatures = defaultdict(set)
    inherited = defaultdict(set)
    bridges = defaultdict(set)
    parents = {}
    candidates = {}
    for owner, cls in classes.items():
        interface = _attr(_one(cls, "classType"), "newType") == "INTERFACE"
        parents[owner] = [_attr(_one(cls, "superclass"), "superclassNew")]
        parents[owner].extend(_attr(i, "fullyQualifiedName") for i in _items(cls, "interfaces")
                              if _status(i) != "REMOVED")
        for group in ("constructors", "methods"):
            for member in _items(cls, group):
                modifiers = _modifiers(member, "newValue")
                if not modifiers & _VISIBLE:
                    continue
                name = "<init>" if group == "constructors" else _attr(member, "name")
                args = f"({_parameters(member)})V"
                if "BRIDGE" in modifiers:
                    bridges[owner, name].add(args)
                if modifiers & {"BRIDGE", "SYNTHETIC"}:
                    continue
                signatures[owner, name].add(args)
                if not (interface and "STATIC" in modifiers):
                    inherited[owner, name].add(args)
                old = _modifiers(member, "oldValue")
                if not old & _VISIBLE or old & {"BRIDGE", "SYNTHETIC"}:
                    candidates[member] = (owner, name, args)

    # XML-only callers can walk local types. The integration supplies the
    # candidate and its isolated classpath, including external ancestors.
    ancestors = {}
    if candidate is not None:
        queries = sorted({(owner, name) for owner, name, _ in candidates.values()
                          if name != "<init>"})
        ancestors = _ancestor_signatures(queries, candidate, classpath, jdk)
    overloads = set()
    for member, (owner, name, args) in candidates.items():
        key = owner, name
        excluded = bridges[key] | {args}
        if key in ancestors:
            if (signatures[key] | ancestors[key]) - excluded:
                overloads.add(member)
            continue
        pending = [owner]
        seen = set()
        while pending:
            current = pending.pop()
            if current in seen:
                continue
            seen.add(current)
            available = signatures if current == owner else inherited
            if available[current, name] - excluded:
                overloads.add(member)
                break
            if name != "<init>":
                pending.extend(parents.get(current, ()))
    return overloads


def _finding(owner, node, overloads, seen, *, member_changes=False):
    status = _status(node)
    binary = _bool(node, "binaryCompatible")
    source = _bool(node, "sourceCompatible")
    for group in ("annotations", "attributes", "compatibilityChanges"):
        _items(node, group)
    if node.tag != "field":
        _items(node, "genericTemplates")
    if node.tag in {"method", "constructor"}:
        _items(node, "exceptions")
    old = _modifiers(node, "oldValue")
    new = _modifiers(node, "newValue")
    if (not (old | new) & _VISIBLE or (status == "NEW" and not new & _VISIBLE)
            or (status == "REMOVED" and not old & _VISIBLE)):
        raise ValueError(f"Missing public or protected access on {owner} {node.tag}")
    symbol = owner
    if node.tag != "class":
        name = _attr(node, "name")
        symbol += "#" + ("<init>" if node.tag == "constructor" else name)
    # A removed bridge can have the same descriptor as a new return type.
    # Only duplicates within one side of the comparison are invalid.
    previous = None if status == "NEW" else _descriptor(node, "oldValue")
    current = None if status == "REMOVED" else _descriptor(node, "newValue")
    for side, signature in (("old", previous), ("new", current)):
        if signature is not None:
            key = (side, symbol, signature)
            if key in seen:
                raise ValueError(f"Duplicate japicmp member: {key}")
            seen.add(key)
    descriptor = current or previous
    changes, details = _evidence(node)
    if not changes and not details:
        if status == "UNCHANGED" and binary and source:
            return None
        if member_changes and status in {"UNCHANGED", "MODIFIED"}:
            return None

    category = "overload" if node in overloads else node.tag
    if not binary:
        severity = "binary"
    elif not source:
        severity = "source"
    elif category == "overload" or status != "NEW":
        severity = "review"
    else:
        severity = "info"
    finding = {
        "symbol": symbol, "descriptor": descriptor, "category": category,
        "status": status, "severity": severity, "changes": changes,
        "binaryCompatible": binary, "sourceCompatible": source,
        "bridge": "BRIDGE" in old | new, "synthetic": "SYNTHETIC" in old | new,
        "deprecated": any(_attr(a, "fullyQualifiedName") == "java.lang.Deprecated"
                          for a in _items(node, "annotations")),
    }
    if previous and previous != descriptor:
        finding["previousDescriptor"] = previous
    if details:
        finding["details"] = details
    return finding


def normalize(xml: Path, *, candidate: Path | None = None, classpath: list[Path] | None = None,
              jdk: Path | None = None, include_names: bool = False) -> dict:
    """Return stable findings, preserving japicmp's binary and source verdicts."""
    try:
        root = ET.parse(xml).getroot()
    except ET.ParseError as exc:
        raise ValueError(f"Malformed japicmp XML: {exc}") from exc
    if (root.tag != "japicmp" or len(root) != 1 or root.get("accessModifier") != "PROTECTED"
            or any(_bool(root, key) for key in ("ignoreMissingClasses", "onlyModifications",
                                                "onlyBinaryIncompatibleModifications"))
            or root.get("ignoreMissingClassesByRegularExpressions")
            or root.get("packagesInclude") != "all" or root.get("packagesExclude") != "n.a."):
        raise ValueError("Expected full protected japicmp report")
    classes = {}
    for cls in _one(root, "classes"):
        name = _attr(cls, "fullyQualifiedName")
        if cls.tag != "class" or name in classes:
            raise ValueError(f"Invalid or duplicate japicmp class: {name}")
        classes[name] = cls
    if not classes:
        raise ValueError("Empty japicmp inventory")
    statuses = {_status(cls) for cls in classes.values()}
    if statuses == {"NEW"}:
        raise ValueError("Empty old japicmp inventory")
    if statuses == {"REMOVED"}:
        raise ValueError("Empty new japicmp inventory")
    if (candidate is None) != (jdk is None) or (candidate is None and classpath is not None):
        raise ValueError("Candidate and JDK are required for classpath inspection")
    overloads = _overloads(classes, candidate, classpath or [], jdk)
    findings = []
    members = {}
    for name, cls in classes.items():
        start = len(findings)
        seen = set()
        for group in _MEMBERS:
            for node in _items(cls, group):
                finding = _finding(name, node, overloads, seen)
                if finding is not None:
                    findings.append(finding)
        finding = _finding(name, cls, overloads, seen, member_changes=len(findings) > start)
        if include_names and _modifiers(cls, "newValue") & _VISIBLE:
            members[name] = sorted(symbol.split("#", 1)[1] + ":" + descriptor
                                   for side, symbol, descriptor in seen if side == "new" and "#" in symbol)
        if finding is not None:
            findings.append(finding)
    findings.sort(key=lambda f: (f["symbol"], f["descriptor"], f["category"], f["status"]))
    result = {"types": len(classes), "findings": findings}
    if include_names:
        result["declarations"] = members
    return result
