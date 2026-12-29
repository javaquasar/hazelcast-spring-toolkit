"""Verify Maven's selected dependencies against the staged toolkit publication."""

import hashlib
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET
from zipfile import BadZipFile, ZipFile


TOOLKIT = "io.github.javaquasar"
BOOT = "org.springframework.boot"
HAZELCAST = "com.hazelcast"
LOGBACK = "ch.qos.logback"
SLF4J = "org.slf4j"
MICROMETER_CORE = ("io.micrometer", "micrometer-core")
JCACHE = ("javax.cache", "cache-api")
JCACHE_CLASS = re.compile(r"(?:META-INF/versions/[0-9]+/)?javax/cache/Cache(?:Manager)?\.class")
PROFILES = {
    "2": ("2.7.18", "1.7.36", "1.2.12", "1.9.17"),
    "3": ("3.5.7", "2.0.17", "1.5.20", "1.15.5"),
    "4": ("4.0.0", "2.0.17", "1.5.21", "1.16.0"),
}
SUPPORT = {"hazelcast-toolkit-" + name: scope for name, scope in (
    ("core", "compile"), ("metrics-spring", "compile"), ("runtime", "compile"),
    ("scan-api", "compile"), ("scan-reflections", "runtime"), ("spring-common", "compile"),
)}
MODULES = {*SUPPORT, "hazelcast-toolkit-test",
           *("hazelcast-toolkit-spring-boot" + boot for boot in PROFILES)}
TOKEN = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_.-]*")
SHA256 = re.compile(r"[0-9a-f]{64}")
BINDER = "org/slf4j/impl/StaticLoggerBinder.class"
PROVIDER = "META-INF/services/org.slf4j.spi.SLF4JServiceProvider"
MICROMETER_CLASS = re.compile(
    r"(?:META-INF/versions/[0-9]+/)?io/micrometer/core/instrument/(?:MeterRegistry|binder/MeterBinder)\.class"
)
# The Boot base starter, its logging stack, and the toolkit scanner closure.
MINIMAL_TRANSITIVES = {
    (group, artifact) for group, artifacts in {
        BOOT: ("spring-boot-starter-logging",),
        "org.springframework": ("spring-aop", "spring-beans", "spring-context", "spring-core", "spring-expression"),
        "org.apache.logging.log4j": ("log4j-api", "log4j-to-slf4j"),
        SLF4J: ("jul-to-slf4j",),
        "jakarta.annotation": ("jakarta.annotation-api",),
        "org.yaml": ("snakeyaml",),
        "org.reflections": ("reflections",),
        "org.javassist": ("javassist",),
        "com.google.code.findbugs": ("jsr305",),
    }.items() for artifact in artifacts
}
OPTIONAL_CLASSES = re.compile(
    r"(?:META-INF/versions/[0-9]+/)?(?:com/hazelcast/spring/.*|org/springframework/(?:web/.*|"
    r"boot/actuate/.*|cache/jcache/.*)|org/hibernate/.*|(?:javax|jakarta)/persistence/.*)\.class"
)


def _read(path):
    try:
        return path.read_bytes()
    except OSError as error:
        raise ValueError(f"Cannot read {path.name}") from error


def _hash(path):
    try:
        with path.open("rb") as stream:
            return hashlib.file_digest(stream, "sha256").hexdigest()
    except OSError as error:
        raise ValueError(f"Cannot hash {path.name}") from error


def _resolve(path):
    try:
        return path.resolve(strict=True)
    except (OSError, RuntimeError) as error:
        raise ValueError(f"Cannot resolve {path.name}") from error


