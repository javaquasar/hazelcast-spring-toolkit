"""Verify Gradle's test kit container case from the candidate checkout root."""

import argparse
import json
import os
from pathlib import Path
import re
import sys
from xml.etree import ElementTree as ET


SUITE = "io.github.javaquasar.hazelcast.toolkit.test.HazelcastTestClusterTest"
METHOD = "containerUsesMappedAddressAndSingleMemberRouting"
RESULTS = Path("toolkit-test/build/test-results/test")
IMAGE_ENV = "HZ_TOOLKIT_TEST_IMAGE"
IMAGE_REFERENCE = re.compile(
    r"(?:(?:[A-Za-z0-9._-]+|\[[0-9a-fA-F:]+\])(?::[0-9]+)?/)?"
    r"[a-z0-9]+(?:(?:[._]|__|-+|/)[a-z0-9]+)*"
    r"(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?"
    r"(?:@[A-Za-z0-9_+.-]+:[0-9a-fA-F]{32,})?"
)


def verify(results, since):
    marker_ns = None
    if since is not None:
        if not since.is_file():
            raise ValueError(f"freshness marker is missing or not a file: {since}")
        marker_ns = since.stat().st_mtime_ns

    matches = []
    misplaced = []
    for path in sorted(results.glob("TEST-*.xml")):
        try:
            suite = ET.parse(path).getroot()
        except (ET.ParseError, LookupError) as exc:
            raise ValueError(f"{path.name}: malformed XML ({exc})") from exc
        if suite.tag != "testsuite" or suite.find(".//testsuite") is not None:
            raise ValueError(f"{path.name}: expected a single Gradle testsuite root")
        if suite.get("name") == SUITE:
            matches.append((path, suite))
        elif any(case.get("classname") == SUITE for case in suite.iter("testcase")):
            misplaced.append(path.name)
    if len(matches) != 1:
        raise ValueError(f"{SUITE}: expected one JUnit report in {results}, found {len(matches)}")
    if misplaced:
        raise ValueError(f"{SUITE}: testcase outside its suite in {', '.join(misplaced)}")

    path, suite = matches[0]
    if marker_ns is not None and path.stat().st_mtime_ns <= marker_ns:
        raise ValueError(f"{path.name}: report is not newer than the freshness marker")

    cases = suite.findall("testcase")
    if len(cases) != sum(1 for _ in suite.iter("testcase")):
        raise ValueError(f"{SUITE}: expected all testcases directly under the suite")
    for key, expected in (("tests", len(cases)), ("skipped", 0), ("errors", 0), ("failures", 0)):
        count = suite.get(key, "")
        if not re.fullmatch(r"[0-9]+", count) or int(count) != expected:
            raise ValueError(f"{SUITE}: inconsistent or nonzero suite {key} (expected {expected})")

    methods = set()
    for case in cases:
        if case.get("classname") != SUITE:
            raise ValueError(f"{SUITE}: missing or incorrect testcase classname")
        method = case.get("name", "").removesuffix("()")
        if not method.strip():
            raise ValueError(f"{SUITE}: missing testcase name")
        if method in methods:
            raise ValueError(f"{SUITE}: duplicate testcase {method}")
        methods.add(method)
        for outcome in ("skipped", "failure", "error"):
            if case.find(f".//{outcome}") is not None:
                raise ValueError(f"{SUITE}: testcase {method} contains {outcome} evidence")
    if METHOD not in methods:
        raise ValueError(f"{SUITE}: expected one {METHOD} testcase, found none")
    return len(cases)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--since", type=Path, metavar="FILE",
                        help="require XML newer than a marker created immediately before Gradle")
    parser.add_argument("--report", type=Path, metavar="JSON_PATH",
                        help="write a JSON proof on success or failure")
    args = parser.parse_args(argv)

    image = os.environ.get(IMAGE_ENV, "")
    valid_image = IMAGE_REFERENCE.fullmatch(image) is not None
    proof = {
        "workflow_sha": os.environ.get("GITHUB_SHA") or "local",
        "candidate_sha": os.environ.get("CANDIDATE_SHA") or "local",
        "attempt": os.environ.get("GITHUB_RUN_ATTEMPT") or "local",
        "image": image if valid_image else None,
        "suite": SUITE,
        "method": METHOD,
        "outcome": "failure",
    }
    try:
        if not valid_image:
            raise ValueError(f"{IMAGE_ENV} must be set to a Docker image reference")
        proof["tests"] = verify(Path.cwd() / RESULTS, args.since)
        proof["outcome"] = "pass"
    except (OSError, ValueError) as exc:
        proof["reason"] = str(exc)
        print(f"Test kit container proof failed: {exc}", file=sys.stderr)

    if args.report is not None:
        try:
            args.report.parent.mkdir(parents=True, exist_ok=True)
            args.report.write_text(json.dumps(proof) + "\n", encoding="utf-8")
        except OSError as exc:
            print(f"Could not write test kit container proof: {exc}", file=sys.stderr)
            return 1
    if proof["outcome"] != "pass":
        return 1
    print(f"{SUITE}: {proof['tests']} tests passed, including {METHOD} ({image})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
