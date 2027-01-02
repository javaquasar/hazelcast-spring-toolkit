"""Run independent Compact readers and writers against a model-free member."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

import retained
import upgrade
from direct import require
from direct_inputs import verified_direct

EXPECTED = {
    "baseline": ("1", "absent", "1"),
    "candidate": ("2", "new", "2"),
    "rollback": ("2", "new", "2"),
    "rewrite": ("3", "absent", "3"),
    "incompatible": ("wrong", "absent", "4"),
    "reject": ("wrong", "absent", "4"),
}


def exercise(config, work, report):
    head = upgrade.git("rev-parse", "HEAD").decode().strip()
    require(os.environ.get("EXPECTED_SHA", head) == head, "Wrong revision")
    pins, old, new, digest, _, _ = verified_direct(config)
    report.update(revision=head, published=pins["version"], candidate=config["version"], stage=digest,
                  run=config["run"], verificationRun=config["verificationRun"], checkpoints=[], stopped=False)
    lanes = {lane: upgrade.inventory(config, lane, payloads)
             for lane, payloads in (("baseline", old), ("candidate", new))}
    graphs = {k: v[0] for k, v in lanes.items()}
    upgrade.verify_graphs(graphs, "3", config["spring"], pins["version"], config["version"],
                          pins["artifacts"], upgrade.payload_hashes(new), direct=True)
    env = upgrade.launch_environment()
    root = upgrade.HERE / "evolution"
    baseline = lanes["baseline"][1]
    libraries = [baseline[name] for name in retained.MEMBER_DEPS]
    member = upgrade.compile_jar(config, work, libraries, env, "server", sorted((root / "member").rglob("*.java")))
    client = upgrade.compile_jar(config, work, [baseline[k] for k in sorted(baseline)], env, "schema",
                                 sorted((root / "java").rglob("*.java")))
    report.update(client=upgrade.sha(client), memberJar=upgrade.sha(member))
    run = config["run"]
    with retained.member(config, env, work, [member, *libraries], report, run,
                         main="upgrade.SchemaMember") as checkpoint:
        ready = checkpoint("ready")
        for phase, observations in EXPECTED.items():
            report["phase"] = phase
            graph, files = lanes["candidate" if phase in ("candidate", "incompatible") else "baseline"]
            args, ordered = upgrade.runtime_arguments(client, report["client"], files, graph)
            args.extend(["-cp", os.pathsep.join(map(str, ordered)), "upgrade.Evolution",
                         "127.0.0.1:" + ready["port"], "retained-" + run, phase, run, ready["member"]])
            result = upgrade.execute(config["jdk"], "java", args, work, env, stdout=subprocess.PIPE, text=True)
            result.check_returncode()
            require(result.stdout.splitlines().count("SUCCESS " + phase) == 1, "Missing schema observation")
            row = checkpoint(phase)
            revision, label, puts = observations
            require(row == dict(ready, phase=phase, revision=revision, label=label, puts=puts),
                    "Unexpected Compact schema, value or mutation count")
    report["phase"] = "passed"


if __name__ == "__main__":
    path = Path(sys.argv[1])
    report = {"phase": "inputs"}
    try:
        with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
            exercise(upgrade.read(path), Path(tmp), report)
    except Exception as error:
        report.update(error=type(error).__name__, phase="failed", failedAt=report["phase"])
        raise
    finally:
        upgrade.write(path.with_name("report.json"), report)
