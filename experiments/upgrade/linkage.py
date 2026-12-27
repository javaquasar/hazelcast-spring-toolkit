"""Rehearse SLF4J call sites on the supplied, verified consumer classpaths."""

import os
from pathlib import Path
import re

from upgrade import execute, sha


SOURCES = Path(__file__).resolve().with_name("linkage")
MISSING = "atInfo-missing"
API_NAME = re.compile(r"slf4j-api-(\d+\.\d+\.\d+)\.jar")
MISSING_DIAGNOSTIC = re.compile(
    r"FluentProbe\.java:\d+:\d+: compiler\.err\.cant\.resolve\.location\.args: "
    r"kindname\.method, atInfo, , , "
    r"\(compiler\.misc\.location\.1: kindname\.variable, logger, org\.slf4j\.Logger\)"
)
ENTRY_POINTS = {"core": "CoreConsumer", "scan-api": "ScanApiConsumer", "boot2": "FluentProbe"}


def _execute(config, tool, args, work, env):
    locale = ["-J-Duser.language=en", "-J-Duser.country=US"] if tool == "javac" else []
    return execute(config["jdk"], tool, args, work, env, launcher_args=locale, capture_output=True)


def _classpath(paths):
    if any(os.pathsep in str(path) for path in paths):
        raise ValueError("Invalid linkage classpath entry")
    return os.pathsep.join(map(str, paths))


def _compile(config, run, env, jars, entry, outcome):
    run.mkdir()
    classes = run / "classes"
    classes.mkdir()
    sources = {"LinkageSupport", entry}
    if entry != "CommonProbe":
        sources.add("FluentProbe")
    result = _execute(config, "javac", [
        "--release", "17", "-proc:none", "-encoding", "UTF-8", "-XDrawDiagnostics",
        "-d", classes, "-cp", _classpath(jars),
        *(SOURCES / (source + ".java") for source in sorted(sources)),
    ], run, env)
    if outcome == MISSING:
        lines = result.stderr.decode("utf-8", errors="replace").splitlines()
        if (result.returncode != 1 or result.stdout or len(lines) != 2 or lines[1] != "1 error"
                or not MISSING_DIAGNOSTIC.fullmatch(lines[0])):
            raise ValueError("Expected only the javac diagnostic for missing Logger.atInfo()")
        return None
    expected = {name + ".class" for name in sources}
    if result.returncode != 0 or {p.name for p in classes.iterdir()} != expected:
        raise ValueError("Linkage fixture did not compile")
    return classes, {name: sha(classes / name) for name in sorted(expected)}


def _launch(config, work, env, jars, api, entry, compiled, outcome):
    work.mkdir()
    classes, digests = compiled
    if {p.name: sha(p) for p in classes.iterdir()} != digests:
        raise ValueError("Changed linkage fixture bytes")
    verdict = work / "verdict"
    result = _execute(config, "java", [
        "-cp", _classpath([classes, *jars]), entry, api, verdict,
    ], work, env)
    if result.returncode != 0 or not verdict.is_file() or verdict.read_bytes() != outcome.encode("ascii"):
        raise ValueError(f"Unexpected linkage runtime outcome (expected {outcome})")


def _graph(jars, expect_legacy):
    jars = [path.resolve() for path in jars]
    apis = [(path, API_NAME.fullmatch(path.name)) for path in jars]
    apis = [(path, match[1]) for path, match in apis if match]
    if len(apis) != 1:
        raise ValueError("Expected exactly one SLF4J API JAR")
    api, version = apis[0]
    if (version != "1.7.36" if expect_legacy else not version.startswith("2.")):
        raise ValueError("Unexpected SLF4J API version for linkage control")
    return jars, api, {"api": version, "loggerSha256": sha(api)}


def _rehearse(config, work, env, classpaths, evidence, entry, incompatible=False):
    baseline, candidate = ("baseline", "candidate")
    evidence["phase"] = "baselineCompile"
    old_classes = _compile(config, work / "baseline", env, classpaths[baseline][0], entry, "linked")
    evidence["baselineClasses"] = old_classes[1]
    evidence[baseline]["compile"] = "linked"
    evidence["phase"] = "baselineRuntime"
    _launch(config, work / "runtime-baseline", env, *classpaths[baseline][1:], entry, old_classes, "linked")
    evidence[baseline]["runtime"] = "linked"
    expected = MISSING if incompatible else "linked"
    evidence["phase"] = "candidateRuntime"
    _launch(config, work / "runtime-candidate", env, *classpaths[candidate][1:], entry, old_classes, expected)
    evidence[candidate]["baselineRuntime"] = expected
    evidence["phase"] = "candidateCompile"
    new_classes = _compile(config, work / "candidate", env, classpaths[candidate][0], entry, expected)
    evidence[candidate]["compile"] = expected
    if not incompatible:
        evidence["phase"] = "candidateRecompiledRuntime"
        _launch(config, work / "runtime-recompiled", env, *classpaths[candidate][1:], entry, new_classes, "linked")
        evidence[candidate]["recompiledRuntime"] = "linked"
    evidence.pop("phase")
    evidence["outcome"] = "incompatible" if incompatible else "compatible"


def check_linkage(config, work, env, graphs, report):
    """Check baseline binaries, candidate recompilation, and the Boot 2 migration."""
    report["linkage"] = linkage = {}
    for lane, entry in ENTRY_POINTS.items():
        evidence = linkage[lane] = {"phase": "inputs"}
        classpaths = {}
        for side in ("baseline", "candidate"):
            compile_jars, runtime_jars = graphs[lane][side]
            jars, api, selection = _graph(runtime_jars, lane == "boot2" and side == "candidate")
            classpaths[side] = (compile_jars, jars, api)
            evidence[side] = selection
        directory = work.resolve() / lane
        directory.mkdir()
        _rehearse(config, directory, env, classpaths, evidence, entry, incompatible=lane == "boot2")
        if lane == "boot2":
            migration = evidence["commonApi"] = {"baseline": {}, "candidate": {}}
            directory = directory / "common"
            directory.mkdir()
            _rehearse(config, directory, env, classpaths, migration, "CommonProbe")
