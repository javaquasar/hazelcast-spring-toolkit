"""Bind reviewed Java API decisions to one fresh, verified comparison."""

import json
import os
from pathlib import Path
import subprocess
import sys
from zipfile import ZipFile

from api_inputs import GROUP, ROOT, published, sha, staged, write
from api_review import validate


SCANNER_RETENTION = {
    "artifact": "hazelcast-toolkit-scan-reflections",
    "symbols": (
        "io.github.javaquasar.hazelcast.toolkit.scan.reflections.compat.CompactClassesScanner",
        "io.github.javaquasar.hazelcast.toolkit.scan.reflections.compat.CompactScanResult",
    ),
}


def distinct(pairs):
    values = {}
    for key, value in pairs:
        if key in values:
            raise ValueError(f"Duplicate JSON key: {key}")
        values[key] = value
    return values


def load(path):
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=distinct)


def verify(status, report, modules, pins, hashes, version, digest, head, run):
    if status != {"schema": 1, "status": "complete"}:
        raise ValueError("Incomplete Java API comparison")
    expected = {"schema": 1, "group": GROUP, "previous": pins["version"], "revision": pins["revision"],
                "tool": pins["tool"], "candidate": version, "manifest": digest,
                "candidateRevision": head, "run": run}
    for key, value in expected.items():
        if report.get(key) != value:
            raise ValueError(f"Unexpected comparison {key}")
    ids = set(pins["artifacts"])
    if set(report["inputs"]) != ids or set(modules) != ids or set(hashes) != ids:
        raise ValueError("Unexpected comparison inventory")
    if report["modules"] != modules:
        raise ValueError("Normalized findings differ from report")
    for name in sorted(ids):
        for lane, inventory in (("previous", pins["artifacts"]), ("candidate", hashes)):
            if report["inputs"][name][lane]["hashes"] != inventory[name]:
                raise ValueError(f"Unexpected {lane} hashes for {name}")
    return expected


def check_retained(notes, pairs):
    for note in notes:
        artifact = note["artifact"]
        with ZipFile(pairs[artifact]["jar"]) as jar:
            for name in note["symbols"]:
                if name.replace(".", "/") + ".class" not in jar.namelist():
                    raise ValueError(f"Missing retained type: {artifact}: {name}")


def check_scanner_annotations(pairs):
    artifact = SCANNER_RETENTION["artifact"]
    scripts = ROOT / "scripts"
    result = subprocess.run([
        "java", "--class-path", scripts, "--add-modules", "jdk.jdeps",
        "--add-exports", "jdk.jdeps/com.sun.tools.classfile=ALL-UNNAMED",
        scripts / "ApiScannerRetention.java", pairs[artifact]["jar"], *SCANNER_RETENTION["symbols"],
    ], capture_output=True, text=True, errors="replace")
    if result.returncode:
        raise ValueError(f"Scanner retention failed: {artifact}: {result.stderr.strip()}")


def main(output, repo, version, digest, run, inputs):
    result = output / "review.json"
    write(result, {"status": "incomplete"})
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if os.environ.get("EXPECTED_SHA", head) != head:
        raise ValueError("Candidate checkout differs from EXPECTED_SHA")
    pins = load(ROOT / "gradle/api-baseline.json")
    pairs, _ = staged(repo, version, pins["artifacts"], digest)
    hashes = {name: {ext: sha(path) for ext, path in pair.items()} for name, pair in pairs.items()}
    modules = load(output / "findings.json")
    evidence = verify(load(output / "status.json"), load(output / "report.json"), modules,
                      pins, hashes, version, digest, head, run)
    register = ROOT / "gradle/api-review.json"
    decisions = load(register)
    coverage = validate(modules, decisions)
    notes = [*decisions["retainedNotes"], SCANNER_RETENTION]
    check_retained(notes, published(load(Path(inputs))["modules"], pins))
    check_retained(notes, pairs)
    check_scanner_annotations(pairs)
    write(result, dict(evidence, status="complete", register=sha(register),
                       findings=sha(output / "findings.json"), coverage=coverage))
    print(f"Reviewed {coverage['totalReviewed']} findings across {len(modules)} modules")


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]), *sys.argv[3:])
