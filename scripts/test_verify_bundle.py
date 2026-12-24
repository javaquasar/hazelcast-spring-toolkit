import hashlib
import io
import os
import sys
from pathlib import Path
import subprocess
import tempfile
import unittest
from zipfile import ZipFile

from central_bundle import modules_for
from test_central_bundle import fixture_files
from verify_bundle import check_modules, verify_signatures


def archive(files):
    buffer = io.BytesIO()
    with ZipFile(buffer, "w") as out:
        for path, data in files.items():
            out.writestr(path, data)
    return buffer


class BundleReleaseTest(unittest.TestCase):
    def test_module_archives_must_match_aggregate_even_with_equal_counts(self):
        version = "0.18.0"
        files = fixture_files(version)
        modules = {m: archive(fixture_files(version, m)) for m in modules_for(version)}
        check_modules(files, version, modules.get)
        different = fixture_files(version, "test")
        different[next(name for name in different if name.endswith(".asc"))] = b"different"
        modules["test"] = archive(different)
        with self.assertRaisesRegex(ValueError, "differs"):
            check_modules(files, version, modules.get)

    def test_only_the_expected_signer_and_original_bytes_are_accepted(self):
        with tempfile.TemporaryDirectory() as home:
            def gpg(*args, data=b""):
                return subprocess.run(
                    ["gpg", "--no-options", "--homedir", home, "--batch", "--pinentry-mode",
                     "loopback", "--passphrase", "fixture", *args], input=data, capture_output=True,
                    check=True, timeout=30
                ).stdout

            try:
                gpg("--quick-generate-key", "release@example.invalid", "ed25519", "cert", "1d")
                primary = next(line.split(":")[9] for line in
                               gpg("--with-colons", "--list-keys").decode().splitlines()
                               if line.startswith("fpr:"))
                gpg("--quick-add-key", primary, "ed25519", "sign", "1d")
                gpg("--quick-generate-key", "other@example.invalid", "ed25519", "sign", "1d")
                key = gpg("--armor", "--export-secret-keys")
                listing = gpg("--with-colons", "--list-keys", "release@example.invalid")
                key_id = next(line.split(":")[4] for line in listing.decode().splitlines()
                              if line.startswith("sub:"))
                self.check_signed_release(gpg, key_id, key)
                payload = b"fixture"
                for uid, altered in [("release", False), ("other", False), ("release", True)]:
                    with self.subTest(uid=uid, altered=altered):
                        signature = gpg("--local-user", uid + "@example.invalid", "--armor",
                                        "--detach-sign", "--output", "-", data=payload)
                        files = {"example.jar": b"changed" if altered else payload,
                                 "example.jar.asc": signature}
                        if altered or uid == "other":
                            with self.assertRaisesRegex(ValueError, "example.jar"):
                                verify_signatures(files, key_id, key)
                        else:
                            verify_signatures(files, key_id, key)
            finally:
                subprocess.run(["gpgconf", "--homedir", home, "--kill", "gpg-agent"], check=True)

    def check_signed_release(self, gpg, key_id, key):
        version = "0.18.0"
        script = Path(__file__).with_name("verify_bundle.py").resolve()
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            aggregate = {}
            for module in modules_for(version):
                files = fixture_files(version, module)
                for path in files:
                    if path.endswith(".asc"):
                        files[path] = gpg("--local-user", key_id + "!", "--armor", "--detach-sign",
                                          "--output", "-", data=files[path[:-4]])
                output = root / f"toolkit-{module}/build/central/toolkit-{module}-{version}-central-bundle.zip"
                output.parent.mkdir(parents=True)
                output.write_bytes(archive(files).getvalue())
                aggregate.update(files)
            bundle = root / f"build/central-bundles/hazelcast-toolkit-{version}-central-bundle.zip"
            bundle.parent.mkdir(parents=True)
            data = archive(aggregate).getvalue()
            bundle.write_bytes(data)
            env = dict(os.environ, RELEASE_VERSION=version, SIGNING_KEY=key.decode(),
                       SIGNING_KEY_ID=key_id, GITHUB_OUTPUT="outputs", GITHUB_STEP_SUMMARY="summary")
            subprocess.run([sys.executable, "-B", str(script)], cwd=root, env=env, check=True, timeout=90)
            self.assertEqual((root / "outputs").read_text().strip(), "sha256=" + hashlib.sha256(data).hexdigest())
            self.assertIn("Total (10 modules) | 300 | 50 | 50 | 0 | 350", (root / "summary").read_text())
