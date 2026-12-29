"""Build isolated Maven applications against the exact Gradle compatibility stage."""
import argparse
from dataclasses import dataclass
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import uuid

from graph import selected_coordinates, unique_pairs, verify_graph, verify_stage

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "upgrade"))
from logging_checks import PROBE, ROOT, STACK, check_output, environment
from upgrade import execute, git, sha

NO_CORE = ("no-core-default", "no-core-false", "no-core-true", "adapter-default")
IMAP = ("imap-free", "imap-api")
PAIRED = ("pair-free", "pair-api", "pair-adapter")
SELECTION = ("legacy-plain", "legacy-named", "legacy-primary", "pair-invalid")
PAIR_FIELDS = ("ordersBefore", "ordersAfter", "catalogBefore", "catalogAfter",
               "ordersEvents", "catalogEvents", "outages", "afterDetach", "afterClose")
L2_NO_CORE = ("l2-off", "l2-default", "l2-false", "l2-true", "l2-excluded", "l2-backoff")
L2_MODES = (*L2_NO_CORE, "l2-with-core")
NO_CACHE = ("nocache-default", "nocache-native", "nocache-backoff", "nocache-excluded",
            "nocache-annotation-excluded", "nocache-diagnostics", "nocache-live", "nocache-missing-spring")
NO_CACHE_CORE = ("nocache-core-default", "nocache-core-native")
L2_FREE_CASES = ("off", "minimal", "extended", "excluded", "annotation-excluded", "backoff")
L2_FREE = tuple("l2free-" + case for case in L2_FREE_CASES)
L2_FREE_CORE = tuple("l2free-core-" + case for case in L2_FREE_CASES)
STARTUP_MODES = ("startup", *NO_CORE, *L2_MODES, *NO_CACHE, *NO_CACHE_CORE, *L2_FREE, *L2_FREE_CORE, *IMAP)
FIRST_START = "first-start"
FIRST_START_OK = "FIRST_START_OK"


@dataclass(frozen=True)
class Variant:
    modes: tuple[str, ...]
    with_core: bool
    l2: bool = False
    jcache: bool = True
    transitive_api: bool = False
    adapter: bool = False
    minimal: bool = False


VARIANTS = {
    "no-core": Variant(NO_CORE, with_core=False),
    "with-core": Variant(("startup", "disabled", "normal", "empty", "suppressed", "imap-api"), with_core=True),
    "l2-with-core": Variant(("l2-with-core",), with_core=True, l2=True),
    "l2-no-core": Variant(L2_NO_CORE, with_core=False, l2=True),
    "nocache-with-core": Variant((*NO_CACHE_CORE, "imap-free"), with_core=True, jcache=False),
    "nocache-no-core": Variant(NO_CACHE, with_core=False, jcache=False),
    "l2free-with-core": Variant(L2_FREE_CORE, with_core=True, l2=True, jcache=False),
    "l2free-no-core": Variant(L2_FREE, with_core=False, l2=True, jcache=False),
}


def variants_for(boot, *, minimal_only=False):
    minimal = Variant((FIRST_START,), with_core=False, minimal=True)
    if minimal_only:
        return {"minimal": minimal}
    variants = dict(VARIANTS)
    if boot == "3":
        variants.update({
            "with-core": Variant((*VARIANTS["with-core"].modes, *SELECTION, "pair-api"), with_core=True),
            "nocache-with-core": Variant((*VARIANTS["nocache-with-core"].modes, *SELECTION, "pair-free"),
                                         with_core=True, jcache=False),
            "transitive-api": Variant(("adapter-default",), with_core=False, transitive_api=True),
            "paired-adapter": Variant(("pair-adapter",), with_core=True, adapter=True),
        })
    variants["minimal"] = minimal
    return variants


def first_start_proof(boot, run):
    return {"marker": FIRST_START_OK, "boot": boot, "run": run}


def valid_pair(mode, proof):
    return (isinstance(proof, dict) and proof.keys() == set(PAIR_FIELDS)
            and all(type(n) is int and n >= 0 for n in proof.values())
            and proof["ordersAfter"] - proof["ordersBefore"] == 3
            and proof["catalogAfter"] - proof["catalogBefore"] == 7
            and proof["ordersEvents"] == proof["catalogEvents"] == 1
            and proof["outages"] == (2 if mode == "pair-free" else 0)
            and proof["afterDetach"] == 8 and proof["afterClose"] == 0)


