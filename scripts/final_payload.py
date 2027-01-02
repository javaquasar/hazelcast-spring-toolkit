"""Rehearse final coordinates locally or qualify the already verified release ZIP."""
import argparse
import hashlib
import io
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time

from api_inputs import ARTIFACTS, ROOT, candidate_inputs, is_final_version, sha, write
from api_policy import BOOTS, check_comparisons, require
from api_review_gate import load, verify
from central_bundle import validate_bundle
from junit_contract import check_suite

sys.path.insert(0, str(ROOT / "experiments/upgrade"))
from direct import verify_final


UPGRADE_REPORTS = (
    *(f"upgrade/{lane}boot{boot}/report.json" for lane in ("", "direct/", "retained/") for boot in BOOTS),
    *(f"upgrade/logging/{mode}/report.json" for mode in ("module", "pom")),
)


def extract(archive, repo, identity):
    # Do not reopen the archive between digest verification and extraction.
    data = archive.read_bytes()
    require(hashlib.sha256(data).hexdigest() == identity["bundleSha256"], "Unexpected verified bundle digest")
    files = validate_bundle(io.BytesIO(data), identity["candidate"])
    repo.mkdir()
    for name, contents in files.items():
        target = repo / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(contents)
    return {name: hashlib.sha256(contents).hexdigest() for name, contents in files.items()}


def example_counts(root, since, reports, identity):
    counts = {}
    for boot in BOOTS:
        counts[boot] = 0
        suites_run = {}
        for task in ("test", "minimalTest"):
            directory = root / f"example-spring-boot{boot}/build/test-results/{task}"
            suites = list(directory.glob("TEST-*.xml"))
            require(any(p.name == "TEST-ConsumerOriginTest.xml" for p in suites),
                    f"Missing Boot {boot} {task} origin proof")
            for xml in suites:
                require(xml.stat().st_mtime_ns > since, f"Stale {task} suite: {xml.name}")
                suite = xml.stem.removeprefix("TEST-")
                required = ["loadsVerifiedArtifactsOnly"] if suite == "ConsumerOriginTest" else []
                total = check_suite(directory, suite, required)
                counts[boot] += total
                key = suite.split(".")[-1]
                suites_run[key] = suites_run.get(key, 0) + total
        proof = load(reports / f"example-spring-boot{boot}.json")
        require(proof["counts"] == suites_run and proof["manifest"] == identity["manifest"]
                and proof["version"] == identity["candidate"] and proof["boot"] == boot
                and proof["verificationRun"] == identity["verificationRun"]
                and suites_run.get("MinimalConsumerTest") and suites_run.get("HazelcastCompatibilityTest")
                and any(k.startswith("Example") for k in suites_run), f"Incomplete Boot {boot} qualification")
    return counts


def upgrade_hashes(directory):
    directory = directory.resolve()
    hashes = {}
    for name in UPGRADE_REPORTS:
        path = directory / name
        require(path.is_file() and path.resolve() == path, f"Missing or linked upgrade evidence: {name}")
        hashes[name] = sha(path)
    return hashes


def evidence_hashes(directory):
    files = {path.relative_to(directory).as_posix(): sha(path)
             for path in directory.rglob("*") if path.is_file() and path != directory / "report.json"}
    required = {"consumer-manifest.json", "api-compatibility/review.json", "direct-api/report.json"}
    for folder in ("api-compatibility", "configuration-metadata"):
        required.update(f"{folder}/{name}.json" for name in ("status", "report", "findings"))
    required.update(f"example-spring-boot{boot}.json" for boot in BOOTS)
    required.update(UPGRADE_REPORTS)
    require(required <= files.keys(), "Missing final evidence")
    return files


def handoff(path, archive, identity, expected_report):
    require(sha(path) == expected_report, "Qualification summary changed")
    report = load(path)
    require(identity["inputKind"] == "signed" and identity.items() <= report.items()
            and report["status"] == "complete" and report["historical"] == report["direct"] == len(BOOTS)
            and type(report.get("retained")) is int and report["retained"] == len(BOOTS)
            and report["logging"] == ["module", "pom"] and report["examples"].keys() == BOOTS.keys()
            and all(type(n) is int and n > 0 for n in report["examples"].values())
            and re.fullmatch("[0-9a-f]{64}", report["manifest"]), "Incomplete or stale signed qualification")
    files = evidence_hashes(path.parent)
    require(report.get("evidence") == files and report["manifest"] == files["consumer-manifest.json"]
            and report["inputs"].keys() == ARTIFACTS, "Qualification evidence changed")
    require(sha(archive) == identity["bundleSha256"], "Central bundle changed before handoff")


