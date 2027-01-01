"""Compile against the reviewed release once, then perform a cold A -> B -> A."""
import hashlib
import os
from pathlib import Path
import re
import sys
import tempfile
import time

import upgrade
from api_inputs import GROUP, read, sha, write
from api_review_gate import load
from direct_inputs import descriptor, descriptor_digest, verified_direct


PHASES = ("baseline", "candidate", "rollback")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def profiles_for(boot):
    prefix = f"example-spring-boot{boot}/src/main/resources/"
    return {path: digest for path, digest in load(upgrade.HERE / "examples.json").items()
            if path.startswith(prefix)}


def challenge(identity, boot, binary):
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
    expected = dict(phase="passed", boot=spring, stage=identity["manifest"],
                    revision=identity["candidateRevision"], verificationRun=identity["verificationRun"],
                    candidate=identity["candidate"], published=pins["version"],
                    source=pins["revision"], descriptor=descriptor_digest())
    require(expected.items() <= report.items(), "Stale or incomplete direct upgrade")
    sequence = report["run"]
    require(re.fullmatch("[0-9a-f]{32}", sequence) and re.fullmatch("[0-9a-f]{64}", report["consumer"]),
            "Invalid direct run or consumer digest")
    profiles = profiles_for(boot)
    require(profiles and report["profiles"] == profiles, "Wrong packaged configuration")
    graphs = report["classpaths"]
    require(set(graphs) == {"baseline", "candidate"}, "Unexpected classpaths")
    upgrade.compare_graphs(graphs["baseline"], graphs["candidate"], report["candidate"],
                           published=pins["version"])
    modules = upgrade.toolkit_modules(boot)
    for lane, graph in graphs.items():
        require({name.split(":")[1] for name in graph if name.startswith(GROUP + ":")} == modules,
                "Unexpected toolkit modules")
        require(graph["org.springframework.boot:spring-boot"][0] == spring and
                all(value[0] == spring for name, value in graph.items()
                    if name.startswith("org.springframework.boot:")), "Wrong Spring Boot version")
        for hz in ("hazelcast", "hazelcast-spring"):
            require(graph["com.hazelcast:" + hz][0] == "5.7.0", "Wrong Hazelcast version")
        if boot == "2":
            require(graph["org.slf4j:slf4j-api"][0] == "1.7.36" and
                    graph["ch.qos.logback:logback-classic"][0] == "1.2.12", "Mixed Boot 2 logging")
        hashes = pins["artifacts"] if lane == "baseline" else candidate_hashes
        for module in modules:
            require(graph[f"{GROUP}:{module}"][1] == hashes[module]["jar"], "Wrong toolkit JAR")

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
    identity = dict(candidateRevision=head, verificationRun=config["verificationRun"],
                    manifest=digest, candidate=config["version"])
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
    hashes = {name: {"jar": sha(files["jar"])} for name, files in new.items()}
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
