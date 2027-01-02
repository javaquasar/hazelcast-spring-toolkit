"""Compare the pinned direct-upgrade release to the staged Java API."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

from api_compatibility import classpath, compare
from api_inputs import ARTIFACTS, GROUP, PAYLOADS, ROOT, distinct, pom_graph, sha, write

sys.path.insert(0, str(ROOT / "experiments/upgrade"))
from direct_inputs import descriptor_digest, verified_direct


METRICS = "hazelcast-toolkit-metrics-spring"
RUNTIME = "hazelcast-toolkit-runtime"


def load(contents):
    return json.loads(contents, object_pairs_hook=distinct)


def review_types(lines, declarations):
    """Reconcile the Java table, including types absent from both change reports."""
    remaining = {(module, name) for module, types in declarations.items() for name in types}
    counts = {}
    for line in lines:
        if not line.startswith("| J"):
            continue
        columns = [cell.strip() for cell in line.strip().strip("|").split("|")]
        if len(columns) != 7 or not all(columns):
            raise ValueError(f"Incomplete Java disposition: {line}")
        key, owner, scope, selectors = columns[:4]
        if (not re.fullmatch(r"J[0-9]+", key) or key in counts or
                scope not in {"protected", "retained", "internal", "experimental"}):
            raise ValueError(f"Invalid Java disposition: {key}")
        counts[key] = 0
        for token in selectors.split(", "):
            if not re.fullmatch(r"`[\w.$]+`", token):
                raise ValueError(f"Invalid type in {key}: {token}")
            pair = ("hazelcast-toolkit-" + owner, "io.github.javaquasar.hazelcast.toolkit." + token[1:-1])
            if pair not in remaining:
                raise ValueError(f"Duplicate or unknown declaration in {key}: {pair}")
            remaining.remove(pair)
            counts[key] += 1
    if remaining:
        raise ValueError(f"Missing Java dispositions: {sorted(remaining)}")
    return counts


def verify_classpaths(modules, lock):
    if not isinstance(lock, dict) or lock.keys() != ARTIFACTS:
        raise ValueError("Wrong direct API classpath lock inventory")
    for name in sorted(ARTIFACTS):
        expected = lock[name]
        previous = modules[name]["previous"]
        if (not isinstance(previous, dict) or not isinstance(expected, list)
                or not all(isinstance(gav, str) for gav in expected)
                or len(expected) != len(previous) or previous.keys() != set(expected)):
            raise ValueError(f"Previous classpath GAVs differ from direct API lock for {name}")
        if not isinstance(modules[name]["candidate"], dict):
            raise ValueError(f"Expected a candidate classpath map for {name}")


def compare_inputs(config, repo, jdk, tool, evidence):
    tool_pin = load((ROOT / "gradle/api-baseline.json").read_bytes())["tool"]
    if sha(tool) != tool_pin["sha256"]:
        raise ValueError("Unexpected japicmp digest")

    if "repo" in config and Path(config["repo"]).resolve() != repo.resolve():
        raise ValueError("Direct API config repo differs from CLI repo")
    modules = config["modules"]
    direct = {**config, "repo": str(repo), "modules": {
        name: {ext: module[ext] for ext in PAYLOADS} for name, module in modules.items()
    }}
    pins, old, new, digest, _, _ = verified_direct(direct)
    lock_bytes = (ROOT / "gradle/direct-api-classpaths.json").read_bytes()
    verify_classpaths(modules, load(lock_bytes))

    # The direct rehearsal graphs model consumers; API resolution needs compile edges.
    before = pom_graph(old, pins["version"])
    after = pom_graph(new, config["version"])
    for graph in (before, after):
        if RUNTIME not in graph[METRICS]:
            graph[METRICS].append(RUNTIME)

    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if not head or config.get("candidateRevision", head) != head or os.environ.get("EXPECTED_SHA", head) != head:
        raise ValueError("Unexpected direct API candidate revision")
    java = subprocess.check_output([jdk / "bin/java", "--version"], text=True).splitlines()[0]
    evidence.update(group=GROUP, previous=pins["version"], revision=pins["revision"],
                    candidate=config["version"], candidateRevision=head, run=config["run"],
                    inputKind=config.get("inputKind", "snapshot"), manifest=digest,
                    descriptor=descriptor_digest(), tool=tool_pin, jdk=java,
                    classpathLock=hashlib.sha256(lock_bytes).hexdigest(), inputs={}, modules={}, findingCount=0)
    external_hashes = {}
    for name in sorted(ARTIFACTS):
        evidence["inputs"][name] = inputs = {}
        paths = []
        for lane, pairs, graph, version in (("previous", old, before, pins["version"]),
                                            ("candidate", new, after, config["version"])):
            external = modules[name][lane]
            cp, details = classpath(name, graph, pairs, external)
            paths.append(cp)
            hashes = {}
            for gav in details["external"]:
                path = Path(external[gav])
                if path not in external_hashes:
                    external_hashes[path] = sha(path)
                hashes[gav] = external_hashes[path]
            inputs[lane] = dict(details, gav=f"{GROUP}:{name}:{version}", externalHashes=hashes,
                                hashes={ext: sha(path) for ext, path in pairs[name].items()})

        result = compare(jdk, tool, old[name]["jar"], new[name]["jar"], *paths, include_names=True)
        count = len(result["findings"])
        evidence["modules"][name] = dict(result, findingCount=count)
        evidence["findingCount"] += count

    if evidence["findingCount"]:
        affected = ", ".join(name for name, result in evidence["modules"].items() if result["findingCount"])
        raise ValueError(f"{evidence['findingCount']} unreviewed API finding(s): {affected}")

    index = ROOT / "docs/stable-contract.md"
    evidence["dispositions"] = review_types(index.read_text(encoding="utf-8").splitlines(), {
        module: result["declarations"] for module, result in evidence["modules"].items()
    })


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("JDK", "CONFIG", "REPO", "OUTPUT"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args(argv)
    args.OUTPUT.mkdir(parents=True, exist_ok=True)
    path = args.OUTPUT / "report.json"
    evidence = {"schema": 1, "status": "incomplete"}
    write(path, evidence)
    try:
        compare_inputs(load(args.CONFIG.read_bytes()), args.REPO, args.JDK,
                       Path(os.environ["JAPICMP_JAR"]), evidence)
        evidence["status"] = "complete"
    finally:
        write(path, evidence)
    print(f"Direct Java API: {len(evidence['modules'])} modules, zero findings")


if __name__ == "__main__":
    main()