def valid_hits(proof):
    if not isinstance(proof, dict) or proof.keys() != {"before", "after", "counterBefore", "counterAfter"}:
        return False
    before, after = proof["before"], proof["after"]
    return (type(before) is int and type(after) is int and 0 <= before < after
            and type(proof["counterBefore"]) is float and proof["counterBefore"] == before
            and type(proof["counterAfter"]) is float and proof["counterAfter"] == after)


def read_report(raw, verified):
    saved = json.loads(raw, object_pairs_hook=unique_pairs)
    if saved != verified:
        raise ValueError("Saved Maven evidence differs from the verified run")
    return saved


def check_reports(reports, profiles, identity, *, minimal_only=False):
    if sorted(r["profile"] for r in reports) != sorted(profiles):
        raise ValueError("Missing or duplicate Maven profiles")
    for report in reports:
        if report.get("status") != "passed" or any(report.get(k) != v for k, v in identity.items()):
            raise ValueError("Failed or stale Maven evidence")
        variants = report.get("variants", {})
        expected = variants_for(report["profile"][-1], minimal_only=minimal_only)
        if variants.keys() != expected.keys():
            raise ValueError("Missing or unexpected Maven variant")
        for name, variant in expected.items():
            modes = variant.modes
            lane = variants[name]
            results = lane.get("results", {})
            if (lane.get("run") != identity["run"] or lane.get("profile") != report["profile"]
                    or lane.get("variant") != name or lane.get("phase") != "complete"
                    or not lane.get("artifacts") or set(results) != set(modes)):
                raise ValueError(f"Incomplete or stale Maven variant: {name}")
            for mode in modes:
                if mode == FIRST_START:
                    valid = results[mode] == first_start_proof(report["profile"][-1], identity["run"])
                elif mode in PAIRED:
                    valid = valid_pair(mode, results[mode])
                elif mode in IMAP:
                    valid = valid_hits(results[mode])
                elif mode in ("normal", "empty"):
                    valid = results[mode].get("events") == int(mode == "normal")
                else:
                    valid = results[mode] == ("rejected" if mode in ("disabled", "suppressed") else "passed")
                if not valid:
                    raise ValueError(f"Failed Maven variant: {name} / {mode}")


def check_child(proc, boot, nonce, mode):
    output = proc.stdout + proc.stderr
    if re.search(r"SLF4J.*(?:ignoring|ignored|multiple|no SLF4J providers)", output, re.I):
        raise ValueError("Unexpected SLF4J binding warning")
    if mode in ("suppressed", "disabled"):
        if mode == "disabled":
            markers = [s for s in proc.stderr.splitlines() if s.startswith("MISSING_TOOLKIT_BEAN")]
            rejected = markers == [f"MISSING_TOOLKIT_BEAN {boot} {nonce}"] and "STARTER_OK " not in output
        else:
            reason = (f"AssertionError: Expected 1 toolkit INFO events for logging.probe.{nonce}, "
                      "got 0 matching and 0 captured")
            rejected = (proc.stdout.count("APP_MARKER_" + nonce) == 1
                        and sum(s.endswith(reason) for s in proc.stderr.splitlines()) == 1
                        and "LOGGING_OK " not in output)
        if proc.returncode != 1 or not rejected:
            raise ValueError(f"{mode} control did not fail as expected")
        return "rejected"
    proc.check_returncode()
    if mode == FIRST_START:
        markers = [line for line in proc.stdout.splitlines() if line.startswith("FIRST_START_")]
        if (markers != [FIRST_START_OK, f"FIRST_START_ORIGINS_OK {boot} {nonce}"]
                or any(line.startswith("FIRST_START_") for line in proc.stderr.splitlines())):
            raise ValueError("Missing, duplicate or stale first-start proof")
        return first_start_proof(boot, nonce)
    if mode in PAIRED or mode in SELECTION:
        lines = [line for line in proc.stdout.splitlines() if line.startswith("PAIR_OK ")]
        prefix = f"PAIR_OK 3 {nonce} {mode}"
        if boot != "3" or len(lines) != 1 or lines[0].split()[:4] != prefix.split():
            raise ValueError("Missing, duplicate or stale paired proof")
        if mode in SELECTION:
            if lines != [prefix]:
                raise ValueError("Invalid selection control")
            return "passed"
        proof = dict(zip(PAIR_FIELDS, map(int, lines[0].split()[4:]), strict=True))
        if not valid_pair(mode, proof):
            raise ValueError("Invalid paired isolation proof")
        return proof
    if mode in STARTUP_MODES:
        results = [s for s in proc.stdout.splitlines() if s.startswith("STARTER_OK ")]
        suffix = "" if mode == "startup" else " " + mode
        if results != [f"STARTER_OK {boot} {nonce}{suffix}"]:
            raise ValueError("Missing or stale startup proof")
        if mode in IMAP:
            lines = [line for line in proc.stdout.splitlines() if line.startswith("IMAP_OK ")]
            prefix = f"IMAP_OK {boot} {nonce} {mode} orders imap FUNCTION_COUNTER "
            if len(lines) != 1 or not lines[0].startswith(prefix):
                raise ValueError("Missing, duplicate or stale IMap proof")
            before, after, first, last = lines[0][len(prefix):].split()
            proof = dict(before=int(before), after=int(after), counterBefore=float(first), counterAfter=float(last))
            if not valid_hits(proof):
                raise ValueError("IMap hits do not match live statistics")
            return proof
        return "passed"
    return check_output(proc.stdout, nonce, mode)


