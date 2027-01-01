"""Verified toolkit artifacts shared by the Java API and Spring metadata reports."""

import hashlib
import json
import re
import stat
from pathlib import Path
from xml.etree import ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
GROUP = "io.github.javaquasar"
ARTIFACTS = frozenset(f"hazelcast-toolkit-{name}" for name in (
    "core", "runtime", "scan-api", "scan-reflections", "metrics-spring", "spring-common",
    "spring-boot2", "spring-boot3", "spring-boot4", "test",
))
PAYLOADS = ("jar", "pom", "module")
CHECKSUMS = ("md5", "sha1", "sha256", "sha512")
# Keep in sync with SEMVER_PATTERN in validate-release-notes.mjs.
SEMVER_PATTERN = re.compile(
    r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)"
    r"(?:-[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?"
)


def is_final_version(version) -> bool:
    return (isinstance(version, str) and SEMVER_PATTERN.fullmatch(version) is not None
            and "-SNAPSHOT" not in version.upper())


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def write(path, obj):
    path.write_text(json.dumps(obj, sort_keys=True, indent=2) + "\n", encoding="utf-8")


def distinct(items):
    obj = {}
    for key, value in items:
        if key in obj:
            raise ValueError(f"Duplicate JSON key: {key}")
        obj[key] = value
    return obj


def staged(directory, version, ids, expected_digest=None):
    manifest = directory.parent / "consumer-manifest.json"
    digest = sha(manifest)
    if expected_digest is not None and digest != expected_digest:
        raise ValueError("Unexpected upstream manifest digest")
    files = {}
    for path in directory.rglob("*"):
        if path.is_symlink():
            raise ValueError(f"Unexpected symlink in staging: {path.name}")
        if path.is_file():
            files[path.relative_to(directory).as_posix()] = sha(path)
    if not files or files != read(manifest):
        raise ValueError("Staging inventory differs from manifest")
    if not re.fullmatch(r"\d+\.\d+\.\d+-SNAPSHOT", version):
        raise ValueError("Expected snapshot version")
    result = {}
    for filename in files:
        if not filename.endswith((".jar", ".pom", ".module")) or filename.endswith(("-sources.jar", "-javadoc.jar")):
            continue
        path = directory / filename
        artifact = path.parent.parent.name
        prefix = f"io/github/javaquasar/{artifact}/{version}/"
        stem = artifact + "-" + version.removesuffix("SNAPSHOT")
        if (artifact not in ids or not filename.startswith(prefix)
                or not re.fullmatch(re.escape(stem) + r"\d{8}\.\d{6}-\d+", path.stem)):
            raise ValueError(f"Unexpected artifact: {filename}")
        pair = result.setdefault(artifact, {})
        ext = path.suffix[1:]
        if ext in pair or any(p.stem != path.stem for p in pair.values()):
            raise ValueError(f"Duplicate or mixed snapshot: {artifact}")
        pair[ext] = path
    for artifact in ids:
        pair = result.get(artifact, {})
        if set(pair) != {"jar", "pom", "module"}:
            raise ValueError(f"Incomplete staged pair: {artifact}")
        # The producer's variant metadata binds the binary to the publication independently
        # of the subsequent staging manifest (which could inventory two swapped files).
        metadata = read(pair["module"])
        component = metadata["component"]
        variants = [v for v in metadata["variants"] if v["name"] == "apiElements"]
        if ((component["group"], component["module"], component["version"]) != (GROUP, artifact, version)
                or len(variants) != 1 or len(variants[0]["files"]) != 1):
            raise ValueError(f"Unexpected Gradle component: {artifact}")
        binary = variants[0]["files"][0]
        if binary["name"] != f"{artifact}-{version}.jar" or binary["sha256"] != sha(pair["jar"]):
            raise ValueError(f"Wrong API binary for {artifact}")
    return result, digest


def check_module_metadata(pairs, version):
    for name, pair in pairs.items():
        metadata = json.loads(pair["module"].read_bytes(), object_pairs_hook=distinct)
        component = metadata["component"]
        if tuple(component.get(key) for key in ("group", "module", "version")) != (GROUP, name, version):
            raise ValueError(f"Wrong Gradle coordinates for {name}")
        variants = {}
        for variant in metadata["variants"]:
            key = variant["name"]
            if key in variants or "available-at" in variant:
                raise ValueError(f"Duplicate or redirected Gradle variant: {name}:{key}")
            variants[key] = variant
            for kind in ("dependencies", "dependencyConstraints"):
                for dep in variant.get(kind, []):
                    if dep.get("group") == GROUP:
                        sibling, constraint = dep.get("module"), dep.get("version", {})
                        if sibling not in pairs or constraint != {"requires": version}:
                            raise ValueError(f"Invalid Gradle sibling {sibling}:{constraint} in {name}")
        filename = f"{name}-{version}.jar"
        digest = sha(pair["jar"])
        for key in ("apiElements", "runtimeElements"):
            files = variants.get(key, {}).get("files", [])
            if (len(files) != 1 or files[0].get("name") != filename or files[0].get("url") != filename
                    or files[0].get("sha256") != digest):
                raise ValueError(f"Wrong Gradle binary for {name}:{key}")


def _unlinked_stat(path):
    info = path.lstat()
    if (stat.S_ISLNK(info.st_mode)
            or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
            or (stat.S_ISREG(info.st_mode) and info.st_nlink > 1)):
        raise ValueError(f"Unexpected link in final inputs: {path}")
    return info


