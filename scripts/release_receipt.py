"""Bind post-publication verification to one successful Central upload attempt."""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from zipfile import ZipFile

from api_inputs import is_final_version, read, sha, write
from api_policy import require

UPLOAD_JOB = "Reserve version and upload verified bundle"
SAVE_RECEIPT = "Save upload receipt"
WORKFLOW = ".github/workflows/release-central.yml"


def number(value):
    require(isinstance(value, str) and re.fullmatch("[1-9][0-9]*", value), "Expected a positive ID")
    return value


def git(*args):
    return subprocess.check_output(["git", *args])


def api(path, body=None):
    cmd = ["gh", "api", "repos/" + os.environ["GITHUB_REPOSITORY"] + "/" + path]
    if body is not None:
        cmd += ["--method", "POST", "--input", "-"]
    return subprocess.check_output(cmd, input=None if body is None else json.dumps(body).encode())


def notes(r):
    return git("show", f"{r['candidate']}:docs/releases/v{r['version']}.md")


def prepare(env):
    r = dict(schema=1, repo=env["GITHUB_REPOSITORY"], workflow=git("rev-parse", "HEAD").decode().strip(),
             eventSha=env["GITHUB_SHA"],
             event=env["GITHUB_EVENT_NAME"], ref=env["GITHUB_REF"], run=env["GITHUB_RUN_ID"],
             attempt=env["GITHUB_RUN_ATTEMPT"], mode=env["PUBLISHING_TYPE"],
             version=env["RELEASE_VERSION"], candidate=env["BUILD_COMMIT"], source=env["SOURCE_COMMIT"],
             provenance=json.loads(env["PROVENANCE"] or "{}"), bundle=env["BUNDLE_ID"],
             digest=env["BUNDLE_SHA256"], evidence=env["EVIDENCE_ID"], report=env["REPORT_SHA256"])
    r["notes"] = hashlib.sha256(notes(r)).hexdigest()
    check_identity(r)
    if r["eventSha"] != r["workflow"]:
        require(git("rev-parse", "--verify", r["eventSha"] + "^{commit}").decode().strip() == r["workflow"],
                "Annotated event tag does not resolve to the checked-out workflow")
    return r


def validate(r, repo, run_id, attempt, run, jobs):
    require(r["schema"] == 1 and r["repo"] == repo == run["repository"]["full_name"]
            == run["head_repository"]["full_name"] and run["path"] == WORKFLOW
            and r["run"] == run_id == str(run["id"]) and r["attempt"] == attempt == str(run["run_attempt"])
            and run["head_sha"] in (r["eventSha"], r["workflow"]) and r["event"] == run["event"],
            "Wrong source run or attempt")
    upload = [j for j in jobs if j["name"] == UPLOAD_JOB]
    require(len(upload) == 1 and upload[0]["conclusion"] == "success"
            and str(upload[0]["run_attempt"]) == attempt
            and any(s["name"] == SAVE_RECEIPT and s["conclusion"] == "success" for s in upload[0]["steps"]),
            "No successful receipt for this upload attempt")
    require(re.fullmatch(r"[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}", r["deployment"]),
            "Invalid upload identity")
    check_identity(r)
    require(run["head_branch"] == r["ref"].split("/", 2)[2], "Unexpected source branch")


