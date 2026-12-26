"""Verified toolkit artifacts shared by the Java API and Spring metadata reports."""

import hashlib
import json
import re
from pathlib import Path
from xml.etree import ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
GROUP = "io.github.javaquasar"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def write(path, obj):
    path.write_text(json.dumps(obj, sort_keys=True, indent=2) + "\n", encoding="utf-8")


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
    new, digest = staged(repo, config["version"], ids, config.get("expectedDigest"))
    before = pom_graph(old, pins["version"], consumer=consumer)
    after = pom_graph(new, config["version"], consumer=consumer)
    return pins, old, new, digest, before, after
