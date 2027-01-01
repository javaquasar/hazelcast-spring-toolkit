"""Verify a trusted release bundle against Central and run the pinned consumers."""

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from xml.etree import ElementTree

from central_bundle import modules_for, validate_bundle
from junit_contract import check_suite


SCRIPTS = Path(__file__).resolve().parent
CENTRAL = "https://repo.maven.apache.org/maven2/"
GROUP_PATH = "io/github/javaquasar"
RELEASE = re.compile(
    r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)"
    r"(?:-[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?"
)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def write_json(path, data):
    path.write_text(json.dumps(data, sort_keys=True, indent=2) + "\n", encoding="utf-8")


def required_digest(env, name, length=64):
    value = env.get(name, "")
    if not re.fullmatch(rf"[0-9a-f]{{{length}}}", value):
        raise ValueError(f"{name} must be a full lowercase hexadecimal digest")
    return value


def clean_environment(env):
    # Do not let Gradle, Git or Node inherit a caller's injected options or secrets.
    allowed = {"PATH", "SYSTEMROOT", "WINDIR", "LANG", "LC_ALL", "TEMP", "TMP", "TMPDIR", "CI"}
    return {key: value for key, value in env.items() if key.upper() in allowed}


def check_candidate(candidate, revision, env):
    def git(*args):
        return subprocess.run(["git", "--no-optional-locks", *args], cwd=candidate, env=env,
                              check=True, capture_output=True, text=True, timeout=30).stdout.strip()

    if Path(git("rev-parse", "--show-toplevel")).resolve() != candidate:
        raise ValueError("Candidate directory must be the checkout root")
    if git("rev-parse", "HEAD") != revision:
        raise ValueError("Wrong candidate revision")
    if git("status", "--porcelain=v1", "--untracked-files=all", "--ignored=matching"):
        raise ValueError("Use a clean dedicated candidate checkout, including no ignored files")
    if not (candidate / "gradlew").is_file():
        raise ValueError("Missing candidate Gradle wrapper")


def check_java(env, child_env):
    if not env.get("JAVA_HOME"):
        raise ValueError("Set JAVA_HOME to a Java 17 JDK")
    home = Path(env["JAVA_HOME"]).resolve()
    suffix = ".exe" if os.name == "nt" else ""
    # The wrapper and the example toolchains must both use Java 17.
    if not all((home / "bin" / (command + suffix)).is_file() for command in ("java", "javac")):
        raise ValueError("JAVA_HOME must point to a Java 17 JDK")
    result = subprocess.run([str(home / "bin" / ("java" + suffix)), "-version"],
                            env=child_env, capture_output=True, check=True, text=True, timeout=30)
    if not re.search(r'(?m)^(?:openjdk|java) version "17(?:[.+"-])', result.stderr):
        raise ValueError("Expected Java 17 at JAVA_HOME")
    return str(home)


def signed_inventory(archive, version, expected_digest):
    data = archive.read_bytes()
    if sha256(data) != expected_digest:
        raise ValueError("Unexpected signed bundle digest")
    files = validate_bundle(io.BytesIO(data), version)
    inventory = {}
    for suffix in modules_for(version):
        artifact = f"hazelcast-toolkit-{suffix}"
        for extension in ("pom", "jar"):
            path = f"{GROUP_PATH}/{artifact}/{version}/{artifact}-{version}.{extension}"
            inventory[path] = dict(sha256=sha256(files[path]), size=len(files[path]))
    return inventory


def check_central(version, inventory, env):
    # check-central owns the request policy; it emits JSON only on complete success.
    try:
        run = subprocess.run(["node", str(SCRIPTS / "check-central.mjs"), version, "--verify-bytes"],
                             input=json.dumps(inventory), stdout=subprocess.PIPE, text=True,
                             env=env, check=True, timeout=420)
    except subprocess.CalledProcessError as error:
        raise ValueError(error.stderr or "Central byte verification failed; see request diagnostics") from error
    expected = dict(repository=CENTRAL, version=version, files=inventory)
    if json.loads(run.stdout) != expected:
        raise ValueError("Incomplete Central byte proof")
    return expected


def run_gradle(candidate, work, central, boots, java_home, env):
    write_json(work / "central-input.json", central)
    home = work / "gradle-home"
    home.mkdir()
    user_home = work / "home"
    user_home.mkdir()
    args = ["bash", "./gradlew", *(f":example-spring-boot{boot}:test" for boot in boots),
            "-PusePublishedToolkit=true", f"-PtoolkitReleaseVersion={central['version']}",
            "-Porg.gradle.java.installations.auto-detect=false",
            "-Porg.gradle.java.installations.auto-download=false",
            f"-Porg.gradle.java.installations.paths={java_home}",
            "--init-script", str(SCRIPTS / "published-consumer.init.gradle"),
            "--project-cache-dir", str(work / "project-cache"),
            "--no-daemon", "--no-parallel", "--no-build-cache", "--no-configuration-cache", "--rerun-tasks",
            "--refresh-dependencies", "--console=plain"]
    subprocess.run(args, cwd=candidate, check=True, timeout=1800,
                   env=dict(env, JAVA_HOME=java_home, HOME=str(user_home),
                            GRADLE_USER_HOME=str(home), PUBLISHED_PROOF_DIR=str(work)))


