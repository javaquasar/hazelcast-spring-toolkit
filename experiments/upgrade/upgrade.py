"""Compile a frozen example once, then swap only verified toolkit runtime JARs."""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import uuid
from zipfile import ZipFile, ZipInfo

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
import api_inputs
from api_inputs import GROUP, read, sha, verified_inputs, write
import callers


def compare_graphs(old, new, version, *, published="0.17.0"):
    if published == version:
        raise ValueError("Identical toolkit versions")
    if old.keys() != new.keys():
        raise ValueError("Changed dependency inventory")
    for module, (revision, digest) in old.items():
        if module.startswith(GROUP + ":"):
            if revision != published or new[module][0] != version:
                raise ValueError(f"Incorrect toolkit version: {module}")
        elif new[module] != [revision, digest]:
            raise ValueError(f"Changed external dependency: {module}")


def require_result(actual, run, expected):
    if actual != {"run": run, **expected}:
        raise ValueError("Missing, stale or unexpected probe result")


def toolkit_modules(boot):
    return {f"hazelcast-toolkit-{name}" for name in (
        "core", "runtime", "scan-api", "scan-reflections", "metrics-spring",
        "spring-common", "test", f"spring-boot{boot}")}


def matches(pattern, value):
    return isinstance(value, str) and re.fullmatch(pattern, value) is not None


def report_identity(identity):
    fields = dict(revision=identity["candidateRevision"], stage=identity["manifest"],
                  candidate=identity["candidate"], verificationRun=identity["verificationRun"])
    kind = identity.get("inputKind", "snapshot")
    if kind != "snapshot":
        bundle = identity.get("bundleSha256")
        if (kind not in ("signed", "rehearsal") or
                not (matches(callers.HEX, bundle) if kind == "signed" else bundle == "") or
                not matches(r"[0-9a-f]{40}", fields["revision"]) or not matches(callers.HEX, fields["stage"]) or
                not api_inputs.is_final_version(fields["candidate"]) or
                not isinstance(fields["verificationRun"], str) or not fields["verificationRun"].strip()):
            raise ValueError("Invalid final upgrade identity")
        fields.update(inputKind=kind, bundleSha256=bundle)
    return fields


def runner_identity(config, digest, head):
    identity = dict(candidateRevision=head, manifest=digest, candidate=config["version"],
                    verificationRun=config.get("verificationRun"))
    kind = config.get("inputKind", "snapshot")
    if kind != "snapshot":
        if kind not in ("signed", "rehearsal") or digest != config["expectedDigest"]:
            raise ValueError("Unexpected final upgrade inputs")
        identity.update(inputKind=kind, bundleSha256=config.get("bundleSha256"))
        report_identity(identity)
    return identity


def payload_hashes(files):
    return {name: {ext: sha(path) for ext, path in pair.items()} for name, pair in files.items()}


def profiles_for(boot):
    prefix = f"example-spring-boot{boot}/src/main/resources/"
    return {path: digest for path, digest in read(HERE / "examples.json").items() if path.startswith(prefix)}


def verify_graphs(graphs, boot, spring, published, candidate, old_hashes, new_hashes, *, direct=False):
    if graphs.keys() != {"baseline", "candidate"}:
        raise ValueError("Unexpected classpaths")
    for graph in graphs.values():
        if any(not isinstance(value, list) or len(value) != 2 or not isinstance(value[0], str) or not value[0]
               or not matches(callers.HEX, value[1]) for value in graph.values()):
            raise ValueError("Invalid resolved dependency evidence")
    compare_graphs(graphs["baseline"], graphs["candidate"], candidate, published=published)
    modules = toolkit_modules(boot)
    for lane, graph in graphs.items():
        if {name for name in graph if name.startswith(GROUP + ":")} != {f"{GROUP}:{name}" for name in modules}:
            raise ValueError("Unexpected toolkit modules")
        if (graph.get("org.springframework.boot:spring-boot", [None])[0] != spring or
                any(value[0] != spring for name, value in graph.items() if name.startswith("org.springframework.boot:"))):
            raise ValueError("Wrong Spring Boot version")
        for hz in ("hazelcast", "hazelcast-spring"):
            if graph.get("com.hazelcast:" + hz, [None])[0] != "5.7.0":
                raise ValueError("Wrong Hazelcast version")
        if direct and boot == "2" and (graph.get("org.slf4j:slf4j-api", [None])[0] != "1.7.36" or
                                      graph.get("ch.qos.logback:logback-classic", [None])[0] != "1.2.12"):
            raise ValueError("Mixed Boot 2 logging")
        hashes = old_hashes if lane == "baseline" else new_hashes
        if any(graph[f"{GROUP}:{name}"][1] != hashes[name]["jar"] for name in modules):
            raise ValueError("Wrong toolkit JAR")


