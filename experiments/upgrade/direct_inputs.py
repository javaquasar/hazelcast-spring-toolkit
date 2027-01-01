"""Verify the direct rehearsal inputs independently of the 0.17.0 API pins."""

import hashlib
import json
from pathlib import Path
import re
import sys

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
from api_inputs import GROUP, pom_graph, published, sha, staged

DESCRIPTOR = HERE / "direct-baseline.json"
EXAMPLES = HERE / "examples.json"
REGISTRY = ROOT / "docs/release-registry.md"
ARTIFACTS = frozenset(f"hazelcast-toolkit-{name}" for name in (
    "core", "runtime", "scan-api", "scan-reflections", "metrics-spring", "spring-common",
    "spring-boot2", "spring-boot3", "spring-boot4", "test",
))
PAYLOADS = ("jar", "pom", "module")


def _matches(pattern, value):
    return isinstance(value, str) and re.fullmatch(pattern, value) is not None


def _sha256(value):
    return _matches(r"[0-9a-f]{64}", value)


def _unique_object(items):
    obj = {}
    for key, value in items:
        if key in obj:
            raise ValueError(f"Duplicate JSON key: {key}")
        obj[key] = value
    return obj


def _json(text):
    return json.loads(text, object_pairs_hook=_unique_object)


def descriptor():
    """Return reviewed pins after checking the example inventory and published registry."""
    pins = _json(DESCRIPTOR.read_text(encoding="utf-8"))
    if (not isinstance(pins, dict) or set(pins) != {"version", "revision", "artifacts", "examples", "bundle"}
            or not _matches(r"\d+\.\d+\.\d+", pins["version"])
            or not _matches(r"[0-9a-f]{40}", pins["revision"])
            or not all(_sha256(pins[key]) for key in ("examples", "bundle"))):
        raise ValueError("Invalid direct baseline descriptor")
    artifacts = pins["artifacts"]
    if (not isinstance(artifacts, dict) or artifacts.keys() != ARTIFACTS
            or any(not isinstance(pair, dict) or pair.keys() != set(PAYLOADS)
                   or not all(map(_sha256, pair.values())) for pair in artifacts.values())):
        raise ValueError("Invalid direct baseline artifact pins")

    # Bind the reviewed Git blob while allowing CRLF checkouts on Windows.
    examples = EXAMPLES.read_bytes().replace(b"\r\n", b"\n")
    if hashlib.sha256(examples).hexdigest() != pins["examples"]:
        raise ValueError("Unexpected example inventory digest")

    # Use the checked-in record, not Git history or a release tag in the checkout.
    blocks = re.findall(r"^```json\n(.*?)\n^```[ \t]*$", REGISTRY.read_text(encoding="utf-8"), re.M | re.S)
    rows = _json(blocks[0]) if len(blocks) == 1 else None
    if not isinstance(rows, list) or not all(isinstance(row, dict) for row in rows):
        raise ValueError("Invalid release registry")
    matching = [row for row in rows if row.get("version") == pins["version"]]
    if (len(matching) != 1 or matching[0].get("sha") != pins["revision"]
            or matching[0].get("status") != "published"):
        raise ValueError("Direct baseline has no unique matching published registry record")
    return pins


def descriptor_digest():
    """Return the SHA-256 of the descriptor file bytes."""
    return sha(DESCRIPTOR)


def _check_metadata(pairs, version):
    for name, pair in pairs.items():
        metadata = _json(pair["module"].read_text(encoding="utf-8"))
        component = metadata["component"]
        if tuple(component.get(key) for key in ("group", "module", "version")) != (GROUP, name, version):
            raise ValueError(f"Wrong Gradle coordinates for {name}")
        variants = {}
        for variant in metadata["variants"]:
            key = variant["name"]
            if key in variants or "available-at" in variant:
                raise ValueError(f"Duplicate or redirected Gradle variant: {name}:{key}")
            variants[key] = variant
            for kind in ("dependencies", "dependencyConstraints"):
                for dep in variant.get(kind, []):
                    if dep.get("group") == GROUP:
                        sibling, constraint = dep.get("module"), dep.get("version", {})
                        if sibling not in pairs or constraint != {"requires": version}:
                            raise ValueError(f"Invalid Gradle sibling {sibling}:{constraint} in {name}")
        filename = f"{name}-{version}.jar"
        digest = sha(pair["jar"])
        for key in ("apiElements", "runtimeElements"):
            files = variants.get(key, {}).get("files", [])
            if (len(files) != 1 or files[0].get("name") != filename or files[0].get("url") != filename
                    or files[0].get("sha256") != digest):
                raise ValueError(f"Wrong Gradle binary for {name}:{key}")


def _file_id(path):
    stat = path.stat()
    return (stat.st_dev, stat.st_ino) if stat.st_ino else path


def verified_direct(config):
    """Return (pins, old, new, stage digest, old POM graph, new POM graph)."""
    pins = descriptor()
    modules = config["modules"]
    if (config["group"] != GROUP or modules.keys() != ARTIFACTS
            or any(pair.keys() != set(PAYLOADS) for pair in modules.values())):
        raise ValueError("Wrong direct publication inventory")
    expected = config.get("expectedDigest")
    if not _sha256(expected):
        raise ValueError("Expected an independently supplied stage manifest digest")

    repo = Path(config["repo"]).resolve(strict=True)
    new, digest = staged(repo, config["version"], ARTIFACTS, expected)
    seen = set()
    for pair in new.values():
        for path in pair.values():
            resolved = path.resolve(strict=True)
            identity = _file_id(resolved)
            if not resolved.is_relative_to(repo) or identity in seen:
                raise ValueError("Duplicate or external staged payload path")
            seen.add(identity)
    paths = {}
    for name, pair in modules.items():
        paths[name] = {}
        for ext, filename in pair.items():
            path = Path(filename).resolve(strict=True)
            identity = _file_id(path)
            if path.is_relative_to(repo) or identity in seen:
                raise ValueError(f"Duplicate or mixed-source payload: {name}.{ext}")
            seen.add(identity)
            paths[name][ext] = path

    old = published(paths, pins)
    for name, pair in old.items():
        module = paths[name]["module"]
        if sha(module) != pins["artifacts"][name]["module"]:
            raise ValueError(f"Unverified baseline: {name}.module")
        pair["module"] = module
    before = pom_graph(old, pins["version"], consumer=True)
    after = pom_graph(new, config["version"], consumer=True)
    _check_metadata(old, pins["version"])
    _check_metadata(new, config["version"])
    return pins, old, new, digest, before, after
