"""Measure the Boot 2 starter transition separately from the frozen upgrade pairs."""
import os
from pathlib import Path
import sys
import tempfile
from xml.etree import ElementTree
from zipfile import ZipFile

from linkage import check_linkage
from logging_checks import API, BOOT, CLASSIC, CORE, compile_probe, environment, graph, run_probe
from upgrade import GROUP, compare_graphs, git, read, sha, verified_inputs, write

LEGACY = "1.7.36"
MODERN = "2.0.16"


def check_publications(stage):
    """Keep logging API scopes and exclusions in sync across POM and Gradle variants."""
    api = ("org.slf4j", "slf4j-api")
    boot2 = "hazelcast-toolkit-spring-boot2"
    exports = {"core": "compile", "scan-api": "compile", "metrics-spring": "runtime",
               "scan-reflections": "runtime", "spring-boot2": "compile"}
    for name, pair in stage.items():
        scope = exports.get(name.removeprefix("hazelcast-toolkit-"))
        version = LEGACY if name == boot2 else MODERN
        pom = ElementTree.parse(pair["pom"])
        variants = {v["name"]: v for v in read(pair["module"])["variants"]}
        for variant in ("apiElements", "runtimeElements"):
            scopes = {"compile"} if variant == "apiElements" else {"compile", "runtime"}
            deps = variants[variant].get("dependencies", [])
            gradle = [(d["group"], d["module"], d["version"]["requires"],
                       [(e["group"], e["module"]) for e in d.get("excludes", [])]) for d in deps]
            maven = [(d.findtext("{*}groupId"), d.findtext("{*}artifactId"), d.findtext("{*}version"),
                      [(e.findtext("{*}groupId"), e.findtext("{*}artifactId"))
                       for e in d.findall("{*}exclusions/{*}exclusion")])
                     for d in pom.findall("{*}dependencies/{*}dependency") if d.findtext("{*}scope", "compile") in scopes]
            if sorted(gradle) != sorted(maven):
                raise ValueError(f"{name}: POM and {variant} disagree")
            logging = [d for d in gradle if d[0] in ("org.slf4j", "ch.qos.logback")]
            if logging != ([(*api, version, [])] if scope in scopes else []):
                raise ValueError(f"{name}: unexpected {variant} logging dependencies")
            for group, module, _, excluded in gradle:
                if excluded != ([api] if name == boot2 and group == GROUP else []):
                    raise ValueError(f"{name}: unexpected exclusions for {module}")
        with ZipFile(pair["jar"]) as jar:
            if any(path.startswith(("logging/", "org/slf4j/", "ch/qos/logback/")) or
                   path == "META-INF/services/org.slf4j.spi.SLF4JServiceProvider" for path in jar.namelist()):
                raise ValueError(f"{name}: bundled probe, logging API or provider")


def check_export(compile_graph, runtime_graph):
    if compile_graph.get(API) != runtime_graph[API]:
        raise ValueError("Missing or mismatched SLF4J API export")


def require_stack(inventory, api):
    for module, version in {BOOT: "2.7.18", CLASSIC: "1.2.12", CORE: "1.2.12",
                            "com.hazelcast:hazelcast": "5.7.0", API: api}.items():
        if inventory[module][0] != version:
            raise ValueError(f"{module}: expected {version}, got {inventory[module][0]}")


def verify(config, work, report):
    pins, old, new, digest, _, _ = verified_inputs(config, Path(config["repo"]), consumer=True)
    check_publications(new)
    revision = git("rev-parse", "HEAD").decode().strip()
    if revision != os.getenv("EXPECTED_SHA", revision):
        raise ValueError("Unexpected checkout")
    report.update(stage=digest, revision=revision, run=config["run"], published=pins["version"], candidate=config["version"],
                  verificationRun=config.get("verificationRun"), inputKind=config.get("inputKind", "snapshot"),
                  bundleSha256=config.get("bundleSha256", ""),
                  metadata="pom" if config["pomOnly"] else "module", results={})
    files, inventories = {}, {}
    for name, items in config["graphs"].items():
        baseline = name.removesuffix("Compile").endswith("Baseline")
        files[name], inventories[name] = graph(items, old if baseline else new,
                                                pins["version"] if baseline else config["version"])
        entry = name.split("Baseline")[0].split("Candidate")[0]
        required = entry if entry in ("core", "scan-api") else "spring-boot2"
        if f"{GROUP}:hazelcast-toolkit-{required}" not in files[name]:
            raise ValueError(f"Missing toolkit entry point: {name}")
    pairs = {}
    for name in ("core", "scan-api", "boot2"):
        before, after = inventories[name + "Baseline"], inventories[name + "Candidate"]
        if name == "boot2":
            require_stack(before, MODERN)
            require_stack(after, LEGACY)
            # Only this separate migration rehearsal allows the facade transition.
            before = {k: v for k, v in before.items() if k != API}
            after = {k: v for k, v in after.items() if k != API}
        elif before[API][0] != MODERN:
            raise ValueError(f"Unexpected standalone SLF4J API for {name}")
        compare_graphs(before, after, config["version"])
        pairs[name] = {}
        for side in ("baseline", "candidate"):
            key = name + side.capitalize()
            compile_graph = inventories[key + "Compile"]
            check_export(compile_graph, inventories[key])
            pairs[name][side] = (list(files[key + "Compile"].values()), list(files[key].values()))

    report["phase"] = "compile"
    classes = compile_probe(config, work, files["boot2Baseline"])
    binary = {p.name: sha(p) for p in classes.rglob("*.class")}
    report["probe"] = binary
    lanes = {"boot2Baseline": "nop", "boot2Candidate": "normal"}
    for direct in ("core", "scan-reflections"):
        lanes[direct + "Mixed"] = "nop"
        lanes[direct + "Aligned"] = "normal"
    for name, mode in lanes.items():
        report["phase"] = name
        inventory = inventories[name]
        require_stack(inventory, MODERN if mode == "nop" else LEGACY)
        if name.endswith(("Mixed", "Aligned")):
            expected = dict(inventories["boot2Candidate"])
            if mode == "nop":
                expected[API] = inventories["boot2Baseline"][API]
            if inventory != expected:
                raise ValueError(f"Unexpected direct dependency drift: {name}")
        if binary != {p.name: sha(p) for p in classes.rglob("*.class")}:
            raise ValueError("Logging probe changed between launches")
        report["results"][name] = run_probe(config, work, classes, files[name], inventory, mode)

    if not config["pomOnly"]:
        report["phase"] = "linkage"
        check_linkage(config, work, environment(), pairs, report)
        print("Boot 2 fluent API: incompatible at compile and runtime; common API and standalone callers passed")
    report["phase"] = "passed"
    print(f"Boot 2 {report['metadata']}: NOP reproduced, starter and aligned direct dependencies delivered")


if __name__ == "__main__":
    inputs = Path(sys.argv[1])
    evidence = {"phase": "inputs"}
    try:
        with tempfile.TemporaryDirectory(dir=inputs.parent) as tmp:
            verify(read(inputs), Path(tmp), evidence)
    finally:
        write(inputs.with_name("report.json"), evidence)
