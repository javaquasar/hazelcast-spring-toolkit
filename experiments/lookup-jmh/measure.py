"""Run and validate the traced lookup experiment. No third-party Python packages."""

import argparse
import hashlib
import itertools
import json
import math
import os
from pathlib import Path
import platform
import shutil
import statistics
import subprocess
import uuid

PROJECT = Path(__file__).resolve().parent
ROOT = PROJECT.parents[1]
PROFILES = {"smoke": (1, 1, 1, "200 ms"), "full": (5, 5, 8, "1 s")}
LOCAL = "LocalLookup"
LOOPBACK = "LoopbackLookup"
EXPECTED = {
    LOCAL: set(itertools.product(("inline", "async"), ("hit", "miss"),
                                 ("plain", "unsampled", "recording", "export"))),
    LOOPBACK: set(itertools.product(("loopback",), ("hit", "miss"), ("direct", "plain", "recording"))),
}
FLAGS = ["-Xms512m", "-Xmx512m", "-XX:+UseG1GC"]


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def metric(data, unit, forks, iterations):
    raw = data["rawData"]
    require(data["scoreUnit"] == unit and len(raw) == forks
            and all(len(fork) == iterations for fork in raw), f"Invalid {unit} shape")
    for value in [data["score"], *itertools.chain.from_iterable(raw)]:
        require(type(value) in (float, int) and math.isfinite(value)
                and (value >= 0 if unit == "B/op" else value > 0), f"Invalid {unit} value")
        if unit == "ops":
            require(value == int(value), "Non-integral count")
    flattened = list(itertools.chain.from_iterable(raw))
    aggregate = sum(flattened) if unit == "ops" else statistics.mean(flattened)
    require(math.isclose(aggregate, data["score"], rel_tol=1e-8), f"Inconsistent {unit} aggregate")
    return raw


def verify(profile, reports):
    forks, warmups, iterations, period = PROFILES[profile]
    runtime = None
    rows = []
    for suite, expected in EXPECTED.items():
        remaining = expected.copy()
        for case in reports[suite]:
            protocol = dict(benchmark=f"sample.tracing.{suite}.lookup", jmhVersion="1.37",
                            mode="avgt", threads=1, forks=forks, warmupIterations=warmups,
                            warmupTime=period, warmupBatchSize=1, measurementIterations=iterations,
                            measurementTime=period, measurementBatchSize=1)
            require(all(case[k] == v for k, v in protocol.items()), "Wrong measurement protocol")
            vm = {k: case[k] for k in ("jvm", "jdkVersion", "vmName", "vmVersion", "jvmArgs")}
            require(vm["jdkVersion"].split(".")[0] == "17" and vm["jvmArgs"][-3:] == FLAGS,
                    "Unexpected JDK or VM flags")
            runtime = runtime or vm
            require(runtime == vm, "Mixed runtimes")
            p = case["params"]
            key = (p["completion"] if suite == LOCAL else "loopback", p["result"], p["mode"])
            require(len(p) == (3 if suite == LOCAL else 2) and key in remaining, "Unexpected or duplicate case")
            remaining.remove(key)
            times = metric(case["primaryMetric"], "ns/op", forks, iterations)
            extra = case["secondaryMetrics"]
            allocations = metric(extra["gc.alloc.rate.norm"], "B/op", forks, iterations)
            counts = metric(extra["lookup.ops"], "ops", forks, iterations)
            means = list(map(statistics.mean, times))
            rows.append(dict(case="/".join(key), ns=statistics.mean(means), fork_ns=means,
                             sd=statistics.stdev(means) if forks > 1 else None,
                             bytes=statistics.mean(map(statistics.mean, allocations)),
                             operations=sum(map(sum, counts))))
        require(not remaining, f"Missing {suite} cases")
    return {"runtime": runtime, "rows": rows}


def command(*args):
    return subprocess.check_output(args, cwd=ROOT, text=True).strip()


def identity():
    head = command("git", "rev-parse", "HEAD")
    require(os.getenv("CANDIDATE_SHA", head) == head, "Checkout does not match candidate")
    digest = hashlib.sha256()
    sample = ROOT / "example-spring-boot3/samples/traced-reads/java"
    for path in sorted([PROJECT / "settings.gradle", PROJECT / "build.gradle", Path(__file__).resolve(),
                        *PROJECT.glob("src/**/*.java"), *sample.rglob("*.java"),
                        ROOT / "gradle/wrapper/gradle-wrapper.properties"]):
        digest.update(path.relative_to(ROOT).as_posix().encode() + b"\0" + path.read_bytes() + b"\0")
    return {"base": head, "source_sha256": digest.hexdigest()}


def run_suite(suite, profile, output):
    forks, warmups, iterations, period = PROFILES[profile]
    duration = period.replace(" ", "")
    target = f"build/{uuid.uuid4().hex}.json"
    args = (f".*{suite}.* -t 1 -f {forks} -wi {warmups} -i {iterations} -w {duration} -r {duration} "
            f"-bm avgt -tu ns -prof sample.tracing.OperationCount -prof gc -foe true -rf json -rff {target}")
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    subprocess.run([wrapper, "-p", PROJECT, "run", "--console=plain", "--args=" + args],
                   check=True, cwd=ROOT)
    path = output / f"{suite}.json"
    shutil.move(PROJECT / target, path)
    graph = (PROJECT / "build/runtime.txt").read_text(encoding="utf-8").splitlines()
    for module in ("com.hazelcast:hazelcast:5.7.0", "org.openjdk.jmh:jmh-core:1.37",
                   "io.opentelemetry:opentelemetry-api:1.49.0",
                   "io.opentelemetry:opentelemetry-sdk-trace:1.49.0"):
        require(module in graph, f"Missing {module}")
    return graph, json.loads(path.read_text(encoding="utf-8"))


def host_info(profile):
    host = {key: os.environ.get("LOOKUP_" + key.upper(), "").strip()
            for key in ("cpu", "memory", "load")}
    if profile == "full":
        require(all(host.values()), "Set LOOKUP_CPU, LOOKUP_MEMORY and LOOKUP_LOAD for a full run")
    host["cpu"] = host["cpu"] or platform.processor()
    return dict(host, os=platform.platform(), logical_processors=os.cpu_count())


def run(profile, output):
    host = host_info(profile)
    output.mkdir(parents=True, exist_ok=False)
    source = identity()
    reports = {}
    dependencies = None
    for suite in EXPECTED:
        graph, reports[suite] = run_suite(suite, profile, output)
        require(identity() == source, "Source changed during measurement")
        dependencies = dependencies or graph
        require(graph == dependencies, "Dependencies changed during measurement")
    summary = verify(profile, reports)
    release = Path(summary["runtime"]["jvm"]).parents[1] / "release"
    vendor = next(line.split("=", 1)[1].strip('"') for line in release.read_text(encoding="utf-8").splitlines()
                  if line.startswith("IMPLEMENTOR="))
    summary.update(source, profile=profile, dependencies=dependencies, host=host, jdk_vendor=vendor)
    (output / "summary.json").write_text(json.dumps(summary, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    print(f"Verified {len(summary['rows'])} {profile} cases in {output}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("profile", choices=PROFILES)
    parser.add_argument("output", type=Path)
    options = parser.parse_args()
    run(options.profile, options.output.resolve())
