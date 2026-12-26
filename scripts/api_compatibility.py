"""Verify the two input graphs before comparing binary JARs. Invoked by Gradle."""

import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path
from xml.etree import ElementTree as ET

from api_findings import normalize


ROOT = Path(__file__).resolve().parents[1]
GROUP = "io.github.javaquasar"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def write(path, obj):
    path.write_text(json.dumps(obj, sort_keys=True, indent=2) + "\n", encoding="utf-8")


def compare(jdk, tool, old, new, old_cp, new_cp):
    with tempfile.TemporaryDirectory() as work:
        xml = Path(work) / "comparison.xml"
        args = [jdk / "bin/java", "-jar", tool, "-a", "protected", "--include-synthetic",
                "--report-only-filename", "--xml-file", xml]
        for side, jar, cp in (("old", old, old_cp), ("new", new, new_cp)):
            classpath = os.pathsep.join(map(str, cp)) or work
            # japicmp does not resolve every type referenced in public signatures.
            check = subprocess.run([jdk / "bin/jdeps", "-J-Duser.language=en", "--multi-release", "17",
                                    "--api-only", "--missing-deps", "--class-path", classpath, jar],
                                   capture_output=True, text=True, errors="replace")
            missing = [line for line in check.stdout.splitlines() if "not found" in line]
            if check.returncode or missing:
                raise RuntimeError(f"{side} {jar.name}: unresolved API dependencies\n"
                                   + "\n".join(missing[:12]) + check.stderr)
            args.extend(["--" + side, jar, "--" + side + "-classpath", classpath])
        result = subprocess.run(args, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
                                text=True, errors="replace")
        if result.returncode:
            raise RuntimeError(f"japicmp failed on {old.name} / {new.name}: {result.stderr[:2000]}")
        return normalize(xml, candidate=new, classpath=new_cp, jdk=jdk)


def staged(directory, version, ids):
    manifest = directory.parent / "consumer-manifest.json"
    files = {}
    for path in directory.rglob("*"):
        if path.is_symlink():
            raise ValueError(f"Unexpected symlink in staging: {path.name}")
        if path.is_file():
            files[path.relative_to(directory).as_posix()] = sha(path)
    if not files or files != read(manifest):
        raise ValueError("Staging inventory differs from manifest")
    if not re.fullmatch(r"\d+\.\d+\.\d+-SNAPSHOT", version):
        raise ValueError("Expected snapshot version")
    result = {}
    for filename in files:
        if not filename.endswith((".jar", ".pom", ".module")) or filename.endswith(("-sources.jar", "-javadoc.jar")):
            continue
        path = directory / filename
        artifact = path.parent.parent.name
        prefix = f"io/github/javaquasar/{artifact}/{version}/"
        stem = artifact + "-" + version.removesuffix("SNAPSHOT")
        if (artifact not in ids or not filename.startswith(prefix)
                or not re.fullmatch(re.escape(stem) + r"\d{8}\.\d{6}-\d+", path.stem)):
            raise ValueError(f"Unexpected artifact: {filename}")
        pair = result.setdefault(artifact, {})
        ext = path.suffix[1:]
        if ext in pair or any(p.stem != path.stem for p in pair.values()):
            raise ValueError(f"Duplicate or mixed snapshot: {artifact}")
        pair[ext] = path
    for artifact in ids:
        pair = result.get(artifact, {})
        if set(pair) != {"jar", "pom", "module"}:
            raise ValueError(f"Incomplete staged pair: {artifact}")
        # The producer's variant metadata binds the binary to the publication independently
        # of the subsequent staging manifest (which could inventory two swapped files).
        metadata = read(pair["module"])
        component = metadata["component"]
        variants = [v for v in metadata["variants"] if v["name"] == "apiElements"]
        if ((component["group"], component["module"], component["version"]) != (GROUP, artifact, version)
                or len(variants) != 1 or len(variants[0]["files"]) != 1):
            raise ValueError(f"Unexpected Gradle component: {artifact}")
        binary = variants[0]["files"][0]
        if binary["name"] != f"{artifact}-{version}.jar" or binary["sha256"] != sha(pair["jar"]):
            raise ValueError(f"Wrong API binary for {artifact}")
    return result, sha(manifest)


