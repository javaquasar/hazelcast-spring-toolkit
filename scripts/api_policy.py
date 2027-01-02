"""Check reviewed stable-version decisions separately from 0.x snapshot evidence."""

import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import uuid

from api_inputs import ROOT, sha, write
from api_removal import stable_version
from api_review_gate import load
from junit_contract import check_suite


BOOTS = {"2": "2.7.18", "3": "3.5.7", "4": "4.0.0"}
HAZELCAST = ("5.5.0", "5.6.0", "5.7.0")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def fingerprint(value):
    # Compare JSON values, not checkout line endings or Python's False == 0.
    encoded = json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True, allow_nan=False)
    return hashlib.sha256(encoded.encode("ascii")).hexdigest()


def assess(previous, target, before, after, decisions, passed):
    """Classify a reviewed stable contract, not arbitrary implementation diffs.

    before/after map stable IDs to protected promises. A fix or deprecation
    preserves the promise. A changed promise cannot be relabelled a fix.
    """
    old, new = stable_version(previous), stable_version(target)
    require(old < new, "Target must advance the stable version")
    require(isinstance(before, dict) and isinstance(after, dict) and isinstance(decisions, list)
            and decisions and isinstance(passed, set), "Missing reviewed decision or evidence")
    require(not before.keys() - after.keys(), "API removal requires separate approval")
    changes = {key for key, value in after.items()
               if key not in before or fingerprint(before[key]) != fingerprint(value)}
    levels = {"fix": 0, "addition": 1, "deprecation": 1, "incompatible": 2}
    seen = set()
    required = 0
    for row in decisions:
        labels = {"id", "owner", "scope", "kind", "evidence", "migration", "previous", "target"}
        require(isinstance(row, dict) and row.keys() == labels | {"before", "after"} and
                all(isinstance(row[k], str) and row[k].strip() for k in labels), "Malformed decision")
        key, kind = row["id"], row["kind"]
        require((row["previous"], row["target"]) == (previous, target), "Stale version pair")
        if kind == "no-change":
            require(len(decisions) == 1 and not changes and row["scope"] == "protected" and
                    row["evidence"] in passed and key == "inventory" and
                    row["before"] == row["after"] == fingerprint(before), "Invalid no-change review")
            return "patch"
        require(key in after and key not in seen, f"Orphaned or duplicate decision: {key}")
        require(row["scope"] == "protected" and row["evidence"] in passed,
                f"Unresolved scope or evidence: {key}")
        require(fingerprint(row["before"]) == fingerprint(before.get(key)) and
                fingerprint(row["after"]) == fingerprint(after[key]), f"Stale decision: {key}")
        allowed = ({"addition"} if key not in before else
                   {"incompatible"} if key in changes else {"fix", "deprecation"})
        require(kind in allowed, f"Contradictory change kind: {key}")
        required = max(required, levels[kind])
        seen.add(key)
    require(not changes - seen, f"Missing decisions: {sorted(changes - seen)}")
    level = ("patch", "minor", "major")[required]
    actual = 2 if new[0] != old[0] else 1 if new[1] != old[1] else 0
    require(actual >= required, f"Requires at least a {level} release")
    return level


def check_evidence(report, expected):
    for field, value in expected.items():
        require(report.get(field) == value, f"Unexpected evidence {field}")
    require(report.get("status") == "complete", "Incomplete evidence")


def check_grid(cells, identity):
    require(set(cells) == {(b, hz) for b in BOOTS for hz in HAZELCAST}, "Incomplete Gradle matrix")
    for (boot, hz), data in cells.items():
        expected = dict(boot=boot, hazelcast=hz, phase="passed", version=identity["candidate"],
                        revision=identity["candidateRevision"], stage=identity["manifest"])
        require(expected.items() <= data.items(), f"Unexpected consumer evidence: {boot}/{hz}")