def _final_inventory(directory, allowed):
    if not stat.S_ISDIR(_unlinked_stat(directory).st_mode):
        raise ValueError("Expected a final repository directory")
    parents = {parent.as_posix() for name in allowed for parent in Path(name).parents}
    pending = [directory]
    files = {}
    while pending:
        for path in pending.pop().iterdir():
            relative = path.relative_to(directory).as_posix()
            mode = _unlinked_stat(path).st_mode
            if stat.S_ISDIR(mode) and relative in parents:
                pending.append(path)
            elif stat.S_ISREG(mode) and relative in allowed:
                files[relative] = sha(path)
            else:
                raise ValueError(f"Unexpected final repository entry: {relative}")
    return files


def _final_inputs(directory, version, ids, expected_digest):
    if not is_final_version(version):
        raise ValueError("Expected final version")
    if set(ids) != ARTIFACTS:
        raise ValueError("Wrong final publication inventory")
    if not isinstance(expected_digest, str) or not re.fullmatch(r"[0-9a-f]{64}", expected_digest):
        raise ValueError("Expected an independently supplied final manifest digest")
    manifest = directory.parent / "consumer-manifest.json"
    if not stat.S_ISREG(_unlinked_stat(manifest).st_mode):
        raise ValueError("Expected a regular final manifest file")
    contents = manifest.read_bytes()
    digest = hashlib.sha256(contents).hexdigest()
    if digest != expected_digest:
        raise ValueError("Unexpected upstream manifest digest")

    required = set()
    publications = set()
    metadata = set()
    pairs = {}
    for name in sorted(ARTIFACTS):
        root = f"io/github/javaquasar/{name}"
        stem = f"{root}/{version}/{name}-{version}"
        paths = {ext: f"{stem}.{ext}" for ext in PAYLOADS}
        required.update(paths.values())
        publications.update((*paths.values(), f"{stem}-sources.jar", f"{stem}-javadoc.jar"))
        metadata.add(f"{root}/maven-metadata.xml")
        pairs[name] = {ext: directory / path for ext, path in paths.items()}
    signatures = {f"{path}.asc": path for path in publications}
    plain = publications | metadata
    checksums = {f"{path}.{alg}": path for path in plain | signatures.keys() for alg in CHECKSUMS}
    files = _final_inventory(directory, plain | signatures.keys() | checksums.keys())
    if files != json.loads(contents, object_pairs_hook=distinct):
        raise ValueError("Final repository inventory differs from manifest")
    if missing := required - files.keys():
        raise ValueError(f"Incomplete final repository: {', '.join(sorted(missing))}")
    for sidecars in (signatures, checksums):
        for path in files.keys() & sidecars.keys():
            if sidecars[path] not in files:
                raise ValueError(f"Orphan final repository sidecar: {path}")
    pom_graph(pairs, version, consumer=True)
    check_module_metadata(pairs, version)
    return pairs, digest


def candidate_inputs(directory, version, ids, expected_digest=None, input_kind="snapshot"):
    """Read an explicit candidate lane; signed provenance is verified by the caller."""
    if input_kind == "snapshot":
        return staged(directory, version, ids, expected_digest)
    if input_kind in ("rehearsal", "signed"):
        return _final_inputs(directory, version, ids, expected_digest)
    raise ValueError(f"Unknown candidate input kind: {input_kind!r}")


def pom_graph(pairs, version, *, consumer=False):
    graph = {}
    for artifact, pair in pairs.items():
        root = ET.parse(pair["pom"]).getroot()
        def gav(node):
            return tuple(node.findtext("{*}" + key) for key in ("groupId", "artifactId", "version"))
        if gav(root) != (GROUP, artifact, version):
            raise ValueError(f"Wrong POM coordinates for {artifact}")
        deps = {} if consumer else []
        for dependency in root.findall("{*}dependencies/{*}dependency"):
            group, name, revision = gav(dependency)
            if group == GROUP:
                if revision != version or name not in pairs:
                    raise ValueError(f"Invalid sibling {name}:{revision} in {artifact}")
                scope = dependency.findtext("{*}scope", "compile")
                if consumer and (scope not in ("compile", "runtime")
                                 or dependency.findtext("{*}optional", "false") == "true"):
                    continue
                if not consumer:
                    deps.append(name)
                    continue
                if name in deps:
                    raise ValueError(f"Duplicate sibling dependency: {name}")
                excluded = set()
                for exclusion in dependency.findall("{*}exclusions/{*}exclusion"):
                    excluded_group, excluded_name, _ = gav(exclusion)
                    if excluded_group in (GROUP, "*"):
                        excluded.update(pairs if excluded_name == "*" else [excluded_name])
                deps[name] = excluded
        graph[artifact] = deps
    return graph


def published(modules, pins):
    old = {}
    for name in sorted(pins["artifacts"]):
        pair = {ext: Path(modules[name][ext]) for ext in ("jar", "pom")}
        for ext, path in pair.items():
            if sha(path) != pins["artifacts"][name][ext]:
                raise ValueError(f"Unverified baseline: {name}.{ext}")
        old[name] = pair
    return old


def verified_inputs(config, repo, *, consumer=False):
    pins = read(ROOT / "gradle/api-baseline.json")
    ids = set(pins["artifacts"])
    if config["group"] != GROUP or ids != set(config["modules"]) or len(ids) != 10:
        raise ValueError("Wrong publication inventory")
    old = published(config["modules"], pins)
    new, digest = candidate_inputs(repo, config["version"], ids, config.get("expectedDigest"),
                                   config.get("inputKind", "snapshot"))
    before = pom_graph(old, pins["version"], consumer=consumer)
    after = pom_graph(new, config["version"], consumer=consumer)
    return pins, old, new, digest, before, after