def inventory(config, lane, verified):
    toolkit = toolkit_modules(config["boot"])
    files, graph = {}, {}
    for item in config[lane]:
        group, name, revision = item["gav"].split(":")
        module = f"{group}:{name}"
        path = Path(item["file"]).resolve(strict=True)
        if module in files or path in files.values() or path.suffix != ".jar":
            raise ValueError(f"Unexpected or duplicate artifact: {module}")
        digest = sha(path)
        if group == GROUP:
            if name not in toolkit or sha(verified[name]["jar"]) != digest:
                raise ValueError(f"Unverified toolkit module: {name}")
            # Gradle may return a cached copy. Launch the exact verified file,
            # including for siblings whose published and staged bytes coincide.
            path = verified[name]["jar"].resolve(strict=True)
            toolkit.remove(name)
        if group == "org.springframework.boot" and revision != config["spring"]:
            raise ValueError(f"Mixed Boot version: {module}")
        files[module] = path
        graph[module] = [revision, digest]
    if toolkit:
        raise ValueError(f"Missing toolkit modules: {sorted(toolkit)}")
    for name in ("hazelcast", "hazelcast-spring"):
        if graph["com.hazelcast:" + name][0] != "5.7.0":
            raise ValueError("Unexpected Hazelcast version")
    return graph, files


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


def materialize(boot, dest):
    prefix = f"example-spring-boot{boot}/src/main/"
    pins = {k: v for k, v in read(HERE / "examples.json").items() if k.startswith(prefix)}
    paths = git("ls-tree", "-r", "--name-only", "HEAD", "--", prefix).decode().splitlines()
    if not pins or set(paths) != pins.keys():
        raise ValueError("Example source inventory changed")
    for name in paths:
        data = git("show", "HEAD:" + name)
        if hashlib.sha256(data).hexdigest() != pins[name]:
            raise ValueError(f"Example differs from 0.17.0: {name}")
        target = dest / name.removeprefix(prefix)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
    return {k: v for k, v in pins.items() if "/resources/" in k}


def execute(jdk, tool, args, work, env, *, launcher_args=(), **options):
    # Java argument files avoid the Windows command line length limit.
    argfile = work / (tool + ".args")
    argfile.write_text("\n".join('"' + str(arg).replace("\\", "/") + '"' for arg in args),
                       encoding="utf-8")
    binary = Path(jdk) / "bin" / (tool + (".exe" if os.name == "nt" else ""))
    return subprocess.run([binary, *launcher_args, "@" + str(argfile)], cwd=work, env=env, timeout=150, **options)


def check_resources(jar, profiles):
    with ZipFile(jar) as archive:
        for path, digest in profiles.items():
            name = path.split("/resources/", 1)[1]
            if archive.namelist().count(name) != 1 or hashlib.sha256(archive.read(name)).hexdigest() != digest:
                raise ValueError(f"Missing, duplicate or changed resource: {name}")


def compile_once(config, work, libraries, env):
    boot = config["boot"]
    sources = [work / "java", HERE / "common/java", HERE / f"boot{boot}/java"]
    if boot == "3":
        sources.append(HERE / "scanner/java")
    return compile_jar(config, work, libraries, env, "consumer",
                       sorted(path for folder in sources for path in folder.rglob("*.java")))