def check_origin(path, boot, task, version, inventory):
    scopes = ({"compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath"}
              if task == "test" else {task + "CompileClasspath", task + "RuntimeClasspath"})
    origin = json.loads(path.read_bytes())
    if (not isinstance(origin, dict) or
            (origin.get("boot"), origin.get("task"), origin.get("version")) != (boot, task, version) or
            not isinstance(origin.get("classpaths"), dict) or origin["classpaths"].keys() != scopes):
        raise ValueError(f"Invalid origin proof for Boot {boot} {task}")
    starter = f"hazelcast-toolkit-spring-boot{boot}"
    required = f"{GROUP_PATH}/{starter}/{version}/{starter}-{version}.jar"
    for scope, jars in origin["classpaths"].items():
        seen = set()
        if not isinstance(jars, list):
            raise ValueError(f"Invalid origin proof for Boot {boot} {scope}")
        for entry in jars:
            if not isinstance(entry, dict) or not isinstance(entry.get("path"), str):
                raise ValueError(f"Invalid origin artifact for Boot {boot} {scope}")
            name = entry["path"]
            if (not name.endswith(".jar") or name not in inventory or name in seen or
                    entry.get("repository") != CENTRAL or entry.get("sha256") != inventory[name]["sha256"]):
                raise ValueError(f"Unexpected Central origin for Boot {boot} {scope}: {name}")
            seen.add(name)
        if required not in seen:
            raise ValueError(f"Missing Central starter origin for Boot {boot} {scope}")


def prove_examples(work, output, boots, version, inventory, since):
    def require_fresh(path, label):
        if not path.is_file() or path.is_symlink() or not path.resolve().is_relative_to(work):
            raise ValueError(f"Missing or invalid {label}: {path.relative_to(work)}")
        if path.stat().st_mtime_ns < since:
            raise ValueError(f"Stale {label}: {path.relative_to(work)}")

    counts = {}
    evidence = []
    for boot in boots:
        junit = work / "junit" / boot
        origin = work / "origin" / boot
        tasks = {"test"} | {p.stem for p in origin.glob("*.json")}
        if junit.is_dir():
            tasks.update(p.name for p in junit.iterdir())
        counts[boot] = {}
        for task in sorted(tasks):
            if task not in ("test", "minimalTest"):
                raise ValueError(f"Unexpected consumer test task: Boot {boot} {task}")
            reports = sorted((junit / task).glob("TEST-*.xml"))
            if not reports:
                raise ValueError(f"Missing JUnit reports: Boot {boot} {task}")
            count = 0
            for xml in reports:
                require_fresh(xml, "JUnit report")
                count += check_suite(xml.parent, xml.stem.removeprefix("TEST-"), [])
            proof = origin / f"{task}.json"
            require_fresh(proof, "Gradle origin proof")
            check_origin(proof, boot, task, version, inventory)
            counts[boot][task] = count
            evidence.extend([proof, *reports])
    for source in evidence:
        target = output / source.relative_to(work)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, target)
    return counts


def verify(version, candidate, archive, output, env):
    prerelease = version.partition("+")[0].partition("-")[2].split(".")
    if (not RELEASE.fullmatch(version) or "snapshot" in version.lower() or
            any(part.isdecimal() and len(part) > 1 and part.startswith("0") for part in prerelease)):
        raise ValueError("Expected a release version")
    revision = required_digest(env, "EXPECTED_SHA", 40)
    bundle_digest = required_digest(env, "BUNDLE_SHA256")
    receipt_digest = required_digest(env, "RECEIPT_SHA256")
    candidate, archive, output = candidate.resolve(), archive.resolve(), output.resolve()
    if output.is_relative_to(candidate) or output.exists():
        raise ValueError("Use a new output directory outside the candidate checkout")
    child_env = clean_environment(env)
    check_candidate(candidate, revision, child_env)
    java_home = check_java(env, child_env)
    inventory = signed_inventory(archive, version, bundle_digest)
    output.mkdir(parents=True)
    central = check_central(version, inventory, child_env)
    write_json(output / "central.json", central)
    boots = ("2", "3") if version == "0.12.3" else ("2", "3", "4")
    try:
        with tempfile.TemporaryDirectory(prefix="published-", dir=output.parent) as temp:
            work = Path(temp)
            start = work / "start"
            start.touch()
            run_gradle(candidate, work, central, boots, java_home, child_env)
            check_candidate(candidate, revision, child_env)
            examples = prove_examples(work, output, boots, version, inventory, start.stat().st_mtime_ns)
        evidence = {path.relative_to(output).as_posix(): sha256(path.read_bytes())
                    for path in output.rglob("*") if path.is_file()}
        pending = output / "report.tmp"
        write_json(pending, dict(status="complete", version=version,
                   candidateRevision=revision, bundleSha256=bundle_digest, receiptSha256=receipt_digest,
                   centralPaths=len(inventory), examples=examples, evidence=evidence))
        pending.replace(output / "report.json")
    except (ValueError, OSError, subprocess.SubprocessError, ElementTree.ParseError) as error:
        raise ValueError(f"Published on Maven Central; announcement blocked: {error}") from error


def main():
    parser = argparse.ArgumentParser(description=__doc__, epilog=(
        "Requires Node.js 20+, a clean separate candidate checkout, JAVA_HOME (JDK 17), "
        "EXPECTED_SHA, BUNDLE_SHA256 and RECEIPT_SHA256 from authenticated release evidence. "
        "Use an unused output directory for each attempt."))
    parser.add_argument("version")
    parser.add_argument("candidate", type=Path)
    parser.add_argument("signed_zip", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    try:
        verify(args.version, args.candidate, args.signed_zip, args.output, os.environ)
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        raise SystemExit(str(error)) from None
    print(f"Verified published {args.version}: {args.output / 'report.json'}")


if __name__ == "__main__":
    main()
