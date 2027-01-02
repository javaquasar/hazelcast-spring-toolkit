"""Recheck one unsigned Stage D rehearsal. Never approve publication."""
import argparse
import json
from pathlib import Path
import subprocess

from api_inputs import ARTIFACTS, GROUP, PAYLOADS, ROOT, is_final_version, sha
from api_policy import BOOTS, require
from api_review_gate import load
from final_payload import comparisons, evidence_hashes, verify_final
from retained import verify_final as verify_retained
from direct_inputs import descriptor
from evolution import EXPECTED


def check_distribution(manifest, hashes, candidate):
    require(is_final_version(candidate) and hashes.keys() == ARTIFACTS, "Incomplete distribution")
    for module, pair in hashes.items():
        stem = f"{GROUP.replace('.', '/')}/{module}/{candidate}/{module}-{candidate}"
        require(pair.keys() == set(PAYLOADS) and all(
            manifest.get(f"{stem}.{ext}") == digest and isinstance(digest, str) and len(digest) == 64
            for ext, digest in pair.items()), f"Unrelated distribution: {module}")


def check_reconnect(row):
    require(isinstance(row, dict) and row.get("status") in ("CONVERGED", "NOT_CONVERGED")
            and type(row.get("samples")) is int and row["samples"] > 0, "Invalid reconnect outcome")
    counts = [row.get(k) for k in ("fresh", "stale", "unavailable")]
    require(all(isinstance(pair, list) and len(pair) == 2 and
                all(type(n) is int and n >= 0 for n in pair) for pair in counts), "Invalid per-key counts")
    for fresh, stale, unavailable in zip(*counts):
        require(fresh + stale + unavailable == row["samples"]
                and (row["status"] != "CONVERGED" or fresh >= 3), "Inconsistent convergence")


def check_boundaries(pairs):
    require(len(pairs) == 2, "Incomplete member boundaries")
    seen = set()
    for i, row in enumerate(pairs, 5):
        old, new = f"5.{i}.0", f"5.{i+1}.0"
        reason = (f"Joining node's version {new} is not compatible with cluster version 5.{i} "
                  "(Rolling Member Upgrades are only supported in Hazelcast Enterprise)")
        require(row["seedVersion"] == old and row["attempted"] == new and row["phase"] == "passed"
                and row["rejection"] == reason, "Unexpected Community member result")
        seen.update((row["seed"], row["restored"]))
    require(len(seen) == 4 and all(seen), "Missing independent recovery peers")


def check_evolution(schema):
    rows = schema["checkpoints"]
    require(schema["stopped"] is True and len(rows) == 1 + len(EXPECTED)
            and rows[0]["phase"] == "ready" and rows[0]["member"], "Missing schema checkpoints")
    for row, (phase, (revision, label, puts)) in zip(rows[1:], EXPECTED.items()):
        require(row == dict(rows[0], phase=phase, revision=revision, label=label, puts=puts),
                f"Inconsistent schema observation: {phase}")


def assess(root, revision, candidate, attempt):
    report = load(root / "report.json")
    identity = dict(candidate=candidate, candidateRevision=revision, verificationRun=attempt,
                    inputKind="rehearsal", bundleSha256="", manifest=sha(root / "consumer-manifest.json"))
    require(report.get("status") == "complete" and identity.items() <= report.items()
            and report["evidence"] == evidence_hashes(root), "Stale, incomplete or changed rehearsal")
    hashes = report["inputs"]
    check_distribution(load(root / "consumer-manifest.json"), hashes, candidate)
    comparisons(root, identity, hashes)
    api = load(root / "direct-api/report.json")
    history = load(root / "api-compatibility/review.json")
    metadata = load(root / "configuration-metadata/report.json")
    upgrade = root / "upgrade"
    require(report["logging"] == ["module", "pom"], "Missing logging evidence")
    for mode in report["logging"]:
        evidence = load(upgrade / f"logging/{mode}/report.json")
        expected = dict(phase="passed", metadata=mode, revision=revision, stage=identity["manifest"],
                        verificationRun=attempt, candidate=candidate, inputKind="rehearsal", bundleSha256="")
        require(expected.items() <= evidence.items(), f"Stale logging result: {mode}")
    require(verify_final(upgrade, BOOTS, identity, hashes) == report["historical"] == report["direct"] == 3
            and verify_retained(upgrade, BOOTS, identity, hashes) == report["retained"] == 3,
            "Incomplete migration matrix")
    members = load(upgrade / "members/report.json")
    schema = load(upgrade / "evolution/report.json")
    for data in (members, schema):
        require(data["revision"] == revision and data["verificationRun"] == attempt
                and data["phase"] == "passed", "Unrelated cluster evidence")
    require(schema["stage"] == identity["manifest"] and schema["candidate"] == candidate
            and schema["published"] == descriptor()["version"], "Wrong schema inputs")
    check_boundaries(members["pairs"])
    check_evolution(schema)
    reconnect = {}
    for boot in BOOTS:
        example = load(root / f"example-spring-boot{boot}.json")
        require(example["boot"] == boot and example["version"] == candidate
                and example["verificationRun"] == attempt and example["manifest"] == identity["manifest"]
                and example["counts"]["PredictableCacheReadsCompatibilityTest"] == 4
                and sum(example["counts"].values()) == report["examples"][boot], "Unrelated example")
        reconnect[boot] = example["reconnect"]
        check_reconnect(reconnect[boot])
    paths = subprocess.check_output(["git", "diff", "--name-only", descriptor()["revision"], revision,
                                     "--", "toolkit-*/src/main/**", "toolkit-*/build.gradle",
                                     "gradle/configuration-contract.json", "gradle/api-review.json"],
                                    cwd=ROOT, text=True).splitlines()
    require(report["evidence"] == evidence_hashes(root), "Changed assessment inputs")
    return dict(identity, local="passed", modules=len(hashes), examples=report["examples"],
                directApi=dict(previous=api["previous"], types=sum(m["types"] for m in api["modules"].values()),
                               findings=api["findingCount"]),
                historicalApi=dict(previous=history["previous"], reviewed=history["coverage"]["totalReviewed"]),
                configuration=dict(previous=metadata["previous"], nonblocking=len(metadata["findings"])),
                reconnect=reconnect, reviewPaths=paths, decision="NO-GO for release",
                outsideEvidence=["remote CI matrix", "signed distribution", "maintainer approval"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("revision")
    parser.add_argument("candidate")
    parser.add_argument("attempt")
    args = parser.parse_args()
    print(json.dumps(assess(args.directory, args.revision, args.candidate, args.attempt), indent=2))
