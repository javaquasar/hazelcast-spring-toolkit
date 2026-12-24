"""Verify exactly the Central archive passed to the consumer and upload jobs."""
import hashlib
import html
import io
import os
from pathlib import Path
import re
import subprocess
import tempfile

from central_bundle import modules_for, optimized, validate_bundle


def check_modules(files, version, module_archive):
    for suffix in modules_for(version):
        individual = validate_bundle(module_archive(suffix), version, module=suffix)
        for path, data in individual.items():
            if files[path] != data:
                raise ValueError(f"{path} differs between the module and aggregate ZIPs")


def verify_signatures(files, key_id, signing_key):
    if not re.fullmatch("[0-9A-F]{16}", key_id):
        raise ValueError("Expected a 16-character signing key ID")
    with tempfile.TemporaryDirectory() as home:
        # Isolate the import from the user's keyring. Verification needs no passphrase.
        gpg = ["gpg", "--no-options", "--batch", "--homedir", home]
        try:
            subprocess.run([*gpg, "--import"], input=signing_key, capture_output=True,
                           check=True, timeout=30)
        except subprocess.CalledProcessError:
            raise ValueError("Could not import the verification key") from None
        finally:
            subprocess.run(["gpgconf", "--homedir", home, "--kill", "gpg-agent"], check=True)
        signature = Path(home) / "payload.asc"
        for path in sorted(files):
            if not path.endswith(".asc"):
                continue
            signature.write_bytes(files[path])
            result = subprocess.run(
                [*gpg, "--no-autostart",
                 "--no-auto-key-retrieve", "--status-fd", "1", "--verify", str(signature), "-"],
                input=files[path[:-4]], capture_output=True, timeout=30
            )
            # VALIDSIG reports the actual signing subkey fingerprint first.
            signers = re.findall(rb"^\[GNUPG:\] VALIDSIG ([A-F0-9]+) ", result.stdout, re.M)
            if result.returncode or len(signers) != 1 or not signers[0].endswith(key_id.encode()):
                raise ValueError(f"{path}: invalid signature or unexpected signing key")


def main():
    version = os.environ["RELEASE_VERSION"]
    bundle = Path(f"build/central-bundles/hazelcast-toolkit-{version}-central-bundle.zip")
    data = bundle.read_bytes()
    files = validate_bundle(io.BytesIO(data), version)
    if optimized(version):
        check_modules(files, version, lambda m: Path(
            f"toolkit-{m}/build/central/toolkit-{m}-{version}-central-bundle.zip"))
    key = os.environ.pop("SIGNING_KEY").replace("\\r\\n", "\n").replace("\\n", "\n")
    verify_signatures(files, os.environ["SIGNING_KEY_ID"], key.encode())
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        print("sha256=" + hashlib.sha256(data).hexdigest(), file=output)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        print("## Verified Central ZIP\n", file=summary)
        print("| Module | Versioned | Metadata | Signatures | Forbidden | Total |", file=summary)
        print("|---|---:|---:|---:|---:|---:|", file=summary)
        modules = modules_for(version)
        for module in modules:
            prefix = f"io/github/javaquasar/hazelcast-toolkit-{module}/"
            paths = [p for p in files if p.startswith(prefix)]
            report_counts(summary, module, paths, version)
        report_counts(summary, f"Total ({len(modules)} modules)", files, version)


def report_counts(output, label, paths, version):
    versioned = sum(f"/{version}/" in path for path in paths)
    signatures = sum(path.endswith(".asc") for path in paths)
    print(f"| {label} | {versioned} | {len(paths) - versioned} | {signatures} | 0 | {len(paths)} |",
          file=output)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, subprocess.TimeoutExpired) as error:
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            print("## Central ZIP rejected\n<pre>" + html.escape(str(error)) + "</pre>", file=summary)
        raise SystemExit(str(error)) from error