def maven(work, args, env):
    launcher = shutil.which("mvn.cmd" if os.name == "nt" else "mvn")
    if not launcher:
        raise ValueError("Maven 3.9.11 not found on PATH")
    command = [launcher, *args]
    env = dict(env, MAVEN_SKIP_RC="1", MAVEN_BASEDIR=str(work))
    proc = subprocess.run(command, cwd=work, env=env, capture_output=True, timeout=600,
                          text=True, encoding="utf-8", errors="replace")
    if proc.returncode:
        print((proc.stdout + proc.stderr)[-2400:], file=sys.stderr)
        raise ValueError(f"Maven failed ({proc.returncode})")
    return proc.stdout


def copy_minimal_sources(work):
    for path in ("java/firststart/FirstStart.java", "resources/application.yml"):
        source = work / "src/main" / path
        source.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(ROOT / "experiments/first-start/src/main" / path, source)
    launcher = work / "src/main/java/mavenfirststart/Launcher.java"
    launcher.parent.mkdir()
    shutil.copyfile(HERE / "minimal/Launcher.java", launcher)


def copy_rich_sources(work, boot, variant):
    shutil.copytree(HERE / "src", work / "src")
    if boot == "3" and variant.with_core and not variant.l2:
        sources = ["PairProbe", "SelectionProbe"]
        if variant.jcache:
            sources.append("PairManagers")
        if variant.adapter:
            sources.append("PairCache")
        for name in sources:
            shutil.copyfile(HERE / f"paired/{name}.java", work / f"src/main/java/smoke/{name}.java")
    for name in ("ExcludedApplication", "ExcludedL2Application"):
        template = (HERE / f"{name}.java.in").read_text(encoding="utf-8")
        (work / f"src/main/java/smoke/{name}.java").write_text(
            template.replace("@BOOT@", boot), encoding="utf-8")
    source = work / "src/main/java/logging"
    source.mkdir()
    shutil.copyfile(PROBE, source / PROBE.name)


def build(work, cache, repo, version, boot, properties, env, variant):
    tools = maven(work, ["-version"], env)
    if "Apache Maven 3.9.11 " not in tools or "Java version: 17." not in tools:
        raise ValueError("Expected Maven 3.9.11 running on JDK 17")
    settings = work / "settings.xml"
    settings.write_text("<settings/>", encoding="utf-8")
    shutil.copyfile(HERE / "pom.xml", work / "pom.xml")
    profiles = ["boot" + boot]
    options = []
    if variant.minimal:
        copy_minimal_sources(work)
        options = ["--ignore-transitive-repositories", "-Dminimal"]
    else:
        copy_rich_sources(work, boot, variant)
        if variant.with_core:
            profiles.append("with-micrometer")
        if variant.l2:
            profiles.append("l2-boot" + boot)
        if not variant.transitive_api:
            profiles.append("with-jcache" if variant.jcache else "without-jcache")
        if variant.adapter:
            profiles.append("with-spring-cache")
    spring = properties[f"springBoot{boot}Version"]
    if spring != STACK[boot][0] or properties["hazelcastVersion"] != "5.7.0":
        raise ValueError("Review Maven compatibility expectations for this stack")
    maven(work, [
        "-B", "-ntp", "-s", "settings.xml", "-gs", "settings.xml",
        "-Dmaven.repo.local=" + str(cache), "-Dstage=" + repo.as_uri(),
        "-Dtoolkit.version=" + version, "-Dboot.version=" + spring,
        "-Dhz.version=" + properties["hazelcastVersion"],
        "-P" + ",".join(profiles), *options,
        "process-classes",
    ], env)


