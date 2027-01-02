import hashlib
import io
import json
import unittest
import zipfile

from central_bundle import modules_for, optimized, validate_bundle


_GROUP = "io.github.javaquasar"
_CHECKSUMS = ("md5", "sha1", "sha256", "sha512")
_VERSION = "0.18.0"
_ROOT = "io/github/javaquasar/hazelcast-toolkit-core/"
_STEM = f"{_ROOT}{_VERSION}/hazelcast-toolkit-core-{_VERSION}"


def _add_checksums(files, path):
    for algorithm in _CHECKSUMS:
        files[f"{path}.{algorithm}"] = hashlib.new(
            algorithm, files[path], usedforsecurity=False
        ).hexdigest().encode("ascii")


def _jar():
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as jar:
        jar.writestr(zipfile.ZipInfo("META-INF/MANIFEST.MF"), b"Manifest-Version: 1.0\r\n\r\n")
    return buffer.getvalue()


def _fixture_files(version, module, signature_checksums):
    files = {}
    for suffix in (module,) if module is not None else modules_for(version):
        artifact = f"hazelcast-toolkit-{suffix}"
        root = f"io/github/javaquasar/{artifact}"
        stem = f"{root}/{version}/{artifact}-{version}"
        metadata = f"{root}/maven-metadata.xml"
        files[metadata] = (
            f"<metadata><groupId>{_GROUP}</groupId><artifactId>{artifact}</artifactId>"
            f"<versioning><latest>{version}</latest><release>{version}</release>"
            f"<versions><version>{version}</version></versions>"
            "</versioning></metadata>"
        ).encode()
        _add_checksums(files, metadata)
        files[f"{stem}.pom"] = (
            '<project xmlns="http://maven.apache.org/POM/4.0.0">'
            f"<groupId>{_GROUP}</groupId><artifactId>{artifact}</artifactId>"
            f"<version>{version}</version></project>"
        ).encode()
        for ending in (".jar", "-sources.jar", "-javadoc.jar"):
            files[stem + ending] = _jar()
        filename = f"{artifact}-{version}.jar"
        binary = dict(name=filename, url=filename, sha256=hashlib.sha256(files[f"{stem}.jar"]).hexdigest())
        files[f"{stem}.module"] = json.dumps({
            "formatVersion": "1.1",
            "component": {"group": _GROUP, "module": artifact, "version": version},
            "variants": [dict(name=name, files=[binary]) for name in ("apiElements", "runtimeElements")],
        }).encode()
        for ending in (".jar", "-sources.jar", "-javadoc.jar", ".pom", ".module"):
            payload = stem + ending
            signature = payload + ".asc"
            files[signature] = b"synthetic detached signature"
            _add_checksums(files, payload)
            if signature_checksums:
                _add_checksums(files, signature)
    return files


def fixture_files(version, module=None):
    """Return a synthetic bundle inventory for the selected release policy."""
    return _fixture_files(version, module, not optimized(version))