def check_consumers(root, identity):
    sys.path.insert(0, str(ROOT / "experiments/upgrade"))
    from direct import verify_matrix as verify_direct
    from retained import verify_matrix as verify_retained
    from upgrade import verify_historical
    sys.path.insert(0, str(ROOT / "experiments/maven-consumer"))
    from verify import check_reports

    # Artifact names bind independent consumer runs to this workflow attempt.
    suffix = "-" + identity["verificationRun"]
    cells = {}
    for folder in root.glob("boot-*-hazelcast-*" + suffix):
        boot, hz = folder.name.removesuffix(suffix).removeprefix("boot-").split("-hazelcast-")
        cells[boot, hz] = load(folder / f"example-spring-boot{boot}/build/logging/report.json")
    check_grid(cells, identity)
    maven = root / ("maven-consumers" + suffix)
    require({p.stem for p in maven.glob("boot*.json")} == {"boot" + b for b in BOOTS},
            "Incomplete Maven matrix")
    upgrades = {p.name.removesuffix(suffix).removeprefix("upgrade-boot-"): p
                for p in root.glob("upgrade-boot-*" + suffix)}
    require(upgrades.keys() == BOOTS.keys(), "Incomplete upgrade matrix")
    reports = []
    for boot, version in BOOTS.items():
        report = load(maven / f"boot{boot}.json")
        require(report["profile"] == "boot" + boot and report["phase"] == "complete",
                f"Unexpected Maven evidence: {boot}")
        reports.append(report)
        upgrade = load(upgrades[boot] / "report.json")
        expected = dict(phase="passed", revision=identity["candidateRevision"], boot=version,
                        stage=identity["manifest"], candidate=identity["candidate"], published="0.17.0")
        require(expected.items() <= upgrade.items(), f"Unexpected upgrade evidence: {boot}")
        verify_historical(upgrade, boot)
    require(reports[0]["run"], "Missing Maven run")
    check_reports(reports, ["boot" + b for b in BOOTS],
                  dict(run=reports[0]["run"], revision=identity["candidateRevision"],
                       digest=identity["manifest"], version=identity["candidate"]))
    return {"gradle": len(cells), "maven": len(BOOTS), "upgrade": len(upgrades),
            "direct": verify_direct(root, BOOTS, identity), "retained": verify_retained(root, BOOTS, identity)}


def review_snapshot(review, version, inventories):
    require(review.keys() == {"candidate", "baseline", "decision", "inventories", "evidence"} and
            review["candidate"] == version and review["decision"] == "no-protected-change",
            "Missing or stale no-change review")
    require(review["baseline"] == "0.70.0-SNAPSHOT", "Unexpected policy baseline")
    require(set(inventories) == {"api", "metadata", "configuration", "register", "observations"},
            "Incomplete contract inventories")
    evidence = review["evidence"]
    require(isinstance(evidence, dict) and set(evidence) == {key for key, *_ in contract_cases()} and
            all(isinstance(value, str) and value.strip() for value in evidence.values()),
            "Unreviewed behavior or orphaned evidence")
    require(review["inventories"] == {key: fingerprint(value) for key, value in inventories.items()},
            "Contract inventory drift: review the changed surface and its migration impact")


def contract_cases():
    package = "io.github.javaquasar.hazelcast.toolkit"
    for boot in "234":
        results = ROOT / f"toolkit-spring-boot{boot}/build/test-results"
        suite = f"{package}.springboot{boot}.config.Boot{boot}AutoConfigurationConditionTest"
        yield "settings", results / "test", suite, ["clientNearCacheMetricsBinderRequiresExplicitOptIn"]
        if boot != "4":
            yield "wiring", results / "test", suite, ["diagnosticFactoryRetainsDirectCallWithoutRegisteringTwice"]
        yield "diagnostics", results / "httpTest", f"{package}.http.DiagnosticHttpTest", [
            "diagnosticsOnWithoutManager", "diagnosticsOnWithApplicationManager", "diagnosticsOnWithStarterManager"]
        yield "diagnostics", results / "httpWithoutJCacheTest", f"{package}.http.DiagnosticWithoutJCacheHttpTest", [
            "diagnosticsOnWithoutJCacheApi"]
        yield "health", results / "httpTest", f"{package}.http.HealthHttpTest", [
            "liteOnlyClientIsUpByDefault", "strictLiteOnlyClientFailsReadinessAndRejectsHttp200Mutation"]
    yield "meters", ROOT / "toolkit-metrics-spring/build/test-results/test", f"{package}.metrics.test.MeterContractTest", [
        "renamePreservesCountButBreaksQueries", "ignoresOrderButRejectsChangedTagsAndMultiplicity"]