def probe(work, boot, origins, runtime, env, mode, *, run=None):
    nonce = run if mode == FIRST_START else uuid.uuid4().hex
    starter = mode == "disabled" or mode in STARTUP_MODES
    main = "smoke.StarterProbe" if starter else "logging.LoggingProbe"
    if mode in PAIRED or mode in SELECTION:
        main = "smoke.PairProbe" if mode in PAIRED else "smoke.SelectionProbe"
    if mode == "nocache-missing-spring":
        # A negative runtime control only; the two no-JCache builds never compile against JCache.
        runtime = [p for p in runtime if p != origins["hazelcast-spring"]]
        origins = {k: v for k, v in origins.items() if k != "hazelcast-spring"}
    args = [f"-Dorigin.{name}={path}" for name, path in origins.items()]
    classes = work / "target/classes"
    main_args = [boot, nonce, {"suppressed": "normal", "startup": "normal"}.get(mode, mode)]
    if mode == FIRST_START:
        if (classes / "application.yml").read_bytes() != (work / "src/main/resources/application.yml").read_bytes():
            raise ValueError("Maven first-start application.yml changed during build")
        main = "mavenfirststart.Launcher"
        main_args = [boot, STACK[boot][0], nonce]
        args.extend([f"-Dorigin.consumer={classes}", f"-Duser.home={work}",
                     "-Dspring.config.location=classpath:/application.yml"])
    if mode in IMAP:
        args.extend(["-Dhazelcast.toolkit.metrics.enabled=true", "-Dhazelcast.toolkit.metrics.near-cache-include[0]=orders"])
    if mode in (*IMAP, "nocache-native", "nocache-core-native", "nocache-backoff", "nocache-live", "nocache-missing-spring"):
        args.append("-Dhazelcast.toolkit.spring-cache.mode=native")
    if mode == "nocache-diagnostics":
        args.append("-Dhazelcast.toolkit.metrics.diagnostic-endpoint.enabled=true")
    if mode == "suppressed":
        args.append("-Dlogging.level.io.github.javaquasar.hazelcast.toolkit=OFF")
    if mode in L2_MODES or mode in L2_FREE or mode in L2_FREE_CORE:
        args.append("-Dhazelcast.toolkit.hibernate.l2.enabled=" + str(not mode.endswith("-off")).lower())
        if mode.endswith("-extended"):
            args.append("-Dhazelcast.toolkit.hibernate.l2.extended-config=true")
    if mode in ("no-core-true", "no-core-false", "l2-false", "l2-true", "l2-with-core"):
        args.append("-Dhazelcast.toolkit.metrics.enabled=" + str(mode.endswith("-true")).lower())
    args.extend(["-cp", os.pathsep.join(map(str, [classes, *runtime])), main, *main_args])
    proc = execute(env["JAVA_HOME"], "java", args, work, env, capture_output=True,
                   text=True, encoding="utf-8", errors="replace")
    try:
        return check_child(proc, boot, nonce, mode)
    except (ValueError, subprocess.CalledProcessError):
        print((proc.stdout + proc.stderr)[-2000:], file=sys.stderr)
        raise


