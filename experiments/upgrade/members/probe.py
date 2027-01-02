"""Exercise adjacent Community member boundaries, not client compatibility."""
import json
from pathlib import Path
import os
import queue
import re
import subprocess
import sys
import threading
import uuid

folder, jdk, *jars = map(Path, sys.argv[1:])
versions = dict(zip(("5.5.0", "5.6.0", "5.7.0"), jars, strict=True))


def run_pair(old, new, result):
    cluster = "boundary-" + uuid.uuid4().hex

    def command(version):
        return [jdk / "bin/java", "-XX:ActiveProcessorCount=2", "-Dhazelcast.logging.type=jdk",
                "-cp", str(folder) + os.pathsep + str(versions[version]), "MemberProbe", cluster, version]

    with subprocess.Popen(command(old), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          text=True, encoding="utf-8", errors="replace") as seed:
        messages = queue.Queue()

        def read():
            for line in seed.stdout:
                if line.startswith("CHECK "):
                    messages.put(line.split())
            messages.put(None)

        thread = threading.Thread(target=read, daemon=True)
        thread.start()
        try:
            _, phase, member, port = messages.get(timeout=40)
            if phase != "ready" or not uuid.UUID(member) or not 0 < int(port) <= 65535:
                raise ValueError("Invalid seed")
            result.update(seed=member, cluster=cluster, port=port)

            def verify(step):
                seed.stdin.write(step + "\n")
                seed.stdin.flush()
                if messages.get(timeout=25) != ["CHECK", step, member, port]:
                    raise ValueError("Seed identity, data or membership changed")

            def attempt(version):
                return subprocess.run(command(version) + [port, member], timeout=45, stdout=subprocess.PIPE,
                                      stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")

            rejected = attempt(new)
            reason = (f"Joining node's version {new} is not compatible with cluster version {old.rsplit('.', 1)[0]} "
                      "(Rolling Member Upgrades are only supported in Hazelcast Enterprise)")
            if not (rejected.returncode and "START " + new in rejected.stdout and
                    "JOINED " not in rejected.stdout and reason in rejected.stdout):
                raise ValueError(rejected.stdout[-5000:])
            result.update(rejection=reason)
            verify("rejected")
            restored = attempt(old)
            joined = re.findall(r"^JOINED ([0-9a-f-]+)$", restored.stdout, re.M)
            if restored.returncode or len(joined) != 1 or uuid.UUID(joined[0]) == uuid.UUID(member):
                raise ValueError(restored.stdout[-3000:])
            verify("restored:" + joined[0])
            seed.stdin.write("stop\n")
            seed.stdin.flush()
            if seed.wait(timeout=30):
                raise ValueError("Seed shutdown failed")
            result.update(restored=joined[0], phase="passed")
        finally:
            if seed.poll() is None:
                seed.kill()
                seed.wait(timeout=10)
            thread.join(timeout=5)


report = {"pairs": [], "phase": "failed", "verificationRun": os.environ.get("POLICY_RUN"),
          "revision": subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()}
try:
    subprocess.run([jdk / "bin/javac", "--release", "17", "-cp", jars[0], "-d", folder,
                    Path(__file__).with_name("MemberProbe.java")], check=True)
    for old, new in zip(list(versions), list(versions)[1:]):
        row = dict(seedVersion=old, attempted=new, phase="failed")
        report["pairs"].append(row)
        run_pair(old, new, row)
    report["phase"] = "passed"
finally:
    (folder / "report.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