def compile_jar(config, work, libraries, env, name, sources):
    classes = work / (name + "-classes")
    args = ["--release", "17", "-parameters", "-proc:none", "-encoding", "UTF-8", "-d", classes,
            "-cp", os.pathsep.join(map(str, libraries))]
    args.extend(sources)
    execute(config["jdk"], "javac", args, work, env).check_returncode()
    jar = work / (name + ".jar")
    with ZipFile(jar, "w") as archive:
        for folder in (classes, work / "resources"):
            for path in sorted(folder.rglob("*")):
                # Reflections needs the package entries; fix timestamps for reproducible bytes.
                name = path.relative_to(folder).as_posix()
                if path.is_dir():
                    archive.writestr(ZipInfo(name + "/"), b"")
                else:
                    archive.writestr(ZipInfo(name), path.read_bytes())
    return jar


EXPECTED = {
    "2": dict(profile="legacy-native-cache", springCache="native", jcacheOwner="client",
              memberMap="written", shutdown="verified"),
    "3": dict(profile="jcache", routing="SINGLE_MEMBER", jcacheOwner="client",
              cacheSharing="spring-hibernate", compact="round-trip", listener="delivered", shutdown="verified"),
    "4": dict(profile="none", healthPolicy="strict", health="UP", jcacheOwner="member",
              hibernateL2="hit", listener="delivered-then-removed", shutdown="verified"),
}


def origins_match(observed, verified, boot):
    # Independent of the classpath supplied to the launcher. Even identical
    # siblings must be loaded from the correct verified artifact set.
    expected = {"origin." + name: pair["jar"].resolve(strict=True)
                for name, pair in verified.items()
                if "spring-boot" not in name or name.endswith("spring-boot" + boot)}
    return {key: Path(path).resolve(strict=True) for key, path in observed.items()} == expected


def observed_digests(origins):
    return {key.removeprefix("origin."): sha(Path(path)) for key, path in origins.items()}


def historical_phases(boot):
    controls = {"2": ("shadow", "negative"), "3": ("negative",), "4": ()}
    return ("baseline", "substitution", *controls[boot], "candidate")


def historical_nonce(identity, boot, sequence, phase, binary):
    # The existing launcher echoes its nonce, binding the JVM result without changing its probe.
    return callers.fingerprint([report_identity(identity), boot, sequence, phase, binary])[:32]


def verify_historical(report, boot, spring=None, identity=None, candidate_hashes=None):
    """Revalidate the frozen pair after CI transports the per-line artifact."""
    expected = EXPECTED[boot]
    if (report.get("control") != expected or report.get("upgrade") != expected
            or report.get("baselineAsCandidate") != "rejected"):
        raise ValueError("Incomplete historical runtime evidence")
    graphs = report["classpaths"]
    if identity is None:
        compare_graphs(graphs["baseline"], graphs["candidate"], report["candidate"])
    else:
        pins = read(ROOT / "gradle/api-baseline.json")
        header = dict(report_identity(identity), phase="passed", boot=spring,
                      published=pins["version"], source=pins["revision"], candidateHashes=candidate_hashes)
        if any(report.get(key) != value for key, value in header.items()):
            raise ValueError("Stale or incomplete historical upgrade")
        if report["loaded"].keys() != {"baseline", "candidate"}:
            raise ValueError("Unexpected historical origins")
        verify_graphs(graphs, boot, spring, pins["version"], identity["candidate"], pins["artifacts"], candidate_hashes)
    for lane in ("baseline", "candidate"):
        observed = report["loaded"][lane]
        if set(observed) != toolkit_modules(boot) or any(
                graphs[lane][f"{GROUP}:{name}"][1] != digest for name, digest in observed.items()):
            raise ValueError("Unexpected historical origins")
    callers.validate(report["callers"], boot, report["run"], graphs["baseline"], graphs["candidate"])
    if identity is None:
        return

    profiles = profiles_for(boot)
    if not profiles or report["profiles"] != profiles or not matches(callers.HEX, report["consumer"]):
        raise ValueError("Wrong historical application or configuration")
    if boot == "2" and (not matches(callers.HEX, report.get("mutation")) or report["mutation"] == report["consumer"] or
                        report.get("shadow") != {"rejected": "NATIVE_PROFILE_REQUIRED"} or
                        report.get("negative") != {"rejected": "NATIVE_MANAGER_REQUIRED"}):
        raise ValueError("Incomplete historical Boot 2 controls")
    if boot == "3" and report.get("negative") != {"rejected": "JCACHE_PROFILE_REQUIRED"}:
        raise ValueError("Incomplete historical Boot 3 control")

    launches = report["launches"]
    if [row["phase"] for row in launches] != list(historical_phases(boot)):
        raise ValueError("Missing or out-of-order historical launch")
    ids = {uuid.UUID(report["run"]).hex}

    def remember(run):
        if run in ids:
            raise ValueError("Replayed historical run")
        ids.add(run)

    for lane, cases in report["callers"].items():
        for record in cases.values():
            if lane != "unchanged":
                remember(record["compile"]["run"])
            if "runtime" in record:
                remember(record["runtime"]["run"])
    for row in launches:
        phase = row["phase"]
        binary = report["mutation"] if boot == "2" and phase in ("shadow", "negative") else report["consumer"]
        run = historical_nonce(identity, boot, report["run"], phase, binary)
        loaded = report["loaded"]["candidate" if phase == "candidate" else "baseline"]
        if row != dict(phase=phase, run=run, consumer=binary, loaded=loaded):
            raise ValueError("Stale or inconsistent historical launch")
        remember(run)
    return ids