def direct_comparison(reports, identity, hashes, run):
    from direct_inputs import descriptor, descriptor_digest

    pins = descriptor()
    name = "direct-api/report.json"
    path = reports / name
    before = sha(path)
    data = load(path)
    expected = {key: identity[key] for key in ("candidate", "candidateRevision", "manifest", "inputKind")}
    expected.update(previous=pins["version"], revision=pins["revision"], descriptor=descriptor_digest(),
                    classpathLock=sha(ROOT / "gradle/direct-api-classpaths.json"),
                    status="complete", schema=1, findingCount=0, run=run)
    require(expected.items() <= data.items() and data["inputs"].keys() == data["modules"].keys() == ARTIFACTS,
            "Incomplete or stale direct API comparison")
    for module, item in data["modules"].items():
        pair = data["inputs"][module]
        require(item["findings"] == [] and item["findingCount"] == 0 and type(item["types"]) is int
                and item["types"] >= 0 and pair["candidate"]["hashes"] == hashes[module]
                and pair["previous"]["hashes"] == pins["artifacts"][module],
                f"Unexpected direct API comparison: {module}")
    require(sha(path) == before, "Direct API evidence changed")
    return {name: before}


def comparisons(reports, identity, hashes):
    check_comparisons(reports, identity)
    api = reports / "api-compatibility"
    review = load(api / "review.json")
    verify(load(api / "status.json"), load(api / "report.json"), load(api / "findings.json"),
           load(ROOT / "gradle/api-baseline.json"), hashes, identity["candidate"], identity["manifest"],
           identity["candidateRevision"], review["run"])
    metadata = load(reports / "configuration-metadata/report.json")
    require(metadata["inputs"]["candidate"]["hashes"] == hashes and metadata["run"] == review["run"],
            "Unrelated configuration inputs or attempt")
    return direct_comparison(reports, identity, hashes, review["run"])


def failure_details(error, directory, timings):
    # Do not publish a command line, temporary paths or arbitrary Gradle output.
    if isinstance(error, subprocess.CalledProcessError):
        step = next(reversed(timings))
        reason = "Gradle failed; inspect the task log"
        if step == "comparisons":
            for name, result in (("api-compatibility", "review.json"), ("configuration-metadata", "status.json")):
                marker = directory / name / result
                if not marker.exists() or load(marker).get("status") != "complete":
                    step = name
                    reason = ("Inspect the retained findings and task log" if (marker.parent / "findings.json").exists()
                              else "No findings generated; check input resolution and the Gradle task log")
                    break
        return dict(step=step, reason=reason, exitCode=error.returncode)
    return dict(step="validation", reason=type(error).__name__)