def pom_graph(pairs, version):
    graph = {}
    for artifact, pair in pairs.items():
        root = ET.parse(pair["pom"]).getroot()
        def gav(node):
            return tuple(node.findtext("{*}" + key) for key in ("groupId", "artifactId", "version"))
        if gav(root) != (GROUP, artifact, version):
            raise ValueError(f"Wrong POM coordinates for {artifact}")
        deps = []
        for dependency in root.findall("{*}dependencies/{*}dependency"):
            group, name, revision = gav(dependency)
            if group == GROUP:
                if revision != version or name not in pairs:
                    raise ValueError(f"Invalid sibling {name}:{revision} in {artifact}")
                deps.append(name)
        graph[artifact] = deps
    # The metrics module also compiles against runtime without publishing that dependency.
    graph["hazelcast-toolkit-metrics-spring"].append("hazelcast-toolkit-runtime")
    return graph


def classpath(artifact, graph, pairs, external):
    seen = set()
    pending = list(graph[artifact])
    while pending:
        name = pending.pop()
        if name == artifact:
            raise ValueError(f"Cyclic toolkit dependency in {artifact}")
        if name not in seen:
            seen.add(name)
            pending.extend(graph[name])
    paths = [pairs[name]["jar"] for name in sorted(seen)]
    for gav, filename in sorted(external.items()):
        group, name, version = gav.split(":")
        if group == GROUP or Path(filename).name != f"{name}-{version}.jar":
            raise ValueError(f"Unexpected classpath entry: {gav}")
        paths.append(Path(filename))
    return paths, {"siblings": sorted(seen), "external": sorted(external)}


def markdown(report):
    rows = ["# Java API comparison", "",
            f"Published {report['previous']} vs staged {report['candidate']}. "
            "Type counts include both sides. Findings require review; this is not a compatibility guarantee.",
            "", "| Artifact | Types | Binary risks | Source only | Overloads | Total findings |",
            "|---|---:|---:|---:|---:|---:|"]
    details = []
    for name, result in report["modules"].items():
        items = result["findings"]
        binary = sum(not f["binaryCompatible"] for f in items)
        source = sum(f["binaryCompatible"] and not f["sourceCompatible"] for f in items)
        overloads = sum(f["category"] == "overload" for f in items)
        rows.append(f"| {name} | {result['types']} | {binary} | {source} | {overloads} | {len(items)} |")
        for item in items:
            details.append(f"- {name}: {item['severity']} / {item['category']} / {item['status']} "
                           f"`{item['symbol']} {item['descriptor']}`")
    return "\n".join(rows + [""] + details) + "\n"

def report(config, repo, output, jdk, tool):
    pins = read(ROOT / "gradle/api-baseline.json")
    ids = set(pins["artifacts"])
    if config["group"] != GROUP or ids != set(config["modules"]) or len(ids) != 10:
        raise ValueError("Wrong publication inventory")
    old = {}
    for name in sorted(ids):
        pair = {ext: Path(config["modules"][name][ext]) for ext in ("jar", "pom")}
        for ext, path in pair.items():
            if sha(path) != pins["artifacts"][name][ext]:
                raise ValueError(f"Unverified baseline: {name}.{ext}")
        old[name] = pair
    new, digest = staged(repo, config["version"], ids)
    before = pom_graph(old, pins["version"])
    after = pom_graph(new, config["version"])
    java = subprocess.check_output([jdk / "bin/java", "--version"], text=True).splitlines()[0]
    data = {"schema": 1, "group": GROUP, "previous": pins["version"], "revision": pins["revision"],
            "candidate": config["version"], "manifest": digest, "tool": pins["tool"],
            "jdk": java, "inputs": {}, "modules": {}}
    for name in sorted(ids):
        module = config["modules"][name]
        previous, left = classpath(name, before, old, module["previous"])
        candidate, right = classpath(name, after, new, module["candidate"])
        left["hashes"] = pins["artifacts"][name]
        right["hashes"] = {ext: sha(path) for ext, path in new[name].items()}
        data["inputs"][name] = {"previous": left, "candidate": right}
        result = compare(jdk, tool, old[name]["jar"], new[name]["jar"], previous, candidate)
        data["modules"][name] = result
        print(f"{name}: {result['types']} types, {len(result['findings'])} findings")
    write(output / "findings.json", data["modules"])
    write(output / "report.json", data)
    (output / "summary.md").write_text(markdown(data), encoding="utf-8")
    write(output / "status.json", {"status": "complete", "schema": 1})


def main():
    jdk = Path(sys.argv[1])
    tool = Path(os.environ["JAPICMP_JAR"])
    if sys.argv[2] == "fixtures":
        from api_fixtures import run_fixtures
        with tempfile.TemporaryDirectory() as work:
            run_fixtures(Path(work), jdk, lambda *args: compare(jdk, tool, *args))
        print("Java API consumer controls passed")
    else:
        config, repo, output = map(Path, sys.argv[2:])
        report(read(config), repo, output, jdk, tool)


if __name__ == "__main__":
    main()
