"""Validate a signed Central staging ZIP without extracting it."""

import hashlib
import io
import json
import lzma
import re
import stat
from xml.etree import ElementTree
import zipfile
import zlib


_GROUP = "io.github.javaquasar"
_POM_NAMESPACE = "{http://maven.apache.org/POM/4.0.0}"
_BASE_MODULES = (
    "core", "runtime", "scan-api", "scan-reflections", "metrics-spring",
    "spring-common", "spring-boot2", "spring-boot3", "spring-boot4",
)
_PAYLOADS = (".jar", "-sources.jar", "-javadoc.jar", ".pom", ".module")
_CHECKSUMS = ("md5", "sha1", "sha256", "sha512")
_SIGNATURE_CHECKSUMS = tuple(f".asc.{name}" for name in _CHECKSUMS)


def _version_core(version):
    return tuple(map(int, re.split(r"[-+]", version, maxsplit=1)[0].split(".")))


def modules_for(version):
    """Return publication suffixes for a workflow-validated release version."""
    if _version_core(version) >= (0, 17, 0):
        return (*_BASE_MODULES, "test")
    return _BASE_MODULES


def optimized(version):
    """Select the smaller inventory, including 0.18.0 prereleases."""
    return _version_core(version) >= (0, 18, 0)


def _inventory(version, modules):
    expected = set()
    documents = {}
    checksums = {}

    def add_checksums(target):
        expected.add(target)
        for algorithm in _CHECKSUMS:
            path = f"{target}.{algorithm}"
            expected.add(path)
            checksums[path] = target, algorithm

    for suffix in modules:
        artifact = f"hazelcast-toolkit-{suffix}"
        root = f"io/github/javaquasar/{artifact}"
        stem = f"{root}/{version}/{artifact}-{version}"
        metadata = f"{root}/maven-metadata.xml"
        add_checksums(metadata)
        documents[metadata] = "metadata", artifact
        documents[stem + ".pom"] = "pom", artifact
        documents[stem + ".module"] = "module", artifact
        for ending in _PAYLOADS:
            payload = stem + ending
            add_checksums(payload)
            signature = payload + ".asc"
            expected.add(signature)
            if not optimized(version):
                add_checksums(signature)
    return expected, documents, checksums


def _archive_entries(archive, expected, is_optimized):
    directories = set()
    for path in expected:
        parts = path.split("/")
        directories.update("/".join(parts[:index]) + "/" for index in range(1, len(parts)))

    entries = {}
    seen = set()
    problems = []
    unexpected = set()
    forbidden = set()
    for entry in archive.infolist():
        path = entry.orig_filename
        parts = path.removesuffix("/").split("/")
        if (path != entry.filename or any(c in path for c in "\\:")
                or any(ord(c) < 32 or ord(c) == 127 for c in path)
                or any(part in ("", ".", "..") for part in parts)):
            problems.append(f"unsafe ZIP path: {path!r}")
            continue
        if path in seen:
            problems.append(f"duplicate ZIP path: {path!r}")
            continue
        seen.add(path)
        kind = stat.S_IFMT(entry.external_attr >> 16) if entry.create_system == 3 else 0
        if entry.is_dir():
            if kind not in (0, stat.S_IFDIR) or entry.file_size or entry.CRC:
                problems.append(f"invalid ZIP directory: {path!r}")
            if path not in directories:
                unexpected.add(path)
            continue
        entries[path] = entry
        if kind not in (0, stat.S_IFREG) or entry.external_attr & 0x10:
            problems.append(f"non-regular ZIP entry: {path!r}")
        if not entry.file_size:
            problems.append(f"empty ZIP entry: {path!r}")
        if is_optimized and path.endswith(_SIGNATURE_CHECKSUMS):
            forbidden.add(path)
        elif path not in expected:
            unexpected.add(path)

    for label, paths in (
        ("forbidden", forbidden), ("unexpected", unexpected), ("missing", expected - entries.keys())
    ):
        if paths:
            problems.append(f"{label} paths: {', '.join(map(repr, sorted(paths)))}")
    if problems:
        raise ValueError("\n".join(problems))