def check_identity(r):
    require(is_final_version(r["version"]) and r["mode"] in ("AUTOMATIC", "USER_MANAGED"), "Wrong version or mode")
    for field in ("workflow", "candidate", "eventSha"):
        require(re.fullmatch("[a-f0-9]{40}", r[field]), "Invalid revision")
    for field in ("digest", "notes"):
        require(re.fullmatch("[a-f0-9]{64}", r[field]), "Invalid digest")
    number(r["bundle"])
    if r["event"] == "push":
        require(not r["source"] and r["ref"] == "refs/tags/v" + r["version"]
                and r["mode"] == "USER_MANAGED",
                "Unexpected release tag")
    else:
        require(r["event"] == "workflow_dispatch" and r["ref"] == "refs/heads/main"
                and r["eventSha"] == r["workflow"], "Dispatch must come from main")
    if r["source"]:
        require(re.fullmatch("[a-f0-9]{40}", r["source"]) and not r["provenance"]
                and not r["evidence"] and not r["report"], "Invalid historical receipt")
    else:
        origin = r["provenance"]
        require(r["candidate"] == r["workflow"] and isinstance(origin, dict)
                and all(origin.get(key) == r[key] for key in ("candidate", "version", "event", "ref"))
                and origin.get("repository") == r["repo"] and origin.get("pullRequest")
                and len(origin.get("workflows", [])) == 2
                and re.fullmatch("[a-f0-9]{64}", r["report"]), "Missing ordinary qualification")
        number(r["evidence"])


def check_refs(r, refs):
    version, commit = r["version"], r["candidate"]
    require(refs.get("refs/tags/central-upload/" + version) == commit, "Missing or changed upload lock")
    def tag(name):
        return refs.get("refs/tags/" + name + "^{}", refs.get("refs/tags/" + name))
    release = tag("v" + version)
    if r["eventSha"] != r["workflow"]:
        require(refs.get("refs/tags/v" + version) == r["eventSha"], "Annotated tag object changed")
    require(release == commit or (not release and r["event"] == "workflow_dispatch"), "Release tag mismatch")
    if r["source"]:
        require(tag("milestone/" + version) == r["source"] and refs.get("refs/heads/release/" + version) == commit,
                "Historical refs changed")


def extract(artifacts, name, artifact_id, dest, download):
    matches = [a for a in artifacts if a["name"] == name]
    require(len(matches) == 1 and not matches[0]["expired"], "Missing, expired or ambiguous evidence: " + name)
    item = matches[0]
    require(not artifact_id or str(item["id"]) == artifact_id, "Artifact ID changed")
    data = download(item["id"])
    require("sha256:" + hashlib.sha256(data).hexdigest() == item["digest"], "Artifact digest mismatch")
    with ZipFile(io.BytesIO(data)) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)) and all((dest / n).resolve().is_relative_to(dest.resolve())
                for n in names), "Unexpected artifact paths")
        archive.extractall(dest)


def load_receipt(dest, run_id, attempt, expected=None):
    prefix = f"actions/runs/{number(run_id)}"
    source = f"{prefix}/attempts/{number(attempt)}"
    run = json.loads(api(source))
    jobs = json.loads(api(source + "/jobs?per_page=100"))["jobs"]
    artifacts = json.loads(api(prefix + "/artifacts?per_page=100"))["artifacts"]
    def fetch(name, key, path):
        extract(artifacts, name, key, path, lambda i: api(f"actions/artifacts/{i}/zip"))
    # Job names are part of the attempt log, independent of the run's mutable artifact list.
    seals = [m for j in jobs if j["conclusion"] == "success" and str(j["run_attempt"]) == attempt
             if (m := re.fullmatch(r"Receipt artifact-id ([1-9][0-9]*) sha256 ([a-f0-9]{64})", j["name"]))]
    require(len(seals) == 1, "Missing or ambiguous receipt identity")
    receipt_id, receipt_hash = seals[0].groups()
    fetch(f"receipt-{run_id}-{attempt}", receipt_id, dest / "receipt")
    file = dest / "receipt/receipt.json"
    digest = sha(file)
    require(digest == receipt_hash and (expected is None or digest == expected), "Receipt changed since upload")
    r = read(file)
    validate(r, os.environ["GITHUB_REPOSITORY"], run_id, attempt, run, jobs)
    history = git("rev-list", "--first-parent", "refs/remotes/origin/main").decode().splitlines()
    require(r["workflow"] in history and (not r["source"] or r["source"] in history),
            "Release is no longer anchored to main")
    require(hashlib.sha256(notes(r)).hexdigest() == r["notes"], "Release notes changed")
    if expected is None:
        version = r["version"]
        fetch(f"central-bundle-{version}-{attempt}", r["bundle"], dest / "bundle")
        archive = dest / "bundle" / f"hazelcast-toolkit-{version}-central-bundle.zip"
        require(sha(archive) == r["digest"], "Not the verified Central ZIP")
        if not r["source"]:
            from final_payload import handoff
            fetch(f"final-payload-{run_id}-{attempt}", r["evidence"], dest / "qualification")
            identity = dict(inputKind="signed", candidate=version, candidateRevision=r["candidate"],
                            verificationRun=f"{run_id}-{attempt}-release", bundleSha256=r["digest"])
            handoff(dest / "qualification/report.json", archive, identity, r["report"])
    return r, digest


