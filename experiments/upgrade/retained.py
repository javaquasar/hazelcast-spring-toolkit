"""Verify retained data independently of the direct cold rollback."""
from contextlib import contextmanager
import hashlib
import os
from pathlib import Path
import queue
import subprocess
import sys
import tempfile
import threading
import time
import uuid

import upgrade
import callers
from api_inputs import GROUP, read, sha, write
from api_review_gate import load
from direct import PHASES, require
from direct_inputs import descriptor, descriptor_digest, verified_direct


HERE = upgrade.HERE
MEMBER_DEPS = ("com.hazelcast:hazelcast", "javax.cache:cache-api")
PROVIDER = "com.hazelcast.client.cache.impl.HazelcastClientCachingProvider"


def challenge(report, sequence):
    fields = ("candidate", "revision", "stage", "verificationRun", "inputKind", "bundleSha256",
              "boot", "descriptor", "consumer", "memberJar", "classpaths", "run")
    return callers.fingerprint(["retained-v1", sequence, {k: report.get(k) for k in fields}])


def values(sequence, stamp, runs):
    def digest(kind):
        writer = runs[1 if kind == "B" else 0]
        revision = 2 if kind == "B" else 1
        data = f"retained-v1\n{sequence}\n{writer}\n{revision}\n{kind}:{stamp}\n{sequence}\n{kind}\n"
        return hashlib.sha256(data.encode("ascii")).hexdigest()
    return {k: digest(k) for k in "ABC"}


def operations(phase, missing):
    # The order matters: a subsequent put must never conceal a failed first read.
    if phase == "baseline":
        return [("raw.get:data", None), ("raw.get:control", None), ("raw.put:data", "A"),
                ("raw.put:control", "C"), ("spring.get:data", "A"), ("spring.get:control", "C")]
    data = "A" if phase == "candidate" else None if missing else "B"
    reads = [(f"{api}.get:{key}", kind) for api in ("raw", "spring")
             for key, kind in (("data", data), ("control", "C"))]
    if phase == "candidate":
        reads.extend([("spring.put:data", "B"), ("raw.get:data", "B")])
    return reads


def validate_client(result, boot, phase, sequence, stamp, ready, negative, expected):
    missing = negative and phase == "rollback"
    ops = operations(phase, missing)
    require(upgrade.matches(r"17(?:[.+-].*)?", result["java"]) and
            upgrade.matches(r"[1-9]\d*", result["pid"]) and result["pid"] != ready["pid"],
            "Invalid retained JVM")
    fields = dict(boot=boot, phase=phase, sequence=sequence, challenge=stamp,
                  java=result["java"], pid=result["pid"], client=result["client"],
                  control=str(negative).lower(), cluster="retained-" + sequence,
                  port=ready["port"], member=ready["member"], cache="retained-" + sequence,
                  dataKey="data-" + sequence, controlKey="control-" + sequence,
                  provider=PROVIDER, mode="client", springMode="jcache", jcacheOwner="client",
                  cacheSharing="raw-spring", shutdown="verified", result="missing-B" if missing else "ok",
                  ops=",".join(name for name, _ in ops))
    if phase == "candidate" and not negative:
        fields["failedMigration"] = "invalid-cache-mode:rejected:closed"
    for index, (name, kind) in enumerate(ops, 1):
        field = f"op.{index}"
        fields[field] = expected[kind] if kind else "absent"
        for counter, action in (("writes", ".put:"), ("reads", ".get:")):
            key = field + "." + counter
            pattern = r"[1-9]\d*" if kind and action in name else "0"
            require(upgrade.matches(pattern, result.get(key)), "Missing or unexpected Compact operation")
            fields[key] = result[key]
    upgrade.require_result(result, result["run"], fields)


