"""Compile against the reviewed release once, then perform a cold A -> B -> A."""
import hashlib
import os
from pathlib import Path
import re
import sys
import tempfile
import time

import upgrade
import callers
from api_inputs import GROUP, read, sha, write
from api_review_gate import load
from direct_inputs import descriptor, descriptor_digest, verified_direct


PHASES = ("baseline", "candidate", "rollback")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def profiles_for(boot):
    return upgrade.profiles_for(boot)


def challenge(identity, boot, binary):
    if identity.get("inputKind", "snapshot") != "snapshot":
        return callers.fingerprint([upgrade.report_identity(identity), boot, binary, descriptor_digest()])
    fields = [identity[key] for key in ("verificationRun", "candidateRevision", "manifest", "candidate")]
    return hashlib.sha256(":".join([*fields, boot, binary, descriptor_digest()]).encode()).hexdigest()


def verify_launch(result, phase, sequence, boot, stamp):
    require(re.fullmatch(r"[a-f0-9]{32}", result["run"]) and
            re.fullmatch(r"17(?:[.+-].*)?", result["java"]) and result["cluster"].strip(),
            "Invalid JVM identity")
    expected = dict(upgrade.EXPECTED[boot], phase=phase, sequence=sequence, challenge=stamp,
                    java=result["java"], cluster=result["cluster"], recovery="miss-refilled-read",
                    sentinel="written" if phase == "candidate" else "absent")
    upgrade.require_result(result, result["run"], expected)


def validate(report, boot, spring, identity, pins, candidate_hashes):
    expected = dict(upgrade.report_identity(identity), phase="passed", boot=spring, published=pins["version"],
                    source=pins["revision"], descriptor=descriptor_digest())
    if "inputKind" in expected:
        expected["candidateHashes"] = candidate_hashes
    require(all(report.get(key) == value for key, value in expected.items()), "Stale or incomplete direct upgrade")
    sequence = report["run"]
    require(re.fullmatch("[0-9a-f]{32}", sequence) and re.fullmatch("[0-9a-f]{64}", report["consumer"]),
            "Invalid direct run or consumer digest")
    profiles = profiles_for(boot)
    require(profiles and report["profiles"] == profiles, "Wrong packaged configuration")
    graphs = report["classpaths"]
    upgrade.verify_graphs(graphs, boot, spring, pins["version"], identity["candidate"], pins["artifacts"],
                          candidate_hashes, direct=True)
    modules = upgrade.toolkit_modules(boot)

    launches = report["launches"]
    require([entry["phase"] for entry in launches] == list(PHASES), "Missing or out-of-order launch")
    ids, clusters, runtimes = set(), set(), set()
    for entry in launches:
        phase = entry["phase"]
        lane = "candidate" if phase == "candidate" else "baseline"
        result = entry["result"]
        verify_launch(result, phase, sequence, boot, challenge(identity, boot, report["consumer"]))
        ids.add(result["run"])
        clusters.add(result["cluster"])
        runtimes.add(result["java"])
        require(entry["consumer"] == report["consumer"] and entry["profiles"] == profiles,
                "Application or configuration changed")
        expected = {name: graphs[lane][f"{GROUP}:{name}"] for name in modules}
        require(entry["loaded"] == expected, "Wrong runtime origins")
    require(len(ids) == len(clusters) == 3 and len(runtimes) == 1, "Replayed JVM or changed Java")
    return ids


def verify_matrix(root, boots, identity):
    pins = descriptor()
    api = load(root / "api-compatibility/report.json")
    require(all(api[k] == identity[k] for k in ("candidate", "candidateRevision", "manifest")),
            "Unrelated Java comparison")
    candidate = {name: pair["candidate"]["hashes"] for name, pair in api["inputs"].items()}
    require(candidate.keys() == pins["artifacts"].keys(), "Incomplete candidate inventory")
    folders = {f"direct-boot-{boot}-" + identity["verificationRun"] for boot in boots}
    require({p.name for p in root.glob("direct-boot-*")} == folders, "Unexpected direct report set")
    seen = set()
    for boot, spring in boots.items():
        folder = root / (f"direct-boot-{boot}-" + identity["verificationRun"])
        require(list(folder.iterdir()) == [folder / "report.json"], "Unexpected direct artifact")
        report = load(folder / "report.json")
        ids = validate(report, boot, spring, identity, pins, candidate)
        ids.add(report["run"])
        require(len(ids) == 4 and not ids.intersection(seen), "Reused direct run")
        seen.update(ids)
    return len(boots)