def remote_refs():
    return {ref: commit for commit, ref in (line.split() for line in
            git("ls-remote", "origin", "refs/tags/*", "refs/heads/release/*").decode().splitlines())}


def announcement(r, content, refs, releases):
    require(hashlib.sha256(content).hexdigest() == r["notes"], "Wrong release notes")
    version = r["version"]
    tag = "v" + version
    title = "Hazelcast Toolkit " + tag
    body = content.decode("utf-8")
    core = version.split("+")[0]
    prerelease = "-" in core
    latest = not r["source"] and not prerelease
    for release in releases:
        name = release["tag_name"]
        if name == tag:
            require(not release.get("draft") and release["name"] == title and release["body"].strip() == body.strip()
                    and release["prerelease"] == prerelease
                    and refs.get("refs/tags/" + tag + "^{}", refs.get("refs/tags/" + tag)) == r["candidate"],
                    "Existing release conflicts with reviewed release")
            return None
        if latest and not release.get("draft") and not release.get("prerelease"):
            stable = name.removeprefix("v").split("+")[0]
            latest = bool(re.fullmatch(r"\d+\.\d+\.\d+", stable)
                          and tuple(map(int, stable.split("."))) < tuple(map(int, core.split("."))))
    return dict(tag_name=tag, target_commitish=r["candidate"], name=title, body=body,
                prerelease=prerelease, make_latest="true" if latest else "false")


def announce(r):
    releases = []
    page = 1
    while True:
        batch = json.loads(api(f"releases?per_page=100&page={page}"))
        releases.extend(batch)
        if len(batch) < 100:
            break
        page += 1
    refs = remote_refs()
    check_refs(r, refs)
    payload = announcement(r, notes(r), refs, releases)
    if payload:
        release = json.loads(api("releases", payload))
    else:
        release = next(x for x in releases if x["tag_name"] == "v" + r["version"])
    return release["html_url"]


def main():
    mode, = sys.argv[1:]
    env = os.environ
    if mode == "prepare":
        write(Path(env["RUNNER_TEMP"]) / "receipt.json", prepare(env))
        return
    if mode == "record":
        path = Path(env["RUNNER_TEMP"]) / "receipt.json"
        write(path, dict(read(path), deployment=env["DEPLOYMENT_ID"]))
        with open(env["GITHUB_OUTPUT"], "a") as out:
            print("digest=" + sha(path), file=out)
        return
    require(mode in ("verify", "announce"), "Unknown finalization mode")
    with tempfile.TemporaryDirectory() as tmp:
        dest = Path(tmp) if mode == "announce" else Path(env["RUNNER_TEMP"]) / "original"
        expected = env["RECEIPT_SHA256"] if mode == "announce" else None
        r, digest = load_receipt(dest, env["SOURCE_RUN"], env["SOURCE_ATTEMPT"], expected)
        if mode == "announce":
            url = announce(r)
            with open(env["GITHUB_STEP_SUMMARY"], "a") as out:
                print(f"Verified release: {url} (receipt {digest})", file=out)
        else:
            check_refs(r, remote_refs())
            with open(env["GITHUB_OUTPUT"], "a") as out:
                print(f"version={r['version']}\ncommit={r['candidate']}\ndigest={digest}\nbundle={r['digest']}", file=out)


if __name__ == "__main__":
    main()
