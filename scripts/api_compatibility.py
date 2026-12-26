"""Verify the two input graphs before comparing binary JARs. Invoked by Gradle."""

import os
import subprocess
import sys
import tempfile
from pathlib import Path

from api_inputs import GROUP, read, sha, verified_inputs, write

from api_findings import normalize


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
    pins, old, new, digest, before, after = verified_inputs(config, repo)
    # Metrics compiles against runtime without publishing that dependency.
    for graph in (before, after):
        graph["hazelcast-toolkit-metrics-spring"].append("hazelcast-toolkit-runtime")
    java = subprocess.check_output([jdk / "bin/java", "--version"], text=True).splitlines()[0]
    data = {"schema": 1, "group": GROUP, "previous": pins["version"], "revision": pins["revision"],
            "candidate": config["version"], "manifest": digest, "tool": pins["tool"],
            "jdk": java, "inputs": {}, "modules": {}}
    for name in sorted(old):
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