def verify_final(root, boots, identity, candidate_hashes):
    """Revalidate both upgrade paths against independently verified final inputs."""
    require(identity.get("inputKind") in ("signed", "rehearsal"), "Expected final upgrade identity")
    upgrade.report_identity(identity)
    require(boots.keys() == upgrade.EXPECTED.keys(), "Incomplete Boot matrix")
    pins = descriptor()
    require(candidate_hashes.keys() == pins["artifacts"].keys() and
            all(isinstance(pair, dict) and pair.keys() == {"jar", "pom", "module"} and
                all(upgrade.matches(r"[0-9a-f]{64}", digest) for digest in pair.values())
                for pair in candidate_hashes.values()), "Incomplete or invalid candidate inventory")

    seen = set()
    folders = {f"boot{boot}" for boot in boots}
    for historical, directory in ((True, root), (False, root / "direct")):
        require(not directory.is_symlink() and {path.name for path in directory.glob("boot*")} == folders,
                "Missing or unexpected upgrade report set")
        for boot, spring in boots.items():
            path = directory / f"boot{boot}/report.json"
            require(path.is_file() and not path.is_symlink() and not path.parent.is_symlink(),
                    f"Missing or linked upgrade report: {path.name} for Boot {boot}")
            try:
                report = load(path)
                require("failure" not in report, "Failed upgrade report")
                if historical:
                    ids = upgrade.verify_historical(report, boot, spring, identity, candidate_hashes)
                else:
                    ids = validate(report, boot, spring, identity, pins, candidate_hashes)
                    ids.add(report["run"])
                    require(len(ids) == 4, "Reused direct run")
            except (AttributeError, IndexError, KeyError, TypeError, ValueError) as error:
                lane = "historical" if historical else "direct"
                raise ValueError(f"Invalid {lane} report for Boot {boot}: {error}") from error
            require(seen.isdisjoint(ids), "Reused upgrade run")
            seen.update(ids)
    return len(boots)


def rehearse(config, work, report):
    boot = config["boot"]
    head = upgrade.git("rev-parse", "HEAD").decode().strip()
    require(os.environ.get("EXPECTED_SHA", head) == head, "Unexpected checkout")
    report.update(revision=head, verificationRun=config["verificationRun"], run=config["run"],
                  boot=config["spring"], stage=config["expectedDigest"], candidate=config["version"])
    pins, old, new, digest, _, _ = verified_direct(config)
    before, baseline = upgrade.inventory(config, "baseline", old)
    after, candidate = upgrade.inventory(config, "candidate", new)
    upgrade.compare_graphs(before, after, config["version"], published=pins["version"])
    identity = upgrade.runner_identity(config, digest, head)
    final = "inputKind" in identity
    hashes = upgrade.payload_hashes(new) if final else {name: {"jar": sha(files["jar"])} for name, files in new.items()}
    if final:
        report.update(upgrade.report_identity(identity), candidateHashes=hashes)
    report.update(published=pins["version"], source=pins["revision"], descriptor=descriptor_digest(),
                  classpaths=dict(baseline=before, candidate=after), launches=[])
    report["phase"] = "compile"
    env = upgrade.launch_environment()
    profiles = report["profiles"] = upgrade.materialize(boot, work)
    jar = upgrade.compile_once(config, work, [baseline[k] for k in sorted(baseline)], env)
    binary = report["consumer"] = sha(jar)
    config["challenge"] = challenge(identity, boot, binary)
    for phase in PHASES:
        report["phase"] = phase
        files, graph, verified = ((candidate, after, new) if phase == "candidate"
                                  else (baseline, before, old))
        upgrade.check_resources(jar, profiles)
        start = time.monotonic()
        result, origins = upgrade.launch(config, work, env, jar, binary, files, graph, verified, phase=phase)
        verify_launch(result, phase, config["run"], boot, config["challenge"])
        require(sha(jar) == binary, "Modified application")
        loaded = {name: [graph[f"{GROUP}:{name}"][0], value]
                  for name, value in upgrade.observed_digests(origins).items()}
        report["launches"].append(dict(phase=phase, consumer=binary, profiles=profiles, loaded=loaded,
                                       result=result, elapsedMs=round((time.monotonic() - start) * 1000)))
    report["phase"] = "validating"
    validate(dict(report, phase="passed"), boot, config["spring"], identity, pins, hashes)
    report["phase"] = "passed"
    print(f"Boot {boot}: {pins['version']} -> {config['version']} -> {pins['version']} passed")


if __name__ == "__main__":
    path = Path(sys.argv[1])
    evidence = {"phase": "inputs"}
    try:
        with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
            rehearse(read(path), Path(tmp), evidence)
    except Exception as error:
        # Keep machine paths and JVM command lines out of CI artifacts.
        evidence["failure"] = dict(phase=evidence["phase"], error=type(error).__name__)
        raise
    finally:
        write(path.with_name("report.json"), evidence)