def validate(report, boot, spring, identity, pins, candidate_hashes):
    fields = dict(upgrade.report_identity(identity), phase="passed", boot=spring, published=pins["version"],
                  source=pins["revision"], descriptor=descriptor_digest(), inputKind=identity.get("inputKind", "snapshot"))
    if fields["inputKind"] != "snapshot":
        fields.update(candidateHashes=candidate_hashes)
    require("negative" in report and "failure" not in report and
            type(report.get("elapsedMs")) is int and report["elapsedMs"] > 0 and
            report["negative"].keys() == {"run", "stopped", "checkpoints", "launches", "expected"} and
            all(report.get(k) == v for k, v in fields.items()) and
            all(upgrade.matches(callers.HEX, report.get(k)) for k in ("consumer", "memberJar")),
            "Missing or stale retained evidence")
    graphs = report["classpaths"]
    upgrade.verify_graphs(graphs, boot, spring, pins["version"], identity["candidate"], pins["artifacts"],
                          candidate_hashes, direct=True)
    require(graphs["baseline"].get("javax.cache:cache-api", [None])[0] == "1.1.1", "Unexpected JCache")
    seen, runtimes = set(), set()

    def remember(value, is_uuid=False):
        if is_uuid:
            require(str(uuid.UUID(value)) == value, "Invalid Hazelcast identity")
            value = uuid.UUID(value).hex
        require(upgrade.matches("[0-9a-f]{32}", value) and value not in seen, "Invalid or reused retained ID")
        seen.add(value)

    for negative, case in ((False, report), (True, report["negative"])):
        sequence = case["run"]
        remember(sequence)
        launches = case["launches"]
        require([entry["phase"] for entry in launches] == list(PHASES), "Wrong retained launch order")
        runs = [entry["result"]["run"] for entry in launches]
        stamp = challenge(report, sequence)
        expected = values(sequence, stamp, runs)
        require(case["expected"] == expected and case["stopped"] is True, "Changed values or leaked member")
        ready = case["checkpoints"][0]
        remember(ready["member"], True)
        verify_member(case["checkpoints"], expected, negative)
        for entry in launches:
            result = entry["result"]
            remember(result["run"])
            remember(result["client"], True)
            runtimes.add(result["java"])
            phase = entry["phase"]
            graph = graphs["candidate" if phase == "candidate" else "baseline"]
            require(entry["loaded"] == {m: graph[f"{GROUP}:{m}"] for m in upgrade.toolkit_modules(boot)}
                    and entry["consumer"] == report["consumer"] and type(entry["elapsedMs"]) is int
                    and entry["elapsedMs"] > 0, "Invalid retained runtime")
            validate_client(result, boot, phase, sequence, stamp, ready, negative, expected)
    require(len(runtimes) == 1, "Changed Java runtime")
    return seen


def verify_reports(root, boots, identity, candidate_hashes, final):
    pins = descriptor()
    require(boots.keys() == upgrade.EXPECTED.keys() and candidate_hashes.keys() == pins["artifacts"].keys(),
            "Incomplete retained inputs")
    folders = {boot: root / (f"boot{boot}" if final else f"retained-boot-{boot}-" + identity["verificationRun"])
               for boot in boots}
    require(not root.is_symlink() and set(root.glob("boot*" if final else "retained-boot-*")) == set(folders.values()),
            "Unexpected retained report set")
    seen = set()
    for boot, folder in folders.items():
        path = folder / "report.json"
        require(not folder.is_symlink() and path.is_file() and not path.is_symlink() and
                (final or list(folder.iterdir()) == [path]), "Missing or invalid retained artifact")
        try:
            ids = validate(load(path), boot, boots[boot], identity, pins, candidate_hashes)
        except (AttributeError, IndexError, KeyError, TypeError, ValueError) as error:
            raise ValueError(f"Invalid retained report for Boot {boot}: {error}") from error
        require(seen.isdisjoint(ids), "Replayed retained sequence")
        seen.update(ids)
    return len(boots)


def verify_matrix(root, boots, identity):
    api = load(root / "api-compatibility/report.json")
    require(identity.get("inputKind", "snapshot") == "snapshot" and
            all(api[k] == identity[k] for k in ("candidate", "candidateRevision", "manifest")),
            "Unrelated retained comparison")
    candidate = {name: pair["candidate"]["hashes"] for name, pair in api["inputs"].items()}
    return verify_reports(root, boots, identity, candidate, False)