def unique_pairs(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate JSON key: {key}")
        result[key] = value
    return result


def _snapshot(version):
    if not isinstance(version, str) or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+-SNAPSHOT", version):
        raise ValueError(f"Expected a toolkit SNAPSHOT version, got {version!r}")


def _location(group, artifact, version):
    return Path(*group.split("."), artifact, version)


def _payloads(repo, inventory, artifact, version):
    """Resolve unclassified files using the same snapshot metadata Maven reads."""
    location = _location(TOOLKIT, artifact, version)
    coordinate = f"{TOOLKIT}:{artifact}:{version}"
    metadata = location / "maven-metadata.xml"
    if metadata.as_posix() not in inventory:
        raise ValueError(f"{coordinate}: missing staged snapshot metadata")
    data = _read(repo / metadata)
    if hashlib.sha256(data).hexdigest() != inventory[metadata.as_posix()]:
        raise ValueError(f"{coordinate}: staged snapshot metadata differs from manifest")
    try:
        root = ET.fromstring(data)
    except ET.ParseError as error:
        raise ValueError(f"{coordinate}: invalid staged snapshot metadata") from error
    if (root.tag, root.findtext("groupId"), root.findtext("artifactId"), root.findtext("version")) != (
        "metadata", TOOLKIT, artifact, version
    ):
        raise ValueError(f"{coordinate}: staged snapshot metadata coordinate mismatch")

    payloads = {}
    for ext in ("pom", "jar"):
        entries = [
            item.findtext("value", "") for item in
            root.findall("versioning/snapshotVersions/snapshotVersion")
            if item.findtext("extension") == ext and not item.findtext("classifier")
        ]
        if len(entries) != 1 or not re.fullmatch(
            re.escape(version.removesuffix("SNAPSHOT")) + r"[0-9]{8}\.[0-9]{6}-[1-9][0-9]*",
            entries[0],
        ):
            raise ValueError(f"{coordinate}: invalid staged snapshot {ext} selection")
        payload = location / f"{artifact}-{entries[0]}.{ext}"
        if payload.as_posix() not in inventory:
            raise ValueError(f"{coordinate}: missing staged snapshot {payload.name}")
        payloads[ext] = payload
    return payloads


def verify_stage(repo: Path, manifest: Path, digest: str, version: str) -> dict:
    """Check the pinned manifest, exact staged file inventory and snapshot version."""
    raw = _read(manifest)
    if not isinstance(digest, str) or hashlib.sha256(raw).hexdigest() != digest.lower():
        raise ValueError("Staged manifest digest mismatch")
    _snapshot(version)
    try:
        inventory = json.loads(raw, object_pairs_hook=unique_pairs)
    except (UnicodeError, json.JSONDecodeError) as error:
        raise ValueError("Invalid staged manifest JSON") from error
    if not isinstance(inventory, dict) or not inventory:
        raise ValueError("Expected a non-empty staged manifest inventory")
    for name, value in inventory.items():
        parts = name.split("/")
        if (
            len(parts) not in (5, 6) or parts[:3] != TOOLKIT.split(".") or parts[3] not in MODULES
            or not TOKEN.fullmatch(parts[-1])
        ):
            raise ValueError(f"Unexpected staged manifest path: {name}")
        if len(parts) == 6 and parts[4] != version:
            raise ValueError(f"Expected staged version {version}, got {name}")
        if not isinstance(value, str) or not SHA256.fullmatch(value):
            raise ValueError(f"Invalid staged SHA-256: {name}")

    repo = _resolve(repo)
    if not repo.is_dir():
        raise ValueError("Expected a staged repository directory")
    seen = set()
    try:
        for path in repo.rglob("*"):
            name = path.relative_to(repo).as_posix()
            if _resolve(path) != path:
                raise ValueError(f"Aliased staged path: {name}")
            if path.is_dir():
                continue
            if not path.is_file() or name not in inventory:
                raise ValueError(f"Unexpected staged file: {name}")
            if _hash(path) != inventory[name]:
                raise ValueError(f"Staged file differs from manifest: {name}")
            seen.add(name)
    except OSError as error:
        raise ValueError("Cannot walk staged repository") from error
    if seen != inventory.keys():
        raise ValueError(f"Missing staged file: {min(inventory.keys() - seen)}")
    for artifact in sorted(MODULES):
        _payloads(repo, inventory, artifact, version)
    return inventory


def _children(node):
    children = node.get("children", [])
    if not isinstance(children, list) or any(not isinstance(child, dict) for child in children):
        raise ValueError("Invalid Maven dependency tree children")
    return children


def _selected(tree, *, minimal=False):
    if not isinstance(tree, dict):
        raise ValueError("Invalid Maven dependency tree root")
    selected = {}
    direct = set()
    todo = [(node, True) for node in reversed(_children(tree))]
    while todo:
        node, is_direct = todo.pop()
        # A non-verbose Maven tree lacks omitted nodes. Never guess from a duplicate.
        if node.get("omitted") is True or node.get("omitted") in ("conflict", "duplicate"):
            continue
        group, artifact, version = (node.get(field) for field in ("groupId", "artifactId", "version"))
        if (
            any(not isinstance(value, str) or not TOKEN.fullmatch(value)
                for value in (group, artifact, version))
            or any(not TOKEN.fullmatch(part) for part in group.split("."))
        ):
            raise ValueError(f"Invalid Maven dependency coordinate: {group}:{artifact}:{version}")
        gav = f"{group}:{artifact}:{version}"
        scope = node.get("scope")
        if node.get("type") != "jar" or node.get("classifier", "") != "" or scope not in ("compile", "runtime"):
            raise ValueError(f"{gav}: unexpected Maven type, classifier or scope {scope!r}")
        if minimal and node.get("optional", "false") not in (False, "false"):
            raise ValueError(f"{gav}: unexpected optional Maven dependency")
        key = group, artifact
        if key in selected:
            raise ValueError(f"{gav}: duplicate selected Maven artifact")
        selected[key] = version, scope
        if is_direct:
            direct.add(key)
        todo.extend((child, False) for child in reversed(_children(node)))
    return selected, direct


def selected_coordinates(tree):
    selected, _ = _selected(tree)
    return [f"{group}:{artifact}:{revision}" for (group, artifact), (revision, _) in selected.items()]


def _verify_selection(selected, direct, version, boot, *, with_core, l2=False, jcache=True, transitive_api=False,
                      adapter=False, minimal=False):
    starter = "hazelcast-toolkit-spring-boot" + boot
    expected_toolkit = {**SUPPORT, starter: "compile"}
    boot_version, slf4j, logback, micrometer_core = PROFILES[boot]
    required = {
        **{(TOOLKIT, artifact): (version, scope) for artifact, scope in expected_toolkit.items()},
        **{(BOOT, artifact): (boot_version, "compile") for artifact in (
            "spring-boot", "spring-boot-autoconfigure", "spring-boot-starter",
        )},
        (HAZELCAST, "hazelcast"): ("5.7.0", "compile"),
        (SLF4J, "slf4j-api"): (slf4j, "compile"),
        (LOGBACK, "logback-classic"): (logback, None),
        (LOGBACK, "logback-core"): (logback, None),
    }
    if not minimal:
        required[(HAZELCAST, "hazelcast-spring")] = ("5.7.0", "compile")
    support = ("org.springframework", "spring-context-support")
    if adapter:
        if boot != "3" or not jcache or not with_core or support not in direct:
            raise ValueError("Expected direct Boot 3 Spring JCache adapter dependency")
        context = ("org.springframework", "spring-context")
        if context not in selected:
            raise ValueError("Missing Spring context for the JCache adapter")
        required[support] = (selected[context][0], "compile")
    elif support in selected:
        raise ValueError("Unexpected Spring JCache adapter dependency")
    if transitive_api:
        if boot != "3" or not jcache or JCACHE in direct:
            raise ValueError("Expected transitive Boot 3 JCache API")
        required[JCACHE] = ("1.1.1", "runtime")
    elif jcache:
        required[JCACHE] = ("1.1.1", "compile")
    elif JCACHE in selected:
        raise ValueError("Unexpected JCache API in no-JCache graph")
    if boot != "2":
        for name in ("micrometer-observation", "micrometer-commons"):
            required[("io.micrometer", name)] = (micrometer_core, "compile")
    javax = ("javax.persistence", "javax.persistence-api")
    jakarta = ("jakarta.persistence", "jakarta.persistence-api")
    hibernate = (BOOT, "spring-boot-hibernate")
    orm = ("org.hibernate.orm", "hibernate-core")
    if l2:
        if boot == "2":
            required[javax] = ("2.2", "compile")
        else:
            required[jakarta] = ("3.1.0" if boot == "3" else "3.2.0", "compile")
        if boot == "4":
            required[hibernate] = ("4.0.0", "compile")
            required[orm] = ("7.1.8.Final", "compile")
    for key in (javax, jakarta, hibernate, orm):
        if key in selected and key not in required:
            raise ValueError(f"Unexpected persistence dependency: {':'.join(key)}")
    if with_core:
        required[MICROMETER_CORE] = micrometer_core, "compile"
    elif MICROMETER_CORE in selected:
        revision, _ = selected[MICROMETER_CORE]
        raise ValueError(f"Unexpected Micrometer core in no-core graph: {':'.join(MICROMETER_CORE)}:{revision}")
    for (group, artifact), (selected_version, _) in selected.items():
        if group == TOOLKIT and (artifact not in expected_toolkit or ((group, artifact) in direct and artifact != starter)):
            raise ValueError(f"{group}:{artifact}:{selected_version}: unexpected toolkit module or direct dependency")
        if group == BOOT and selected_version != boot_version:
            raise ValueError(f"{group}:{artifact}:{selected_version}: expected Boot {boot_version}")
        if group != TOOLKIT and selected_version.endswith("-SNAPSHOT"):
            raise ValueError(f"{group}:{artifact}:{selected_version}: unexpected external snapshot")
    if minimal:
        expected_direct = {(TOOLKIT, starter), (BOOT, "spring-boot-starter"), (HAZELCAST, "hazelcast")}
        if direct != expected_direct:
            raise ValueError(f"Unexpected minimal Maven direct dependencies: {sorted(direct ^ expected_direct)}")
        logging = {("commons-logging", "commons-logging"), ("org.jspecify", "jspecify")} if boot == "4" else {
            ("org.springframework", "spring-jcl")}
        extras = selected.keys() - required.keys() - MINIMAL_TRANSITIVES - logging
        if extras:
            raise ValueError(f"Unexpected minimal Maven dependencies: {sorted(extras)}")
    for (group, artifact), (expected_version, expected_scope) in required.items():
        if (group, artifact) not in selected:
            raise ValueError(f"Missing selected Maven artifact: {group}:{artifact}:{expected_version}")
        actual_version, scope = selected[group, artifact]
        if actual_version != expected_version or (expected_scope and scope != expected_scope):
            raise ValueError(
                f"{group}:{artifact}:{actual_version} ({scope}): "
                f"expected {expected_version} ({expected_scope or 'compile/runtime'})"
            )
    if not minimal:
        for key in ((TOOLKIT, starter), (HAZELCAST, "hazelcast"), (HAZELCAST, "hazelcast-spring")):
            if key not in direct:
                raise ValueError(f"{':'.join(key)}: expected a direct Maven dependency")


def _classpath(paths, allowed, label):
    result = {}
    for path in paths:
        path = path.absolute()
        key = allowed.get(path)
        if key is None:
            raise ValueError(f"{label} classpath: unexpected origin {path.name}")
        if key in result:
            raise ValueError(f"{label} classpath: duplicate {':'.join(key)} at {path.name}")
        if _resolve(path) != path or not path.is_file():
            raise ValueError(f"{label} classpath: invalid origin {path.name}")
        result[key] = path
    return result


def _pom_hash(directory, names, expected, gav):
    try:
        paths = sorted(directory.glob("*.pom"))
    except OSError as error:
        raise ValueError(f"{gav}: cannot inspect cached snapshot poms") from error
    found = False
    for path in paths:
        if path.name not in names:
            raise ValueError(f"{gav}: unexpected cached snapshot pom {path.name}")
        if _resolve(path) != path or not path.is_file() or _hash(path) != expected:
            raise ValueError(f"{gav}: cached {path.name} differs from staged pom")
        found = True
    if not found:
        raise ValueError(f"{gav}: no cached snapshot pom")
    return expected


def _verify_jar(path, key, gav, boot, *, with_core, jcache, minimal):
    try:
        with ZipFile(path) as archive:
            markers = set(archive.namelist())
            if minimal and "META-INF/MANIFEST.MF" in markers:
                manifest = archive.read("META-INF/MANIFEST.MF")
                if re.search(rb"(?:^|[\r\n])Class-Path:", manifest, re.I):
                    raise ValueError(f"{gav}: unexpected manifest Class-Path in minimal JAR")
    except (BadZipFile, OSError) as error:
        raise ValueError(f"{gav}: unreadable runtime jar {path.name}") from error
    if not jcache:
        embedded = min((name for name in markers if JCACHE_CLASS.fullmatch(name)), default=None)
        if embedded is not None:
            raise ValueError(f"{gav}: Unexpected JCache class in no-JCache JAR: {embedded}")
    if minimal:
        embedded = min((name for name in markers if OPTIONAL_CLASSES.fullmatch(name)), default=None)
        if embedded is not None:
            raise ValueError(f"{gav}: unexpected optional class in minimal JAR: {embedded}")
    if not with_core:
        embedded = min((name for name in markers if MICROMETER_CLASS.fullmatch(name)), default=None)
        if embedded is not None:
            raise ValueError(f"{gav}: unexpected Micrometer core class in no-core JAR: {embedded}")
        if not minimal:
            return
    binder = BINDER in markers or any(
        name.startswith("META-INF/versions/") and name.endswith("/" + BINDER) for name in markers
    )
    service = PROVIDER in markers
    if key == (LOGBACK, "logback-classic"):
        if (binder, service) != (boot == "2", boot != "2"):
            raise ValueError(f"Unexpected SLF4J provider markers in {gav}")
    elif binder or service:
        raise ValueError(f"Unexpected SLF4J provider in {gav}")


def verify_graph(
    repo: Path, inventory: dict, cache: Path, version: str, boot: str, tree: dict,
    compile_cp: list[Path], runtime_cp: list[Path], *, with_core: bool, l2: bool = False,
    jcache: bool = True, transitive_api: bool = False, adapter: bool = False, minimal: bool = False,
) -> tuple[dict[str, Path], list[dict]]:
    """Return canonical runtime origins and path-free evidence in classpath order."""
    _snapshot(version)
    if boot not in PROFILES:
        raise ValueError(f"Unexpected Boot profile: {boot}")
    if minimal:
        if with_core or l2 or adapter:
            raise ValueError("Minimal Maven fixture cannot enable optional integrations")
        jcache = transitive_api = boot == "3"
    selected, direct = _selected(tree, minimal=minimal)
    _verify_selection(selected, direct, version, boot, with_core=with_core, l2=l2, jcache=jcache,
                      transitive_api=transitive_api, adapter=adapter, minimal=minimal)
    repo, cache = _resolve(repo), _resolve(cache)
    if not repo.is_dir() or not cache.is_dir() or cache.is_relative_to(repo) or repo.is_relative_to(cache):
        raise ValueError("Expected separate stage and private Maven cache directories")

    allowed = {}
    staged = {}
    for key, (revision, _) in selected.items():
        group, artifact = key
        directory = cache / _location(group, artifact, revision)
        allowed[directory / f"{artifact}-{revision}.jar"] = key
        if group == TOOLKIT:
            payloads = _payloads(repo, inventory, artifact, version)
            allowed[directory / payloads["jar"].name] = key
            staged[key] = payloads, directory
    compile_paths = _classpath(
        compile_cp, {p: key for p, key in allowed.items() if selected[key][1] == "compile"}, "compile"
    )
    runtime_paths = _classpath(runtime_cp, allowed, "runtime")
    for key, (revision, scope) in selected.items():
        gav = f"{':'.join(key)}:{revision}"
        if key not in runtime_paths:
            raise ValueError(f"Missing from runtime classpath: {gav}")
        if scope == "compile" and key not in compile_paths:
            raise ValueError(f"Missing from compile classpath: {gav}")
        if scope == "compile" and compile_paths[key] != runtime_paths[key]:
            raise ValueError(f"{gav}: different compile and runtime classpath origins")

    origins = {}
    report = []
    for key, path in runtime_paths.items():
        group, artifact = key
        revision, scope = selected[key]
        gav = f"{group}:{artifact}:{revision}"
        if artifact in origins:
            raise ValueError(f"{gav}: ambiguous runtime origin for artifactId {artifact}")
        row = {"gav": gav, "scope": scope, "sha256": _hash(path)}
        if key in staged:
            payloads, directory = staged[key]
            if row["sha256"] != inventory[payloads["jar"].as_posix()]:
                raise ValueError(f"{gav}: cached {path.name} differs from staged jar")
            row["pom_sha256"] = _pom_hash(
                directory, {f"{artifact}-{revision}.pom", payloads["pom"].name},
                inventory[payloads["pom"].as_posix()], gav,
            )
        # Every compile JAR was checked above to have an identical runtime origin.
        _verify_jar(path, key, gav, boot, with_core=with_core, jcache=jcache and (not minimal or key == JCACHE),
                    minimal=minimal)
        origins[artifact] = path
        report.append(row)
    return origins, report