def runtime_arguments(jar, digest, files, graph):
    if sha(jar) != digest:
        raise ValueError("Changed application bytes")
    args = ["-Dspring.main.banner-mode=off", "-Dlogging.level.root=WARN", "-Dhazelcast.logging.type=none",
            "-Dorigin.consumer=" + str(jar), "-Dspring.config.location=classpath:/"]
    ordered = [jar]
    for name in sorted(files):
        path = files[name]
        if sha(path) != graph[name][1]:
            raise ValueError(f"Changed runtime file: {name}")
        ordered.append(path)
        args.append(f"-Dorigin.{name.split(':')[1]}={path}")
    return args, ordered


def launch(config, work, env, jar, digest, files, graph, verified, reject="", *, phase=None, nonce=None):
    args, ordered = runtime_arguments(jar, digest, files, graph)
    if reject == "JCACHE_PROFILE_REQUIRED":
        args.append("-Dupgrade.omitProfile=true")
    if reject == "NATIVE_PROFILE_REQUIRED":
        args.append("-Dhazelcast.toolkit.spring-cache.mode=native")
    run = nonce if nonce is not None else uuid.uuid4().hex
    if phase:
        args.extend(["-Dupgrade.phase=" + phase, "-Dupgrade.sequence=" + config["run"],
                     "-Dupgrade.challenge=" + config["challenge"]])
    result = work / (run + ".txt")
    if result.exists():
        raise ValueError("Reused JVM result path")
    args.extend(["-cp", os.pathsep.join(map(str, ordered)), "upgrade.Launcher",
                 config["boot"], run, result, reject or "normal"])
    execute(config["jdk"], "java", args, work, env).check_returncode()
    actual, origins = read_probe(result, verified, config["boot"])
    if phase:
        if actual.get("run") != run:
            raise ValueError("Stale JVM result")
        return actual, origins
    require_result(actual, run, {"rejected": reject} if reject else EXPECTED[config["boot"]])
    actual.pop("run")
    return actual, origins


def read_probe(result, verified, boot):
    rows = result.read_text(encoding="utf-8").splitlines()
    actual = dict(row.split("=", 1) for row in rows)
    if len(actual) != len(rows):
        raise ValueError("Duplicate probe result")
    origins = {k: actual.pop(k) for k in list(actual) if k.startswith("origin.")}
    if not origins_match(origins, verified, boot):
        raise ValueError("Wrong runtime origins")
    return actual, origins


def remove_native(original, mutated):
    # This disposable control never replaces the verified baseline or candidate.
    profile = "application-legacy-native-cache.yml"
    with ZipFile(original) as src, ZipFile(mutated, "w") as out:
        for name in src.namelist():
            data = src.read(name)
            if name == profile:
                block = b"    spring-cache:\n      mode: native\n"
                if data.count(block) != 1:
                    raise ValueError("Missing YAML control target")
                data = data.replace(block, b"")
            out.writestr(ZipInfo(name), data)
    return sha(mutated)


