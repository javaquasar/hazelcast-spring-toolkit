"""Launch the same logging fixture outside Gradle on verified consumer classpaths."""
import os
from pathlib import Path
import sys
import tempfile
import uuid

from upgrade import ROOT, GROUP, execute, git, read, sha, write
from api_inputs import candidate_inputs

API = "org.slf4j:slf4j-api"
BOOT = "org.springframework.boot:spring-boot"
RUNTIME = GROUP + ":hazelcast-toolkit-runtime"
CLASSIC = "ch.qos.logback:logback-classic"
CORE = "ch.qos.logback:logback-core"
STACK = {"2": ("2.7.18", "1.7.36", "1.2.12"), "3": ("3.5.7", "2.0.17", "1.5.20"),
         "4": ("4.0.0", "2.0.17", "1.5.21")}
PROBE = ROOT / "gradle/logging-probe/java/logging/LoggingProbe.java"


def environment():
    return {k: v for k, v in os.environ.items() if k.upper() in {
        "SYSTEMROOT", "WINDIR", "PATH", "JAVA_HOME", "USERPROFILE", "HOME", "TEMP", "TMP", "LANG"}}


def graph(items, verified, version):
    files, inventory = {}, {}
    for item in items:
        group, name, revision = item["gav"].split(":")
        module = f"{group}:{name}"
        path = Path(item["file"]).resolve(strict=True)
        if module in files or path in files.values() or path.suffix != ".jar":
            raise ValueError(f"Duplicate or invalid logging input: {module}")
        digest = sha(path)
        if group == GROUP:
            if revision != version or digest != sha(verified[name]["jar"]):
                raise ValueError(f"Incorrect toolkit artifact: {module}")
            path = verified[name]["jar"].resolve(strict=True)
        files[module] = path
        inventory[module] = [revision, digest]
    return files, inventory


def compile_probe(config, work, files):
    classes = work / "probe"
    args = ["--release", "17", "-proc:none", "-encoding", "UTF-8", "-d", classes,
            "-cp", os.pathsep.join(map(str, files.values())), PROBE]
    execute(config["jdk"], "javac", args, work, environment()).check_returncode()
    return classes


def check_output(output, nonce, mode):
    factory = "org.slf4j.helpers.NOPLoggerFactory" if mode == "nop" else "ch.qos.logback.classic.LoggerContext"
    count = int(mode == "normal")
    results = [line for line in output.splitlines() if line.startswith("LOGGING_OK ")]
    if results != [f"LOGGING_OK {nonce} {mode} {factory} {count}"]:
        raise ValueError("Missing, stale, duplicate or incorrect logging result")
    if output.count("APP_MARKER_" + nonce) != int(mode != "nop"):
        raise ValueError("Unexpected console marker count")
    return {"factory": factory, "events": count}


def run_probe(config, work, classes, files, inventory, mode="normal", directories=()):
    nonce = uuid.uuid4().hex
    origins = {k: inventory[k] for k in (BOOT, API, CLASSIC, CORE, RUNTIME)}
    args = [f"-Dorigin.{k.split(':')[1]}={files[k]}" for k in origins]
    args.extend(["-cp", os.pathsep.join(map(str, [classes, *directories, *files.values()])),
                 "logging.LoggingProbe", config["boot"], nonce, "normal" if mode == "suppressed" else mode])
    proc = execute(config["jdk"], "java", args, work, environment(), capture_output=True,
                   text=True, encoding="utf-8", errors="replace")
    if mode == "suppressed":
        if proc.returncode != 1 or "AssertionError: Expected 1 toolkit INFO events for logging.probe." + nonce not in proc.stderr:
            raise ValueError("Test-only logging suppression escaped the delivery check")
        return "rejected"
    if proc.returncode:
        # Keep child logs out of the archived evidence.
        print((proc.stdout + proc.stderr)[-1800:], file=sys.stderr)
        proc.check_returncode()
    result = check_output(proc.stdout, nonce, mode)
    result["origins"] = origins
    return result


def verify(config, work, report):
    boot = config["boot"]
    spring, api, logback = STACK[boot]
    ids = read(ROOT / "gradle/api-baseline.json")["artifacts"]
    stage, digest = candidate_inputs(Path(config["repo"]), config["version"], set(ids), config["expectedDigest"],
                                     config.get("inputKind", "snapshot"))
    revision = git("rev-parse", "HEAD").decode().strip()
    if os.getenv("EXPECTED_SHA", revision) != revision:
        raise ValueError("Unexpected checkout")
    report.update(stage=digest, boot=boot, revision=revision, version=config["version"], run=config["run"],
                  hazelcast=config["hazelcast"], results={})
    classes = None
    for lane in ("runtimeClasspath", "testRuntimeClasspath", "compileClasspath", "testCompileClasspath"):
        report["phase"] = lane
        files, inventory = graph(config["graphs"][lane], stage, config["version"])
        expected = {API: api, BOOT: spring, "com.hazelcast:hazelcast": config["hazelcast"]}
        if "runtime" in lane.lower():
            expected.update({CLASSIC: logback, CORE: logback})
            if classes is None:
                classes = compile_probe(config, work, files)
            directories = config["directories"][lane]
            if not directories or any(not Path(p).is_dir() for p in directories):
                raise ValueError(f"Missing example outputs: {lane}")
            report["results"][lane] = run_probe(config, work, classes, files, inventory, directories=directories)
            if lane == "runtimeClasspath":
                report["empty"] = run_probe(config, work, classes, files, inventory, "empty", directories)
            elif boot == "2" and config["hazelcast"] == "5.7.0":
                # Shadow only the disposable test runtime, never the application's configuration.
                suppressed = work / "test-resources"
                suppressed.mkdir()
                (suppressed / "application.properties").write_text(
                    "logging.level.io.github.javaquasar.hazelcast.toolkit=OFF\n", encoding="utf-8")
                report["suppression"] = run_probe(config, work, classes, files, inventory,
                                                   "suppressed", [suppressed, *directories])
        for module, version in expected.items():
            if inventory[module][0] != version:
                raise ValueError(f"{lane}: {module} expected {version}, got {inventory[module][0]}")
    report["phase"] = "passed"
    print(f"Boot {boot}: SLF4J {api}, Logback {logback}, main/test delivered, empty control silent")


if __name__ == "__main__":
    inputs = Path(sys.argv[1])
    evidence = {"phase": "inputs"}
    try:
        with tempfile.TemporaryDirectory(dir=inputs.parent) as tmp:
            verify(read(inputs), Path(tmp), evidence)
    finally:
        write(inputs.with_name("report.json"), evidence)