def _xml_fields(root, namespace, fields):
    for name in fields:
        nodes = root.findall(namespace + name)
        yield nodes[0].text if len(nodes) == 1 and len(nodes[0]) == 0 else None


def _validate_document(path, data, kind, artifact, version):
    try:
        if kind == "module":
            component = json.loads(data)["component"]
            matches = (
                component["group"], component["module"], component["version"]
            ) == (_GROUP, artifact, version)
        else:
            root = ElementTree.fromstring(data)
            if kind == "pom":
                namespace = _POM_NAMESPACE if root.tag.startswith(_POM_NAMESPACE) else ""
                matches = root.tag == namespace + "project" and tuple(
                    _xml_fields(root, namespace, ("groupId", "artifactId", "version"))
                ) == (_GROUP, artifact, version)
            else:
                matches = (
                    root.tag == "metadata"
                    and tuple(_xml_fields(root, "", ("groupId", "artifactId"))) == (_GROUP, artifact)
                    and len(root.findall("versioning")) == 1
                    and tuple(_xml_fields(root.find("versioning"), "", ("latest", "release")))
                    == (version, version)
                    and len(root.findall("versioning/versions")) == 1
                    and tuple(node.text for node in root.findall("versioning/versions/version"))
                    == (version,)
                )
    except (ElementTree.ParseError, LookupError, TypeError, ValueError, RecursionError) as error:
        raise ValueError(f"{path}: invalid {kind} document: {error}") from error
    if not matches:
        raise ValueError(f"{path}: expected {kind} coordinates {_GROUP}:{artifact}:{version}")


def validate_bundle(path, version, *, module=None):
    """Return all validated file bytes; raise ValueError for archive defects.

    The path may also be a seekable binary file. With module=None, require
    the complete aggregate. Otherwise require only the given module suffix.
    Cryptographic signature verification is separate.
    """
    modules = modules_for(version)
    if module is not None:
        if module not in modules:
            raise ValueError(f"Unknown module suffix for {version}: {module!r}")
        modules = (module,)
    expected, documents, checksums = _inventory(version, modules)
    try:
        with zipfile.ZipFile(path) as archive:
            _archive_entries(archive, expected, optimized(version))
            files = {}
            for entry in archive.infolist():
                name = entry.filename
                try:
                    data = archive.read(entry)
                except (zipfile.BadZipFile, EOFError, OSError, RuntimeError,
                        UnicodeError, lzma.LZMAError, zlib.error) as error:
                    raise ValueError(f"{name}: unreadable ZIP entry: {error}") from error
                if len(data) != entry.file_size:
                    raise ValueError(f"{name}: ZIP entry size does not match its directory record")
                if not entry.is_dir():
                    files[name] = data
    except (zipfile.BadZipFile, EOFError, OSError, UnicodeError) as error:
        raise ValueError(f"{path}: unreadable ZIP: {error}") from error

    for name, (target, algorithm) in checksums.items():
        digest = hashlib.new(algorithm, files[target], usedforsecurity=False).hexdigest()
        if files[name].strip().lower() != digest.encode("ascii"):
            raise ValueError(f"{name}: {algorithm} checksum does not match {target}")
    for name, (kind, artifact) in documents.items():
        _validate_document(name, files[name], kind, artifact, version)
    for name, data in files.items():
        if not name.endswith(".jar"):
            continue
        try:
            with zipfile.ZipFile(io.BytesIO(data)) as jar:
                if not any(not item.is_dir() for item in jar.infolist()) or jar.testzip() is not None:
                    raise ValueError("empty archive or bad CRC")
        except (zipfile.BadZipFile, EOFError, OSError, RuntimeError,
                ValueError, lzma.LZMAError, zlib.error) as error:
            raise ValueError(f"{name}: invalid JAR: {error}") from error
    return files