def launch_environment():
    return {k: v for k, v in os.environ.items() if k.upper() in {
        "SYSTEMROOT", "WINDIR", "PATH", "JAVA_HOME", "USERPROFILE", "HOME", "TEMP", "TMP", "LANG"}}


def rehearse(config, work, report):
    boot = config["boot"]
    env = launch_environment()
    report["phase"] = "inputs"
    pins, old, new, digest, _, _ = verified_inputs(config, Path(config["repo"]), consumer=True)
    before, baseline = inventory(config, "baseline", old)
    after, candidate = inventory(config, "candidate", new)
    compare_graphs(before, after, config["version"])
    head = git("rev-parse", "HEAD").decode().strip()
    identity = runner_identity(config, digest, head)
    final = "inputKind" in identity
    report.update(revision=head, stage=digest, run=config["run"],
                  boot=config["spring"], published=pins["version"], candidate=config["version"],
                  profiles=materialize(boot, work), classpaths={"baseline": before, "candidate": after})
    if final:
        if os.environ.get("EXPECTED_SHA", head) != head:
            raise ValueError("Unexpected checkout")
        report.update(report_identity(identity), source=pins["revision"], candidateHashes=payload_hashes(new), launches=[])
    report["phase"] = "compile"
    jar = compile_once(config, work, [baseline[k] for k in sorted(baseline)], env)
    check_resources(jar, report["profiles"])
    binary = report["consumer"] = sha(jar)

    def run_probe(phase, archive=jar, jar_hash=binary, reject=""):
        files, graph, verified = (candidate, after, new) if phase == "candidate" else (baseline, before, old)
        kwargs = {"nonce": historical_nonce(identity, boot, config["run"], phase, jar_hash)} if final else {}
        args = (config, work, env, archive, jar_hash, files, graph, verified)
        if reject:
            args += (reject,)
        result, origins = launch(*args, **kwargs)
        if final:
            report["launches"].append(dict(phase=phase, run=kwargs["nonce"], consumer=jar_hash,
                                           loaded=observed_digests(origins)))
        return result, origins

    report["phase"] = "baseline"
    report["control"], observed = run_probe("baseline")
    report["phase"] = "negative"
    # Replay a successful control in another JVM. Identical observations
    # must not let the second baseline pass as the candidate.
    replay, replay_origins = run_probe("substitution")
    if replay != report["control"] or origins_match(replay_origins, new, boot):
        raise ValueError("Baseline origins accepted as candidate")
    report["baselineAsCandidate"] = "rejected"
    report["loaded"] = {"baseline": observed_digests(observed)}
    if boot == "2":
        changed = work / "no-native.jar"
        report["mutation"] = remove_native(jar, changed)
        for key, reason in (("shadow", "NATIVE_PROFILE_REQUIRED"), ("negative", "NATIVE_MANAGER_REQUIRED")):
            report[key], _ = run_probe(key, changed, report["mutation"], reason)
    if boot == "3":
        report["negative"], _ = run_probe("negative", reject="JCACHE_PROFILE_REQUIRED")
    report["phase"] = "candidate"
    report["upgrade"], observed = run_probe("candidate")
    report["loaded"]["candidate"] = observed_digests(observed)
    if report["control"] != report["upgrade"] or sha(jar) != binary:
        raise ValueError("Consumer or observations changed")
    report["phase"] = "callers"
    report["callers"] = callers.rehearse(config, work, env, baseline, candidate, before, after, execute)
    if final:
        verify_historical(dict(report, phase="passed"), boot, config["spring"], identity, report["candidateHashes"])
    else:
        callers.validate(report["callers"], boot, config["run"], before, after)
    report["phase"] = "passed"
    print(f"Boot {boot}: baseline and candidate passed, consumer SHA-256 {binary}")


if __name__ == "__main__":
    inputs = Path(sys.argv[1])
    evidence = {"phase": "initializing"}
    try:
        with tempfile.TemporaryDirectory(dir=inputs.parent) as tmp:
            rehearse(read(inputs), Path(tmp), evidence)
    finally:
        write(inputs.with_name("report.json"), evidence)
