"""Exercise the actual ZIP tasks without signing, publishing or changing the checkout."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[1]
VERSION = "0.18.0"
CHECKSUMS = (".md5", ".sha1", ".sha256", ".sha512")


def seed_project(project):
    for path in ["build.gradle", "settings.gradle", "gradlew", "gradlew.bat",
                 "gradle/consumer-compatibility.gradle", "gradle/http-contract.gradle",
                 "gradle/first-start.gradle",
                 "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties"]:
        (project / path).parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(ROOT / path, project / path)
    (project / "gradlew").chmod(0o755)
    props = (ROOT / "gradle.properties").read_text().splitlines()
    (project / "gradle.properties").write_text("\n".join(
        "version=" + VERSION if line.startswith("version=") else line for line in props
    ) + "\n")
    for name in (ROOT / "settings.gradle").read_text().splitlines():
        if name.startswith("include "):
            module = name.split("'")[1]
            (project / module).mkdir()
            shutil.copy2(ROOT / module / "build.gradle", project / module)


def seed_staging(project):
    # Derive the inventory independently of the packaging rules under test.
    from test_central_bundle import fixture_files
    from central_bundle import modules_for
    for module in modules_for(VERSION):
        staging = project / ("toolkit-" + module) / "build/staging-repo"
        files = fixture_files(VERSION, module)
        for path, data in list(files.items()):
            if path.endswith(".asc"):
                for suffix in CHECKSUMS:
                    files[path + suffix] = b"redundant"
        for path, data in files.items():
            dest = staging / path
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(data)


def staging_tree(project):
    return {path.relative_to(project).as_posix(): path.read_bytes()
            for path in project.glob("toolkit-*/build/staging-repo/**/*") if path.is_file()}


class GradleBundleTest(unittest.TestCase):
    def test_zip_tasks_preserve_staging_and_exclude_only_signature_checksums(self):
        with tempfile.TemporaryDirectory() as work:
            project = Path(work)
            seed_project(project)
            seed_staging(project)
            before = staging_tree(project)
            self.assertEqual(len(before), 550)
            env = {k: v for k, v in os.environ.items() if k.upper() in {
                "JAVA_HOME", "PATH", "SYSTEMROOT", "TEMP", "TMP", "HOME", "USERPROFILE",
                "PATHEXT", "COMSPEC", "WINDIR", "LANG", "LOCALAPPDATA", "APPDATA"}}
            env["GRADLE_USER_HOME"] = str(project / "gradle-home")
            wrapper = "gradlew.bat" if os.name == "nt" else "gradlew"
            command = [os.environ.get("BUNDLE_TEST_GRADLE", str(project / wrapper)),
                       "--no-daemon", "--offline", "--console=plain", "centralBundleAll",
                       "centralBundleAggregate", "-x", "publishMavenJavaPublicationToLocalStagingRepository"]
            result = subprocess.run(command, cwd=project, env=env, timeout=240, text=True,
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            self.assertEqual(result.returncode, 0, result.stdout)
            self.assertNotRegex(result.stdout, r"> Task :[^ ]*:(sign|publish)")
            self.assertEqual(staging_tree(project), before)
            expected = {}
            for path, data in before.items():
                module, relative = path.split("/build/staging-repo/")
                if not relative.endswith(tuple(".asc" + suffix for suffix in CHECKSUMS)):
                    expected.setdefault(module, {})[relative] = data
            aggregate = {p: b for files in expected.values() for p, b in files.items()}
            self.assertEqual(len(aggregate), 350)
            for name, entries in [*expected.items(), ("hazelcast-toolkit", aggregate)]:
                root = project if name == "hazelcast-toolkit" else project / name
                with self.subTest(name=name), ZipFile(root / f"build/central/{name}-{VERSION}-central-bundle.zip") as archive:
                    files = [item for item in archive.infolist() if not item.is_dir()]
                    self.assertEqual(len(files), len(entries))
                    self.assertEqual({item.filename: archive.read(item) for item in files}, entries)
