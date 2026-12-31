"""Verify a standalone Gradle consumer against an exact toolkit stage."""

import json
import os
from pathlib import Path
import re
import sys
import tempfile
from xml.etree import ElementTree as ET
from zipfile import ZipFile


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path[:0] = [str(ROOT / "scripts"), str(HERE.parent / "upgrade"), str(HERE.parent / "maven-consumer")]
from api_inputs import GROUP, read, sha, staged, write
from callers import JDK_LOCALE, SOURCE_FLAGS, _targets
from graph import JCACHE_CLASS, MODULES, unique_pairs
from logging_checks import environment
from upgrade import execute, git


PREFIX = GROUP + ":hazelcast-toolkit-"
METRICS = PREFIX + "metrics-spring"
CORE = PREFIX + "core"
RUNTIME = PREFIX + "runtime"
SCAN = PREFIX + "scan-api"
JCACHE = "javax.cache:cache-api"
SLF4J = "org.slf4j:slf4j-api"
PROPERTIES = GROUP + ".hazelcast.toolkit.hazelcast.config.HzToolkitProperties"
NEAR_METRICS = GROUP + ".hazelcast.toolkit.metrics.spring."
COMMON = {
    "com.hazelcast:hazelcast": "5.7.0", SLF4J: "2.0.16",
    **{f"org.springframework:spring-{name}": "6.2.0" for name in ("beans", "core", "jcl")},
    **{f"io.micrometer:micrometer-{name}": "1.12.13" for name in ("core", "commons", "observation")},
}
RUNTIME_ONLY = {"org.hdrhistogram:HdrHistogram": "2.1.12", "org.latencyutils:LatencyUtils": "2.0.3"}
HIBERNATE = {"org.hibernate.orm:hibernate-core": "6.6.33.Final",
             "org.hibernate.orm:hibernate-jcache": "6.6.33.Final", "com.h2database:h2": "2.3.232"}
