"""Verify the direct rehearsal inputs independently of the 0.17.0 API pins."""

import hashlib
import json
from pathlib import Path
import re
import sys

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
from api_inputs import (
    ARTIFACTS, GROUP, PAYLOADS, candidate_inputs, check_module_metadata, distinct, pom_graph, published, sha,
)

DESCRIPTOR = HERE / "direct-baseline.json"
EXAMPLES = HERE / "examples.json"
REGISTRY = ROOT / "docs/release-registry.md"


def _matches(pattern, value):
    return isinstance(value, str) and re.fullmatch(pattern, value) is not None


def _sha256(value):
    return _matches(r"[0-9a-f]{64}", value)


def _json(text):
    return json.loads(text, object_pairs_hook=distinct)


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

    input_kind = config.get("inputKind", "snapshot")
    directory = Path(config["repo"])
    repo = directory.resolve(strict=True)
    new, digest = candidate_inputs(repo if input_kind == "snapshot" else directory,
                                   config["version"], ARTIFACTS, expected, input_kind)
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
    check_module_metadata(old, pins["version"])
    if input_kind == "snapshot":
        check_module_metadata(new, config["version"])
    return pins, old, new, digest, before, after
