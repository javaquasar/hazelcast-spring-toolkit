"""Compile only the checked client tree; run the JVM harness in a separate container."""
import hashlib
from contextlib import contextmanager
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import tempfile
import time
from uuid import uuid4
from xml.etree import ElementTree as ET

from evidence import CASES, COMPILER, MEMBER, FLAGS, binding, check, read, require

BUILD = Path(__file__).resolve().parent / "build"
IMAGE = BUILD / "image"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inventory(root):
    result = {}
    for path in root.rglob("*"):
        require(not path.is_symlink(), "Symlink in inventory")
        if not path.is_dir():
            require(path.is_file(), "Unexpected input type")
            result[path.relative_to(root).as_posix()] = digest(path)
    return result


def docker(image, mounts, command, timeout):
    name = "catalog-" + str(uuid4())
    args = ["docker", "run", "--rm", "--name", name, "--network", "none", "--memory=7g", "--cpus=3"]
    if os.name != "nt":
        args += ["--user", f"{os.getuid()}:{os.getgid()}"]
    for source, target, writable in mounts:
        args += ["-v", f"{source}:{target}:" + ("rw" if writable else "ro")]
    # Avoid loading JARs and paging an executable through a Docker Desktop bind mount.
    script = """set -eu
cd "$(mktemp -d)"
cp -R /image .
"""
    if image == COMPILER:
        script += """mkdir bin
cd bin
native-image "$@"
cp -R . /out/
"""
    else:
        script += """cp -R /bin-client /harness .
chmod +x bin-client/catalog-client
exec java "$@"
"""
    try:
        proc = subprocess.run([*args, "--entrypoint", "/bin/sh", image, "-c", script, "catalog", *command],
                              timeout=timeout, text=True,
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    except (subprocess.TimeoutExpired, KeyboardInterrupt) as error:
        if isinstance(error, subprocess.TimeoutExpired) and error.stdout:
            print(error.stdout.decode(errors="replace")[-1200:], flush=True)
        subprocess.run(["docker", "rm", "-f", name], timeout=20, check=False)
        raise
    print(proc.stdout, flush=True)
    proc.check_returncode()
    return proc.stdout


def fresh(path):
    require(not path.is_symlink() and path.stat().st_mtime_ns > (BUILD / "started").stat().st_mtime_ns,
            "Stale catalog evidence")
    return path


@contextmanager
def compiler_directory():
    if os.getenv("CATALOG_KEEP_BUILD") == "1" and not os.getenv("CI"):
        yield Path(tempfile.mkdtemp(prefix="catalog-", dir=BUILD))
    else:
        with tempfile.TemporaryDirectory(dir=BUILD) as temp:
            yield Path(temp)


def unit_count():
    total = 0
    for task in ("test", "generatedTest", "discoveryControl", "indexedControl"):
        cases = []
        for path in (BUILD / "test-results" / task).glob("TEST-*.xml"):
            suite = ET.parse(fresh(path)).getroot()
            for case in suite.findall("testcase"):
                require(not any(case.find(tag) is not None for tag in ("error", "skipped", "failure")),
                        "Incomplete catalog test")
                cases.append((case.attrib["classname"], case.attrib["name"]))
        require(cases and len(cases) == len(set(cases)), "Missing or duplicate unit cases: " + task)
        total += len(cases)
    return total


def main():
    directory = BUILD / "evidence"
    directory.mkdir(exist_ok=True)
    report = directory / "report.json"
    report.unlink(missing_ok=True)
    stage = read(fresh(BUILD / "inventory.json"))
    tests = unit_count()
    require(stage["stage"] == os.getenv("STAGE_DIGEST", stage["stage"]), "Wrong stage")
    require(stage["jdk"] == os.getenv("STAGE_JDK", stage["jdk"]), "JDK differs from staging")
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    require(head == os.getenv("CANDIDATE_SHA", head), "Wrong checkout")
    launches = {k: read(fresh(BUILD / "results" / (k + ".json")))
                for k, (mode, _) in CASES.items() if mode != "native"}
    compilation = str(uuid4())
    slot = os.getenv("BUILD_SLOT", "A")
    require(slot in ("A", "B"), "Invalid compiler slot")
    target = f"catalog-client-{slot}-{compilation}"
    with compiler_directory() as output:
        print("Fresh compiler directory:", output.name, flush=True)
        mounts = [(IMAGE, "/image", False), (output, "/out", True)]
        require(inventory(IMAGE) == stage["inputs"], "Compiler input mismatch")
        start = time.monotonic()
        log = docker(COMPILER, mounts, [*FLAGS, "-cp", "../image:../image/lib/*", "-o", target,
                                        "catalog.CatalogClient"], 900)
        seconds = round(time.monotonic() - start, 3)
        require("GraalVM CE 25.0.2" in log and "target machine: x86-64-v3" in log
                and f"Finished generating '{target}'" in log, "Unexpected compiler output")
        (output / target).rename(output / "catalog-client")
        rss = float(re.search(r"Peak RSS:\s*([0-9.]+)GB", log)[1])
        files = inventory(output)
        binaries = {name: dict(sha256=value, bytes=(output / name).stat().st_size)
                    for name, value in files.items()}
        require("catalog-client" in binaries, "Compiler produced no executable")
        mounts = [(IMAGE, "/image", False), (BUILD / "classes/java/harness", "/harness", False),
                  (output, "/bin-client", False)]
        with tempfile.TemporaryDirectory(dir=BUILD) as exchange:
            results = Path(exchange)
            mounts.append((results, "/out", True))
            for name, (mode, case) in CASES.items():
                if mode != "native":
                    continue
                require(inventory(output) == files, "Executable changed")
                print("Starting", name, flush=True)
                docker(MEMBER, mounts, ["-cp", "harness:image:image/lib/*",
                                        "fixture.CatalogHarness", mode, case, "bin-client/catalog-client",
                                        "/out/" + name + ".json"], 180)
                launches[name] = read(results / (name + ".json"))
                launches[name]["executable"] = files["catalog-client"]
        require(inventory(output) == files and inventory(IMAGE) == stage["inputs"], "Build inputs changed")
    record = dict(stage, candidate=head, workflow=os.getenv("GITHUB_SHA", head),
                  run=os.getenv("GITHUB_RUN_ID", "1"), attempt=os.getenv("GITHUB_RUN_ATTEMPT", "1"),
                  slot=slot, runner=os.getenv("ImageOS", "local"),
                  runner_version=os.getenv("ImageVersion", "local"), compilation=compilation,
                  target=target, compiler_log=hashlib.sha256(log.encode()).hexdigest(),
                  compiler=COMPILER, flags=FLAGS, arch="x86-64-v3", member=MEMBER,
                  seconds=seconds, rss_gb=rss, outputs=binaries, tests=tests, launches=launches)
    record["binding"] = binding(record)
    check(record)
    report.write_text(json.dumps(record, indent=2, allow_nan=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    def interrupt(*_):
        raise KeyboardInterrupt

    signal.signal(signal.SIGTERM, interrupt)
    main()
