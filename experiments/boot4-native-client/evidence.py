"""Validate catalog build records locally and compare two GitHub runner slots."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
from uuid import UUID

COMPILER = "ghcr.io/graalvm/native-image-community@sha256:0d936f32bb8acb5bc60c41b33e05f064d7a6aaf36b726538296c54949bd4a3c0"
MEMBER = "eclipse-temurin@sha256:1d0ac6d98a063ae0e3971141faa815077dbf7a76aff7759fd1123d7256307ca9"
FLAGS = ["--no-fallback", "-J-Xmx5g", "--parallelism=3", "-march=x86-64-v3"]
REQUIRED = ("org.springframework.boot:spring-boot:4.0.0", "org.springframework:spring-context:7.0.1",
            "com.hazelcast:hazelcast:5.7.0", "org.reflections:reflections:0.10.2")
RESOURCES = ("catalog/CatalogClient.class", "catalog/CatalogClient__ApplicationContextInitializer.class",
             "META-INF/catalog/compact-v1.tsv", "META-INF/hazelcast-toolkit/listeners-v1.tsv",
             "META-INF/native-image/hazelcast-toolkit/hazelcast/reachability-metadata.json",
             "META-INF/native-image/hazelcast-toolkit/services/reachability-metadata.json",
             "META-INF/native-image/catalog/client/reachability-metadata.json")
CASES = {
    "jvmSmoke": ("jvm", "success"), "jvmFallback": ("jvm", "success"),
    "aotSmoke": ("aot", "success"), "missingIndex": ("aot", "missingIndex"),
    "drift": ("aot", "drift"), "missingCodec": ("aot", "missingCodec"),
    "wrongMap": ("aot", "wrongMap"), "native1": ("native", "success"),
    "native2": ("native", "success"), "nativeMissingCodec": ("native", "missingCodec"),
    "nativeWrongMap": ("native", "wrongMap"),
}


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def read(path):
    def unique(pairs):
        obj = dict(pairs)
        require(len(obj) == len(pairs), "Duplicate JSON key")
        return obj

    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique)


def sha(value):
    return re.fullmatch("[0-9a-f]{64}", value)


DIAGNOSTICS = {"success": "", "drift": "CATALOG_INDEX_DRIFT", "missingIndex": "CATALOG_INDEX_MISSING",
               "missingCodec": "CATALOG_MEMBER_CODEC_MISSING", "wrongMap": "CATALOG_EVENT_MISSING"}


def binding(record):
    fields = ("slot", "candidate", "stage", "workflow", "run", "attempt", "compilation",
              "target", "compiler_log", "inputs", "outputs", "compiler", "flags")
    data = json.dumps({k: record[k] for k in fields}, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(data.encode()).hexdigest()


def check(record):
    for k in ("candidate", "workflow"):
        require(re.fullmatch("[0-9a-f]{40}", record[k]), "Invalid revision")
    for k in ("attempt", "run"):
        require(re.fullmatch("[1-9][0-9]*", record[k]), "Invalid run")
    require(record["slot"] in ("A", "B") and sha(record["stage"]), "Missing build identity")
    require(record["compiler"] == COMPILER and record["member"] == MEMBER and record["flags"] == FLAGS
            and record["arch"] == "x86-64-v3" and record["jdk"].startswith("17."), "Toolchain mismatch")
    require(type(record["tests"]) is int and record["tests"] >= 19
            and str(UUID(record["compilation"])) == record["compilation"], "Missing controls")
    require(record["target"] == f"catalog-client-{record['slot']}-{record['compilation']}"
            and sha(record["compiler_log"]) and binding(record) == record["binding"], "Compiler identity mismatch")
    require(record["vendor"] and record["runner"] and record["runner_version"], "Incomplete runner details")
    require(all(type(record[k]) in (int, float) and math.isfinite(record[k]) and record[k] > 0
                for k in ("seconds", "rss_gb")), "Compiler statistics")
    for key, names in (("dependencies", REQUIRED), ("inputs", RESOURCES)):
        require(set(names) <= record[key].keys() and all(map(sha, record[key].values())), "Incomplete " + key)
    require("catalog-client" in record["outputs"] and
            all(o["bytes"] > 0 and sha(o["sha256"]) for o in record["outputs"].values()), "Missing executable")
    runs = record["launches"]
    require(runs.keys() == CASES.keys(), "Missing or unexpected launch")
    identities = set()
    for name, (mode, case) in CASES.items():
        run = runs[name]
        fields = {"mode", "case", "nonce", "client", "port", "ready_ms", "outcome",
                  "exit", "diagnostic", "callbacks", "departed"}
        if mode == "native":
            fields.add("executable")
            require(run.get("executable") == record["outputs"]["catalog-client"]["sha256"], "Wrong executable")
        require(set(run) == fields
                and (run["mode"], run["case"], run["outcome"]) == (mode, case, "pass"), "Wrong launch: " + name)
        require(type(run["port"]) is int and 0 < run["port"] < 65536, "Invalid port")
        require(type(run["ready_ms"]) is int, "Invalid startup time")
        preconnect = case in ("missingIndex", "drift")
        success = case == "success"
        require(type(run["exit"]) is int and (run["exit"] == 0) == success
                and run["departed"] is (not preconnect) and run["diagnostic"] == DIAGNOSTICS[case]
                and type(run["callbacks"]) is int and run["callbacks"] == int(success), "Wrong outcome: " + name)
        if preconnect:
            require(run["client"] == "" and run["ready_ms"] == 0, "Connection before rejection")
        else:
            require(0 < run["ready_ms"] <= (10000 if mode == "native" else 40000), "Invalid startup time")
        for value in [run["nonce"]] if preconnect else [run["nonce"], run["client"]]:
            require(value not in identities and str(UUID(value)) == value, "Invalid or reused identity")
            identities.add(value)
    require(runs["native1"]["port"] != runs["native2"]["port"], "Reused native endpoint")
    return identities


def compare(a, b):
    require(check(a).isdisjoint(check(b)), "Reused launch evidence")
    require(a["slot"] == "A" and b["slot"] == "B" and a["compilation"] != b["compilation"]
            and a["compiler_log"] != b["compiler_log"],
            "Expected independent builds")
    for field in ("candidate", "workflow", "stage", "run", "attempt", "runner", "jdk",
                  "runner_version", "vendor", "dependencies", "inputs", "tests"):
        require(a[field] == b[field], "Mismatched " + field)
    print("Both builds passed. Identical executable and library hashes:", a["outputs"] == b["outputs"])


def load(directory):
    data = read(directory / "report.json")
    check(data)
    for field, key in (("candidate", "CANDIDATE_SHA"), ("workflow", "GITHUB_SHA"),
                       ("stage", "STAGE_DIGEST"), ("run", "GITHUB_RUN_ID"),
                       ("attempt", "GITHUB_RUN_ATTEMPT"), ("slot", "BUILD_SLOT")):
        if key in os.environ:
            require(data[field] == os.environ[key], "Unexpected " + field)
    return data


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["check", "compare"])
    parser.add_argument("first", type=Path)
    parser.add_argument("second", type=Path, nargs="?")
    args = parser.parse_args()
    first = load(args.first)
    if args.command == "compare":
        compare(first, load(args.second))
    print("Verified catalog evidence for", first["candidate"])