def observations(since=None):
    results = {}
    for key, folder, suite, methods in contract_cases():
        if since is not None:
            path = folder / f"TEST-{suite}.xml"
            require(path.stat().st_mtime_ns > since, f"Stale test report: {suite}")
            check_suite(folder, suite, methods)
        owner = f"{folder.parents[2].name}:{folder.name}"
        results.setdefault(key, []).extend(f"{owner}:{suite}#{method}" for method in methods)
    return results


def check_comparisons(root, identity):
    api = root / "api-compatibility"
    metadata = root / "configuration-metadata"
    report = load(api / "review.json")
    config = load(metadata / "report.json")
    contract = ROOT / "gradle/configuration-contract.json"
    register = ROOT / "gradle/api-review.json"
    pins = load(ROOT / "gradle/api-baseline.json")
    expected = {key: identity[key] for key in ("candidate", "candidateRevision", "manifest")}
    expected.update(previous=pins["version"], revision=pins["revision"], schema=1)
    for folder, data in ((api, report), (metadata, config)):
        status = load(folder / "status.json")
        require(status == {"status": "complete", "schema": 1}, "Incomplete comparison")
        # Metadata stores completion separately; never override a conflicting inline status.
        check_evidence(data if folder == api else {**status, **data}, expected)
        prefix, _, nonce = data["run"].partition(":")
        require(prefix == identity["verificationRun"] and str(uuid.UUID(nonce)) == nonce,
                f"Stale comparison run: {folder.name}")
    require(report["register"] == sha(register) and report["findings"] == sha(api / "findings.json"),
            "API review does not match the register or findings")
    require(config["contract"] == sha(contract) and config["findings"] == load(metadata / "findings.json")
            and all(item["blocking"] is False for item in config["findings"]), "Mismatched or blocked metadata")
    return dict(api=load(api / "findings.json"), metadata=config["findings"],
                configuration=load(contract), register=load(register))


def main(output, mode, source):
    output.parent.mkdir(parents=True, exist_ok=True)
    write(output, {"status": "incomplete"})
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    require(head == os.environ["EXPECTED_SHA"], "Unexpected policy checkout")
    run = os.environ["POLICY_RUN"]
    require(re.fullmatch(r"[a-zA-Z0-9_-]+", run), "Missing or invalid verification run")
    policy = ROOT / "gradle/compatibility-policy.json"
    identity = dict(candidate=os.environ["VERSION"], candidateRevision=head, manifest=os.environ["DIGEST"],
                    verificationRun=run, policy=sha(policy))
    if mode == "collect":
        result = dict(observations=observations(source.stat().st_mtime_ns))
    elif mode == "verify":
        observed = load(source / "observations.json")
        check_evidence(observed, identity)
        require(observed["observations"] == observations(), "Missing or substituted behavioral evidence")
        review = load(policy)
        inventories = check_comparisons(source, identity)
        inventories["observations"] = observed["observations"]
        review_snapshot(review, identity["candidate"], inventories)
        result = dict(consumers=check_consumers(source, identity),
                      baseline=review["baseline"], decision=review["decision"], inventories=review["inventories"],
                      observations=observed["observations"])
    else:
        raise ValueError(f"Unknown policy mode: {mode}")
    write(output, dict(identity, **result, status="complete"))
    print(f"Policy {mode}: {sum(map(len, result['observations'].values()))} named observations, {run}")


if __name__ == "__main__":
    main(Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3]))