def verify_final(root, boots, identity, candidate_hashes):
    require(identity.get("inputKind") in ("signed", "rehearsal"), "Expected final retained identity")
    return verify_reports(root / "retained", boots, identity, candidate_hashes, True)


def verify_member(checkpoints, expected, negative):
    ready = checkpoints[0]
    identity = {key: ready[key] for key in ("member", "pid", "port")}
    require(upgrade.matches("[1-9][0-9]*", ready["pid"]) and 0 < int(ready["port"]) <= 65535,
            "Invalid retained member")
    rows = [dict(identity, phase="ready")]
    for phase in ("baseline", "candidate", *(["remove"] if negative else []), "rollback"):
        lost = negative and phase in ("remove", "rollback")
        rows.append(dict(identity, phase=phase, size="1" if lost else "2", clients="0",
                         puts="2" if phase == "baseline" else "3", removals="1" if lost else "0",
                         data="absent" if lost else expected["A" if phase == "baseline" else "B"],
                         control=expected["C"]))
    require(checkpoints == rows, "Wrong retained member or cache state")


@contextmanager
def member(config, env, work, libraries, case, stamp, *, main="upgrade.RetainedMember"):
    binary = Path(config["jdk"]) / "bin" / ("java.exe" if os.name == "nt" else "java")
    sequence = case["run"]
    args = [binary, "-Dhazelcast.logging.type=none", "-cp", os.pathsep.join(map(str, libraries)),
            main, "retained-" + sequence, sequence, stamp]
    messages = queue.Queue()
    with subprocess.Popen(args, cwd=work, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          text=True, encoding="utf-8", errors="replace") as process:
        def drain():
            try:
                for line in process.stdout:
                    if line.startswith("RETAINED "):
                        messages.put(line.split()[1:])
            finally:
                messages.put(None)

        reader = threading.Thread(target=drain, daemon=True)
        reader.start()

        def checkpoint(command):
            if command != "ready":
                process.stdin.write(command + "\n")
                process.stdin.flush()
            tokens = messages.get(timeout=45)
            require(tokens and process.poll() is None, "Member exited before checkpoint")
            row = dict(token.split("=", 1) for token in tokens)
            require(len(row) == len(tokens) and row["pid"] == str(process.pid)
                    and row["phase"] == command.split()[0], "Unexpected member checkpoint")
            case["checkpoints"].append(row)
            return row

        try:
            yield checkpoint
            process.stdin.write("stop\n")
            process.stdin.flush()
            require(process.wait(timeout=30) == 0, "Retained member shutdown failed")
            case["stopped"] = True
        finally:
            if process.poll() is None:
                process.kill()
                process.wait(timeout=10)
            reader.join(timeout=5)
            require(not reader.is_alive(), "Member output reader leaked")


def run_sequence(config, work, env, report, case, jars, lanes, negative):
    sequence = case["run"]
    stamp = challenge(report, sequence)
    runs = [uuid.uuid4().hex for _ in PHASES]
    case.update(checkpoints=[], launches=[], stopped=False, expected=values(sequence, stamp, runs))
    client_jar, member_jar = jars
    libraries = [member_jar]
    for name in MEMBER_DEPS:
        path = lanes["baseline"][0][name]
        require(sha(path) == report["classpaths"]["baseline"][name][1], "Modified member runtime")
        libraries.append(path)
    require(sha(member_jar) == report["memberJar"], "Changed member fixture")
    prefix = "negative-" if negative else ""
    report["phase"] = prefix + "member"
    with member(config, env, work, libraries, case, stamp) as checkpoint:
        ready = checkpoint("ready")
        for phase, run in zip(PHASES, runs):
            report["phase"] = prefix + phase
            lane = "candidate" if phase == "candidate" else "baseline"
            files, verified = lanes[lane]
            graph = report["classpaths"][lane]
            args, ordered = upgrade.runtime_arguments(client_jar, report["consumer"], files, graph)
            result_file = work / (run + ".txt")
            require(not result_file.exists(), "Duplicate retained result")
            args.extend(["-Dwriter.baseline=" + runs[0], "-Dwriter.candidate=" + runs[1],
                         "-cp", os.pathsep.join(map(str, ordered)), "upgrade.RetainedClient",
                         config["boot"], run, result_file, phase, sequence, stamp,
                         "retained-" + sequence, ready["port"], ready["member"], str(negative).lower()])
            start = time.monotonic()
            upgrade.execute(config["jdk"], "java", args, work, env, stdout=subprocess.DEVNULL).check_returncode()
            result, origins = upgrade.read_probe(result_file, verified, config["boot"])
            require(result["run"] == run and sha(client_jar) == report["consumer"], "Stale retained launch")
            validate_client(result, config["boot"], phase, sequence, stamp, ready, negative, case["expected"])
            loaded = {name: [graph[f"{GROUP}:{name}"][0], digest]
                      for name, digest in upgrade.observed_digests(origins).items()}
            case["launches"].append(dict(phase=phase, consumer=report["consumer"], loaded=loaded,
                                         result=result, elapsedMs=round((time.monotonic() - start) * 1000)))
            checkpoint(phase if phase == "rollback" else phase + " " + run)
            if negative and phase == "candidate":
                report["phase"] = "negative-remove"
                checkpoint("remove")
        verify_member(case["checkpoints"], case["expected"], negative)


