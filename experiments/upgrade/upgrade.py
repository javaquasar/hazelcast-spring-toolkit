"""Compile a frozen example once, then swap only verified toolkit runtime JARs."""
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import uuid
from zipfile import ZipFile, ZipInfo

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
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
    classes = work / "classes"
    args = ["--release", "17", "-parameters", "-proc:none", "-encoding", "UTF-8", "-d", classes,
            "-cp", os.pathsep.join(map(str, libraries))]
    args.extend(sorted(path for folder in sources for path in folder.rglob("*.java")))
    execute(config["jdk"], "javac", args, work, env).check_returncode()
    jar = work / "consumer.jar"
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


def verify_historical(report, boot):
    """Revalidate the frozen pair after CI transports the per-line artifact."""
    expected = EXPECTED[boot]
    if (report.get("control") != expected or report.get("upgrade") != expected
            or report.get("baselineAsCandidate") != "rejected"):
        raise ValueError("Incomplete historical runtime evidence")
    graphs = report["classpaths"]
    compare_graphs(graphs["baseline"], graphs["candidate"], report["candidate"])
    for lane in ("baseline", "candidate"):
        observed = report["loaded"][lane]
        if set(observed) != toolkit_modules(boot) or any(
                graphs[lane][f"{GROUP}:{name}"][1] != digest for name, digest in observed.items()):
            raise ValueError("Unexpected historical origins")
    callers.validate(report["callers"], boot, report["run"], graphs["baseline"], graphs["candidate"])


def launch(config, work, env, jar, digest, files, graph, verified, reject="", *, phase=None):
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
    if reject == "JCACHE_PROFILE_REQUIRED":
        args.append("-Dupgrade.omitProfile=true")
    if reject == "NATIVE_PROFILE_REQUIRED":
        args.append("-Dhazelcast.toolkit.spring-cache.mode=native")
    run = uuid.uuid4().hex
    if phase:
        args.extend(["-Dupgrade.phase=" + phase, "-Dupgrade.sequence=" + config["run"],
                     "-Dupgrade.challenge=" + config["challenge"]])
    result = work / (run + ".txt")
    args.extend(["-cp", os.pathsep.join(map(str, ordered)), "upgrade.Launcher",
                 config["boot"], run, result, reject or "normal"])
    execute(config["jdk"], "java", args, work, env).check_returncode()
    rows = result.read_text(encoding="utf-8").splitlines()
    actual = dict(row.split("=", 1) for row in rows)
    if len(actual) != len(rows):
        raise ValueError("Duplicate probe result")
    origins = {k: actual.pop(k) for k in list(actual) if k.startswith("origin.")}
    if not origins_match(origins, verified, config["boot"]):
        raise ValueError("Wrong runtime origins")
    if phase:
        if actual.get("run") != run:
            raise ValueError("Stale JVM result")
        return actual, origins
    require_result(actual, run, {"rejected": reject} if reject else EXPECTED[config["boot"]])
    actual.pop("run")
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
    report.update(revision=git("rev-parse", "HEAD").decode().strip(), stage=digest, run=config["run"],
                  boot=config["spring"], published=pins["version"], candidate=config["version"],
                  profiles=materialize(boot, work), classpaths={"baseline": before, "candidate": after})
    report["phase"] = "compile"
    jar = compile_once(config, work, [baseline[k] for k in sorted(baseline)], env)
    check_resources(jar, report["profiles"])
    binary = report["consumer"] = sha(jar)
    report["phase"] = "baseline"
    report["control"], observed = launch(config, work, env, jar, binary, baseline, before, old)
    report["phase"] = "negative"
    # Replay a successful control in another JVM. Identical observations
    # must not let the second baseline pass as the candidate.
    replay, replay_origins = launch(config, work, env, jar, binary, baseline, before, old)
    if replay != report["control"] or origins_match(replay_origins, new, boot):
        raise ValueError("Baseline origins accepted as candidate")
    report["baselineAsCandidate"] = "rejected"
    report["loaded"] = {"baseline": observed_digests(observed)}
    if boot == "2":
        changed = work / "no-native.jar"
        report["mutation"] = remove_native(jar, changed)
        for key, reason in (("shadow", "NATIVE_PROFILE_REQUIRED"), ("negative", "NATIVE_MANAGER_REQUIRED")):
            report[key], _ = launch(config, work, env, changed, report["mutation"], baseline, before, old, reason)
    if boot == "3":
        report["negative"], _ = launch(config, work, env, jar, binary, baseline, before, old,
                                       "JCACHE_PROFILE_REQUIRED")
    report["phase"] = "candidate"
    report["upgrade"], observed = launch(config, work, env, jar, binary, candidate, after, new)
    report["loaded"]["candidate"] = observed_digests(observed)
    if report["control"] != report["upgrade"] or sha(jar) != binary:
        raise ValueError("Consumer or observations changed")
    report["phase"] = "callers"
    report["callers"] = callers.rehearse(config, work, env, baseline, candidate, before, after, execute)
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