class CentralBundleTest(unittest.TestCase):
    def write(self, files, extra=()):
        self.path = io.BytesIO()
        with zipfile.ZipFile(self.path, "w") as archive:
            for name, contents in (*files.items(), *extra):
                archive.writestr(name, contents)

    def test_release_policy(self):
        base = (
            "core", "runtime", "scan-api", "scan-reflections", "metrics-spring",
            "spring-common", "spring-boot2", "spring-boot3", "spring-boot4",
        )
        for version, expected, is_optimized in (
            ("0.16.9", base, False),
            ("0.17.0", (*base, "test"), False),
            ("0.17.99", (*base, "test"), False),
            ("0.18.0-rc.1+build.7", (*base, "test"), True),
            ("0.18.0", (*base, "test"), True),
            ("1.0.0-alpha", (*base, "test"), True),
        ):
            with self.subTest(version=version):
                self.assertEqual(tuple(modules_for(version)), expected)
                self.assertIs(optimized(version), is_optimized)

    def test_optimized_inventory_is_legacy_minus_signature_checksums(self):
        for module, legacy_count, optimized_count in (("core", 55, 35), (None, 550, 350)):
            with self.subTest(module=module):
                legacy = _fixture_files(_VERSION, module, True)
                self.assertEqual(len(legacy), legacy_count)
                self.write(legacy)
                with self.assertRaisesRegex(ValueError, r"forbidden.*\.asc\.md5"):
                    validate_bundle(self.path, _VERSION, module=module)
                filtered = {
                    name: contents for name, contents in legacy.items()
                    if not name.endswith(tuple(f".asc.{alg}" for alg in _CHECKSUMS))
                }
                self.assertEqual(len(filtered), optimized_count)
                self.assertEqual(filtered, fixture_files(_VERSION, module))
                self.write(filtered, [(_ROOT, b"")])
                self.assertEqual(validate_bundle(self.path, _VERSION, module=module), filtered)

    def test_legacy_inventory_requires_signature_checksums(self):
        for version, count in (("0.3.0", 495), ("0.17.0", 550)):
            with self.subTest(version=version):
                files = fixture_files(version)
                self.assertEqual(len(files), count)
                self.write(files)
                self.assertEqual(validate_bundle(self.path, version), files)
                del files[next(name for name in files if name.endswith(".asc.sha1"))]
                self.write(files)
                with self.assertRaisesRegex(ValueError, r"missing.*\.asc\.sha1"):
                    validate_bundle(self.path, version)

    def test_inventory_diagnostics_report_all_categories(self):
        files = fixture_files(_VERSION, "core")
        del files[_STEM + ".jar.asc"]
        for name in (
            _STEM + "-tests.jar", _STEM.replace(_VERSION, "0.17.0") + ".jar",
            _STEM + ".pom.asc.sha512",
        ):
            files[name] = b"extra"
        self.write(files)
        with self.assertRaises(ValueError) as raised:
            validate_bundle(self.path, _VERSION, module="core")
        diagnostic = str(raised.exception)
        for part in ("missing", "unexpected", "forbidden", "-tests.jar", "0.17.0",
                     _STEM + ".jar.asc", _STEM + ".pom.asc.sha512"):
            self.assertIn(part, diagnostic)

    def test_unsafe_duplicate_and_nonregular_entries(self):
        files = fixture_files(_VERSION, "core")
        for name in ("/absolute", "C:/drive", "io/../outside", "io//empty",
                     "io/./dot", r"io\backslash", "io/colon:stream"):
            with self.subTest(name=name):
                entry = zipfile.ZipInfo(name)
                entry.filename = name  # Preserve the raw path on Windows, too.
                self.write(files, [(entry, b"extra")])
                with self.assertRaisesRegex(ValueError, "unsafe"):
                    validate_bundle(self.path, _VERSION, module="core")
        with self.assertWarns(UserWarning):
            self.write(files, [(_STEM + ".jar", b"duplicate")])
        with self.assertRaisesRegex(ValueError, "duplicate"):
            validate_bundle(self.path, _VERSION, module="core")
        link = zipfile.ZipInfo(_STEM + ".jar")
        link.create_system = 3
        link.external_attr = 0o120777 << 16
        del files[link.filename]
        self.write(files, [(link, b"target")])
        with self.assertRaisesRegex(ValueError, "non-regular"):
            validate_bundle(self.path, _VERSION, module="core")

    def test_empty_files_and_bad_checksums(self):
        for ending, contents, error in (
            (".jar", b"", "empty"),
            (".jar", b"altered payload", "checksum"),
            (".pom.asc", b"", "empty"),
            (".module.md5", b"not a digest", "checksum"),
        ):
            with self.subTest(ending=ending, error=error):
                files = fixture_files(_VERSION, "core")
                files[_STEM + ending] = contents
                self.write(files)
                with self.assertRaisesRegex(ValueError, error):
                    validate_bundle(self.path, _VERSION, module="core")

    def test_jar_integrity_even_when_outer_checksums_match(self):
        broken_crc = _jar().replace(b"Manifest-Version", b"Corrupted-Header")
        for ending, contents in [(".jar", b"not a jar"), ("-sources.jar", broken_crc),
                                 ("-javadoc.jar", b"broken")]:
            with self.subTest(ending=ending):
                files = fixture_files(_VERSION, "core")
                files[_STEM + ending] = contents
                _add_checksums(files, _STEM + ending)
                self.write(files)
                with self.assertRaisesRegex(ValueError, "invalid JAR"):
                    validate_bundle(self.path, _VERSION, module="core")

    def test_metadata_contents_even_when_checksums_match(self):
        for path, old, new in (
            (_STEM + ".pom", b"<groupId>io.github.javaquasar", b"<groupId>wrong"),
            (_STEM + ".pom", b"</project>", b""),
            (_STEM + ".module", b'"module": "hazelcast-toolkit-core"', b'"module": "wrong"'),
            (_STEM + ".module", b"{", b"["),
            (_ROOT + "maven-metadata.xml", b"0.18.0</latest>", b"0.17.0</latest>"),
        ):
            with self.subTest(path=path, old=old):
                files = fixture_files(_VERSION, "core")
                files[path] = files[path].replace(old, new, 1)
                _add_checksums(files, path)
                self.write(files)
                with self.assertRaises(ValueError) as raised:
                    validate_bundle(self.path, _VERSION, module="core")
                self.assertIn(path, str(raised.exception))

    def test_invalid_archive(self):
        with self.assertRaisesRegex(ValueError, "ZIP"):
            validate_bundle(io.BytesIO(b"not a ZIP"), _VERSION)

    def test_bad_zip_crc(self):
        files = fixture_files(_VERSION, "core")
        self.write(files)
        payload = files[_STEM + ".jar"]
        damaged = self.path.getvalue().replace(payload, b"x" * len(payload), 1)
        with self.assertRaisesRegex(ValueError, "unreadable ZIP entry.*CRC"):
            validate_bundle(io.BytesIO(damaged), _VERSION, module="core")