def rehearse(config, work, report):
    start = time.monotonic()
    boot = config["boot"]
    head = upgrade.git("rev-parse", "HEAD").decode().strip()
    require(os.environ.get("EXPECTED_SHA", head) == head, "Unexpected checkout")
    report.update(revision=head, verificationRun=config["verificationRun"], run=config["run"],
                  boot=config["spring"], stage=config["expectedDigest"], candidate=config["version"])
    pins, old, new, digest, _, _ = verified_direct(config)
    before, baseline = upgrade.inventory(config, "baseline", old)
    after, candidate = upgrade.inventory(config, "candidate", new)
    identity = upgrade.runner_identity(config, digest, head)
    hashes = upgrade.payload_hashes(new)
    report.update(upgrade.report_identity(identity))
    if "inputKind" in identity:
        report["candidateHashes"] = hashes
    else:
        report["inputKind"] = "snapshot"
    report.update(published=pins["version"], source=pins["revision"], descriptor=descriptor_digest(),
                  classpaths=dict(baseline=before, candidate=after), negative=dict(run=uuid.uuid4().hex))
    upgrade.verify_graphs(report["classpaths"], boot, config["spring"], pins["version"],
                          config["version"], pins["artifacts"], hashes, direct=True)
    env = upgrade.launch_environment()
    report["phase"] = "compile"
    sources = sorted((HERE / "retained/client").rglob("*.java")) + [HERE / "common/java/upgrade/Origins.java"]
    client = upgrade.compile_jar(config, work, [baseline[k] for k in sorted(baseline)], env, "client", sources)
    server = upgrade.compile_jar(config, work, [baseline[k] for k in MEMBER_DEPS], env, "member",
                                 sorted((HERE / "retained/member").rglob("*.java")))
    report.update(consumer=sha(client), memberJar=sha(server))
    lanes = dict(baseline=(baseline, old), candidate=(candidate, new))
    for negative in (False, True):
        case = report["negative"] if negative else report
        run_sequence(config, work, env, report, case, (client, server), lanes, negative)
    report["phase"] = "validating"
    report["elapsedMs"] = round((time.monotonic() - start) * 1000)
    validate(dict(report, phase="passed"), boot, config["spring"], identity, pins, hashes)
    report["phase"] = "passed"
    print(f"Boot {boot}: retained rollback and missing-B control passed")


def main(path):
    evidence = {"phase": "inputs"}
    start = time.monotonic()
    try:
        with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
            rehearse(read(path), Path(tmp), evidence)
    except (Exception, KeyboardInterrupt) as error:
        evidence["failure"] = dict(phase=evidence["phase"], error=type(error).__name__)
        evidence["phase"] = "failed"
        raise
    finally:
        evidence["elapsedMs"] = round((time.monotonic() - start) * 1000)
        pending = path.with_name("report.tmp")
        write(pending, evidence)
        pending.replace(path.with_name("report.json"))


if __name__ == "__main__":
    main(Path(sys.argv[1]))