def qualify(directory, archive, identity, work, timings):
    from retained import verify_final as verify_retained

    kind, version = identity["inputKind"], identity["candidate"]
    repo = work / "repo"
    upgrade = work / "upgrade"
    common = [f"-PreleaseVersion={version}", f"-PfinalInputKind={kind}", f"-PapiPython={sys.executable}",
              "--no-build-cache", "--console=plain"]
    if kind == "rehearsal":
        common.append(f"-PrehearsalRepo={repo}")

    def gradle(step, *args):
        wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
        start = time.monotonic()
        try:
            subprocess.run([wrapper, *args, *common], cwd=ROOT, check=True)
        finally:
            timings[step] = round(time.monotonic() - start, 2)

    if kind == "signed":
        manifest = extract(archive, repo, identity)
    else:
        gradle("staging", "stageFinalRehearsal")
        manifest = {p.relative_to(repo).as_posix(): sha(p) for p in repo.rglob("*") if p.is_file()}
    manifest_path = work / "consumer-manifest.json"
    write(manifest_path, manifest)
    digest = identity["manifest"] = sha(manifest_path)
    common.append(f"-PexpectedManifestDigest={digest}")
    pairs, _ = candidate_inputs(repo, version, ARTIFACTS, digest, kind)
    hashes = {name: {ext: sha(path) for ext, path in pair.items()} for name, pair in pairs.items()}
    write(directory / "consumer-manifest.json", manifest)
    gradle("comparisons", "apiCompatibilityReview", "directApiReview", "metadataReport", f"-PapiCandidateRepo={repo}",
           f"-PfinalComparisonDir={directory}")
    compared = comparisons(directory, identity, hashes)

    upgrade_args = ["-p", "experiments/upgrade", f"-PtoolkitStagingRepo={repo}", f"-PfinalUpgradeDir={upgrade}",
                    "-PbundleSha256=" + identity["bundleSha256"]]
    try:
        gradle("upgrades", *upgrade_args, "checkUpgrade", "checkDirectUpgrade", "checkRetainedRollback",
               "checkLoggingCompatibility", "checkCompactEvolution", "checkMemberBoundary")
        gradle("logging-pom", *upgrade_args, "checkLoggingCompatibility", "-PloggingPomOnly=true")
    finally:
        # Never retain inputs.json, Gradle cache paths or temporary JVM arguments.
        for path in upgrade.rglob("report.json"):
            target = directory / "upgrade" / path.relative_to(upgrade)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(path, target)
    # Validate a private copy so a replacement in the evidence directory cannot change what the validators read.
    snapshot = work / "verified-evidence"
    shutil.copytree(directory / "upgrade", snapshot / "upgrade", symlinks=True)
    validated = upgrade_hashes(snapshot)
    count = verify_final(snapshot / "upgrade", BOOTS, identity, hashes)
    retained = verify_retained(snapshot / "upgrade", BOOTS, identity, hashes)
    for mode in ("module", "pom"):
        evidence = load(snapshot / f"upgrade/logging/{mode}/report.json")
        expected = dict(phase="passed", metadata=mode, revision=identity["candidateRevision"],
                        stage=digest, verificationRun=identity["verificationRun"], candidate=version,
                        inputKind=kind, bundleSha256=identity["bundleSha256"])
        require(expected.items() <= evidence.items(), f"Stale logging check: {mode}")
    require(upgrade_hashes(snapshot) == validated and upgrade_hashes(directory) == validated,
            "Upgrade evidence changed during verification")

    marker = work / "examples-start"
    marker.touch()
    gradle("examples", *(f":example-spring-boot{boot}:qualifyConsumer" for boot in BOOTS), "-PusePublishedToolkit=true",
           f"-PfinalExampleDir={directory}",
           f"-PtoolkitReleaseVersion={version}", f"-PtoolkitStagingRepo={repo}", "-PverifyConsumer=true")
    counts = example_counts(ROOT, marker.stat().st_mtime_ns, directory, identity)
    candidate_inputs(repo, version, ARTIFACTS, digest, kind)
    if kind == "signed":
        require(sha(archive) == identity["bundleSha256"], "Central bundle changed during qualification")
    require(upgrade_hashes(directory) == validated, "Upgrade evidence changed during qualification")
    validated.update(compared)
    return dict(historical=count, direct=count, retained=retained, examples=counts, logging=["module", "pom"],
                inputs=hashes), validated


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("rehearsal", "signed", "handoff"))
    parser.add_argument("version")
    args = parser.parse_args()
    version = args.version
    require(is_final_version(version), "Expected final coordinates")
    kind = "rehearsal" if args.action == "rehearsal" else "signed"
    sha256 = os.environ.get("BUNDLE_SHA256", "")
    require((kind == "rehearsal" and not sha256) or (kind == "signed" and re.fullmatch("[0-9a-f]{64}", sha256)),
            "Wrong input kind or missing verified digest")
    archive = ROOT / f"build/central-bundles/hazelcast-toolkit-{version}-central-bundle.zip"
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    require(head == os.environ["EXPECTED_SHA"], "Wrong candidate revision")
    run = os.environ["POLICY_RUN"]
    require(re.fullmatch("[a-zA-Z0-9_-]+", run), "Invalid verification attempt")
    directory = ROOT / "build/final-payload" / run
    path = directory / "report.json"
    identity = dict(inputKind=kind, candidate=version, candidateRevision=head, verificationRun=run,
                    bundleSha256=sha256)
    if args.action == "handoff":
        handoff(path, archive, identity, os.environ["REPORT_SHA256"])
        return

    directory.mkdir(parents=True)
    start = time.monotonic()
    write(path, dict(identity, status="incomplete"))
    timings = {}
    try:
        with tempfile.TemporaryDirectory() as tmp:
            result, validated = qualify(directory, archive, identity, Path(tmp), timings)
        files = evidence_hashes(directory)
        require(validated.items() <= files.items(), "Upgrade evidence changed before completion")
        files.update(validated)
    except Exception as error:
        write(path, dict(identity, status="incomplete", failure=failure_details(error, directory, timings),
                         seconds=timings))
        raise
    write(path, dict(identity, **result, evidence=files, seconds=timings,
                     elapsedSeconds=round(time.monotonic() - start, 2), status="complete"))
    if kind == "signed":
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            print("report_sha256=" + sha(path), file=output)
    print(f"{kind}: {version}, {run}, 3 historical, 3 direct and {result['retained']} retained upgrades; "
          f"example tests: {result['examples']}")


if __name__ == "__main__":
    main()