LANES = ("neither", "jcache", "runtime", "both", "hibernate")
CASES = {
    "MapCall": ("HazelcastIMapNearCacheMetricsBinder", "(Lcom/hazelcast/core/HazelcastInstance;Ljava/util/List;Ljava/util/List;)V", {}),
    "CombinedCall": ("HazelcastNearCacheMetricsBinder", "(Ljavax/cache/CacheManager;Lcom/hazelcast/core/HazelcastInstance;)V",
                     dict.fromkeys(("neither", "runtime"), "javax.cache.CacheManager")),
    "HibernateCall": ("HibernateL2MetricsBinder", "(Ljava/lang/Object;L" + PROPERTIES.replace(".", "/") + ";)V",
                      dict.fromkeys(("neither", "jcache"), PROPERTIES)),
}
PROBES = {"MapProbe": "neither", "CombinedProbe": "jcache", "HibernateProbe": "hibernate"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def metadata(pair, version):
    pom = ET.parse(pair["pom"]).getroot()
    module = json.loads(pair["module"].read_text(encoding="utf-8"), object_pairs_hook=unique_pairs)
    artifact = METRICS.split(":")[1]
    require(tuple(pom.findtext("{*}" + k) for k in ("groupId", "artifactId", "version")) == (GROUP, artifact, version),
            "Wrong metrics POM coordinates")
    expected = {(*CORE.split(":"), version, "compile"), (*SLF4J.split(":"), COMMON[SLF4J], "runtime")}
    deps = pom.findall("{*}dependencies/{*}dependency")
    require(len(deps) == 2 and pom.find("{*}dependencyManagement") is None
            and all({child.tag.split("}")[-1] for child in dep} == {"groupId", "artifactId", "version", "scope"}
                    and len(dep) == 4 for dep in deps)
            and {tuple(dep.findtext("{*}" + k) for k in ("groupId", "artifactId", "version", "scope"))
                 for dep in deps} == expected, "Unexpected direct dependencies in metrics POM")

    variants = [v for v in module["variants"] if v["attributes"].get("org.gradle.category") != "documentation"]
    require(len(variants) == 2 and {v["name"] for v in variants} == {"apiElements", "runtimeElements"},
            "Unexpected metrics library variants")
    for variant in variants:
        api = variant["name"] == "apiElements"
        edges = [dict(group=GROUP, module=CORE.split(":")[1], version={"requires": version})]
        if not api:
            edges.append(dict(group="org.slf4j", module="slf4j-api", version={"requires": COMMON[SLF4J]}))
        dependencies = variant.get("dependencies", [])
        files = variant.get("files", [])
        require(variant["attributes"].get("org.gradle.usage") == ("java-api" if api else "java-runtime")
                and len(dependencies) == len(edges) and all(edge in dependencies for edge in edges)
                and not variant.get("dependencyConstraints") and "available-at" not in variant
                and len(files) == 1 and files[0]["sha256"] == sha(pair["jar"]),
                "Unexpected metrics variant: " + variant["name"])


def expected_graph(lane, scope, version):
    result = {METRICS: version, CORE: version, **COMMON}
    if scope == "Runtime":
        result.update(RUNTIME_ONLY)
    if lane in ("jcache", "both", "hibernate"):
        result[JCACHE] = "1.1.1"
    if lane in ("runtime", "both", "hibernate"):
        result.update({RUNTIME: version, SCAN: version})
    if lane == "hibernate":
        result.update(HIBERNATE)
    return result


def verify_inventory(items, lane, scope, version, pairs):
    files, evidence = {}, {}
    expected = expected_graph(lane, scope, version)
    for row in items:
        name, selected = row["gav"].rsplit(":", 1)
        path = Path(row["file"]).resolve(strict=True)
        require(path.suffix == ".jar" and name not in files and path not in files.values(),
                f"Duplicate or non-JAR {lane}/{scope} artifact: {name}")
        require(not name.startswith(GROUP + ":") or name in expected, f"Unexpected toolkit artifact: {name}")
        require(not name.startswith("org.springframework.boot:"), f"Starter on direct consumer classpath: {name}")
        digest = sha(path)
        if name.startswith(PREFIX):
            staged_jar = pairs[name.split(":")[1]]["jar"]
            require(digest == sha(staged_jar), f"Not the staged {name} binary")
        with ZipFile(path) as archive:
            entries = archive.namelist()
            require(name == JCACHE or not any(JCACHE_CLASS.fullmatch(entry) for entry in entries),
                    f"Unexpected JCache classes in {name}")
            require(name == RUNTIME or not any(entry.endswith(PROPERTIES.replace(".", "/") + ".class") for entry in entries),
                    f"Unexpected toolkit runtime classes in {name}")
        files[name] = path
        evidence[name] = [selected, digest]
    actual = {name: info[0] for name, info in evidence.items()}
    # Hibernate also has its own provider-specific transitive closure. The four
    # constructor lanes intentionally require the complete selected inventory.
    require((actual == expected if lane != "hibernate" else expected.items() <= actual.items()),
            f"Unexpected {lane}/{scope} graph: missing/wrong {sorted(expected.items() - actual.items())}, "
            f"added/wrong {sorted(actual.items() - expected.items())}")
    return files, evidence


def classpath(files):
    return os.pathsep.join(str(files[key]) for key in sorted(files))


def tool(jdk, name, args, work, locale=()):
    return execute(jdk, name, args, work, environment(), launcher_args=locale, capture_output=True,
                   text=True, encoding="utf-8", errors="replace")


def reject_missing(result, case, missing):
    expected = re.compile(rf"{case}\.java:\d+:\d+: compiler\.err\.cant\.access: {re.escape(missing)}, "
                          rf"\(compiler\.misc\.class\.file\.not\.found: {re.escape(missing)}\)\n1 error\n?")
    require(result.returncode == 1 and not result.stdout and expected.fullmatch(result.stderr),
            f"Expected only missing {missing} for {case}: {result.stderr}")


def compile_sources(jdk, files, work, sources):
    return tool(jdk, "javac", [*SOURCE_FLAGS, "-sourcepath", "", "-d", work, "-cp", classpath(files),
                               *(HERE / "java" / name for name in sources)], work, JDK_LOCALE)


def compile_case(jdk, files, work, mode, case):
    work.mkdir()
    binder, descriptor, missing = CASES[case]
    result = compile_sources(jdk, files, work, [case + ".java"])
    if mode in missing:
        reject_missing(result, case, missing[mode])
        require(not list(work.rglob("*.class")), "Unexpected bytecode from rejected call")
        return {"missing": missing[mode]}
    require(result.returncode == 0, f"{mode}/{case} compilation failed: {result.stderr}")
    listing = tool(jdk, "java", ["-m", "jdk.jdeps/com.sun.tools.javap.Main", "-cp", work, "-v", "-p",
                                 "direct." + case], work)
    targets = {"create": ["invokespecial", NEAR_METRICS + binder, "<init>", descriptor]}
    require(listing.returncode == 0 and _targets(listing.stdout) == targets, f"Wrong constructor: {mode}/{case}")
    return {"constructor": targets["create"]}


def run_provider(jdk, graph, work, probe, run):
    work.mkdir()
    compile_files, _ = graph[0]
    files, evidence = graph[1]
    sources = ["Evidence.java", "NearCacheSupport.java", probe + ".java"]
    result = compile_sources(jdk, compile_files, work, sources)
    require(result.returncode == 0, f"{probe} compilation failed: {result.stderr}")
    origins = {name: files[name] for name in (METRICS, CORE, RUNTIME, SCAN, JCACHE) if name in files}
    result = tool(jdk, "java", ["-XX:ActiveProcessorCount=2", "-cp", str(work) + os.pathsep + classpath(files),
                                 "direct." + probe, run, *(origins.values())], work)
    records = [line for line in result.stdout.splitlines() if line.startswith("DIRECT_BINDER_OK ")]
    prefix = f"DIRECT_BINDER_OK {run} {probe} "
    require(result.returncode == 0 and len(records) == 1 and records[0].startswith(prefix),
            f"{probe} failed: {result.stdout}\n{result.stderr}")
    readings = [int(value) for value in records[0][len(prefix):].split()]
    require(len(readings) == (4 if probe == "CombinedProbe" else 2)
            and all(0 <= before < after for before, after in zip(readings[::2], readings[1::2])),
            f"Missing live readings for {probe}")
    return {"providerHits": readings, "origins": {name: evidence[name] for name in origins}}


def verify(config, work):
    version = config["version"]
    revision = git("rev-parse", "HEAD").decode().strip()
    require(os.getenv("EXPECTED_SHA", revision) == revision, "Unexpected source revision")
    pairs, digest = staged(Path(config["repo"]).resolve(), version, MODULES, config["stage"])
    metadata(pairs[METRICS.split(":")[1]], version)
    graphs = config["graphs"]
    require(graphs.keys() == {lane + scope for lane in LANES for scope in ("Compile", "Runtime")},
            "Missing or unexpected classpaths")
    resolved = {lane + scope: verify_inventory(graphs[lane + scope]["artifacts"], lane, scope, version, pairs)
                for lane in LANES for scope in ("Compile", "Runtime")}
    calls = {lane: {case: compile_case(config["jdk"], resolved[lane + "Compile"][0], work / (lane + case), lane, case)
                    for case in CASES} for lane in LANES[:-1]}
    providers = {probe: run_provider(config["jdk"], [resolved[lane + scope] for scope in ("Compile", "Runtime")],
                                     work / probe, probe, config["run"]) for probe, lane in PROBES.items()}
    require(all(sha(path) == evidence[name][1] for files, evidence in resolved.values() for name, path in files.items()),
            "A resolved JAR changed during the proof")
    return {"phase": "passed", "version": version, "revision": revision, "stage": digest,
            "verificationRun": config["verificationRun"],
            "metadata": config["metadata"], "run": config["run"], "calls": calls, "providers": providers,
            "metricsVariants": {lane: graph["metricsVariant"] for lane, graph in graphs.items()},
            "graphs": {lane: bundle[1] for lane, bundle in resolved.items()}}


def check_reports(reports, revision, version, digest, run):
    require(run and set(reports) == {"module", "pom"}, "Expected both resolution paths and a run ID")
    for mode, report in reports.items():
        expected = dict(phase="passed", metadata=mode, revision=revision, version=version,
                        stage=digest, verificationRun=run)
        require(expected.items() <= report.items() and report.get("run"), f"Wrong or stale {mode} report")
        calls = report["calls"]
        require(set(calls) == set(LANES[:-1]) and set(report["providers"]) == set(PROBES),
                f"Incomplete {mode} matrix")
        for lane, results in calls.items():
            require(set(results) == set(CASES), f"Incomplete {mode}/{lane} calls")
            for case, (binder, descriptor, missing) in CASES.items():
                outcome = ({"missing": missing[lane]} if lane in missing else
                           {"constructor": ["invokespecial", NEAR_METRICS + binder, "<init>", descriptor]})
                require(results[case] == outcome, f"Unexpected {mode}/{lane}/{case} result")
    require(reports["module"]["run"] != reports["pom"]["run"], "Reused lane ID")


if __name__ == "__main__" and sys.argv[1] == "--check":
    check_reports({mode: read(HERE / "build" / "proof" / mode / "report.json") for mode in ("module", "pom")},
                  *sys.argv[2:])
elif __name__ == "__main__":
    inputs = Path(sys.argv[1])
    report = inputs.with_name("report.json")
    write(report, {"phase": "verifying"})
    with tempfile.TemporaryDirectory(prefix="direct-binders-") as temp:
        evidence = verify(read(inputs), Path(temp))
    write(report, evidence)
    print(f"Direct binders ({evidence['metadata']}): 8 constructor calls, 4 negative controls, 3 provider processes")