def verify_variant(work, cache, repo, inventory, version, boot, properties, report):
    env = environment()
    if "JAVA_HOME" not in env:
        javac = shutil.which("javac")
        if not javac:
            raise ValueError("Expected JAVA_HOME or javac on PATH")
        env["JAVA_HOME"] = str(Path(javac).resolve().parent.parent)
    variant = variants_for(boot)[report["variant"]]
    build(work, cache, repo, version, boot, properties, env, variant)
    target = work / "target"
    tree = json.loads((target / "tree.json").read_text(encoding="utf-8"), object_pairs_hook=unique_pairs)
    report["phase"] = "graph"
    report["selected"] = selected_coordinates(tree)

    def classpath(scope):
        data = (target / f"{scope}.txt").read_text(encoding="utf-8").strip()
        return [Path(p) for p in data.split(os.pathsep)]

    runtime = classpath("runtime")
    origins, artifacts = verify_graph(repo, inventory, cache, version, boot,
                                      tree, classpath("compile"), runtime, with_core=variant.with_core,
                                      l2=variant.l2, jcache=variant.jcache, transitive_api=variant.transitive_api,
                                      adapter=variant.adapter, minimal=variant.minimal)
    del report["selected"]
    report.update(artifacts=artifacts, results={}, java=17, maven="3.9.11")
    failed = []
    for mode in variant.modes:
        report["phase"] = mode
        try:
            report["results"][mode] = probe(work, boot, origins, runtime, env, mode, run=report.get("run"))
            if variant.minimal and any(sha(path) != row["sha256"] for path, row in zip(runtime, artifacts, strict=True)):
                raise ValueError("Maven first-start runtime JAR changed during launch")
        except (ValueError, subprocess.CalledProcessError) as error:
            report["results"][mode] = "failed"
            print(f"Boot {boot} / {mode}: {error}", file=sys.stderr)
            failed.append(mode)
    if failed:
        report["phase"] = failed[0]
        raise ValueError(f"Failed probes: {failed}")
    report["phase"] = "complete"


def verify_profile(root, repo, inventory, version, boot, properties, report, *, minimal_only=False):
    # Rich variants share a private cache; the minimal build resolves into its own empty cache.
    report["variants"] = {}
    failures = []
    for name, variant in variants_for(boot, minimal_only=minimal_only).items():
        work = root / name
        work.mkdir()
        start = time.monotonic()
        lane = dict(run=report["run"], profile=report["profile"], variant=name, phase="build")
        report["variants"][name] = lane
        try:
            cache = work / "cache" if variant.minimal else root / "cache"
            verify_variant(work, cache, repo, inventory, version, boot, properties, lane)
        except ValueError as error:
            if lane["phase"] not in variant.modes:
                raise
            failures.append(f"{name}: {error}")
        finally:
            lane["seconds"] = round(time.monotonic() - start, 2)
    if failures:
        raise ValueError("; ".join(failures))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, required=True)
    parser.add_argument("--manifest", type=Path, required=True)
    for key in ("version", "revision", "digest"):
        parser.add_argument("--" + key, required=True)
    profiles = ["boot2", "boot3", "boot4"]
    parser.add_argument("--profiles", choices=profiles, nargs="+", default=profiles)
    parser.add_argument("--minimal-only", action="store_true", help="Run only the standalone first-start example")
    args = parser.parse_args()
    if len(set(args.profiles)) != len(args.profiles):
        parser.error("Duplicate profiles")
    if git("rev-parse", "HEAD").decode().strip() != args.revision:
        parser.error("Unexpected checkout")
    repo = args.repo.resolve(strict=True)
    properties = dict(line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines()
                      if "=" in line and not line.startswith("#"))
    if args.version != properties["version"].removesuffix("-SNAPSHOT") + "-SNAPSHOT":
        parser.error("Unexpected staged version")
    identity = dict(run=uuid.uuid4().hex, revision=args.revision, version=args.version, digest=args.digest)
    inventory = verify_stage(repo, args.manifest, args.digest, args.version)
    output = ROOT / ("build/first-start" if args.minimal_only else "build/maven-consumer")
    output.mkdir(parents=True, exist_ok=True)
    reports = []
    for profile in args.profiles:
        print(f"Checking Maven {profile}", flush=True)
        start = time.monotonic()
        report = dict(**identity, profile=profile, status="failed", phase="build")
        try:
            with tempfile.TemporaryDirectory(prefix="starter-") as directory:
                # Expand Windows short names before Maven records its classpaths.
                verify_profile(Path(directory).resolve(strict=True), repo, inventory, args.version,
                               profile[-1], properties, report, minimal_only=args.minimal_only)
            report["phase"] = "stage"
            verify_stage(repo, args.manifest, args.digest, args.version)
            report["phase"] = "complete"
            report["status"] = "passed"
        except (OSError, ValueError, subprocess.SubprocessError) as error:
            report["error"] = type(error).__name__
            print(f"{profile}: {error}", file=sys.stderr)
        report["seconds"] = round(time.monotonic() - start, 2)
        path = output / (profile + ".json")
        path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        reports.append(read_report(path.read_text(encoding="utf-8"), report))
        print(f"{profile}: {report['status']} in {report['seconds']}s", flush=True)
    check_reports(reports, args.profiles, identity, minimal_only=args.minimal_only)


if __name__ == "__main__":
    main()
