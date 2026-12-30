"""Isolated Java 17 caller evidence for the 0.17.0 upgrade rehearsal."""

import hashlib
import json
import os
from pathlib import Path
import re
import uuid
from zipfile import ZipFile, ZipInfo


HERE = Path(__file__).resolve().parent
GROUP = "io.github.javaquasar"
TOOLKIT = GROUP + ":hazelcast-toolkit-"
PACKAGE = "upgrade.callers."
METRICS = GROUP + ".hazelcast.toolkit.metrics.spring."
COMBINED = METRICS + "HazelcastNearCacheMetricsBinder"
IMAP = METRICS + "HazelcastIMapNearCacheMetricsBinder"
C = "Ljavax/cache/CacheManager;"
H = "Lcom/hazelcast/core/HazelcastInstance;"
L = "Ljava/util/List;"
S = "Ljava/lang/String;"
LEGACY = ("LegacyTwo", "LegacyFour")
NEW = ("TaggedCombined", "IMapThree", "TaggedIMap")
SCANNER = "ScannerCaller"
CASES = {
    "LegacyTwo": (COMBINED, f"({C}{H})V"),
    "LegacyFour": (COMBINED, f"({C}{H}{L}{L})V"),
    "TaggedCombined": (COMBINED, f"({C}{H}{L}{L}{S})V"),
    "IMapThree": (IMAP, f"({H}{L}{L})V"),
    "TaggedIMap": (IMAP, f"({H}{L}{L}{S})V"),
}
TAGGED = {"TaggedCombined", "TaggedIMap"}
SITE_OPS = {"direct": "invokespecial", "reference": "REF_newInvokeSpecial",
            "literalNulls": "invokespecial", "typedNulls": "invokespecial"}
COMPILE_STAMP = "META-INF/upgrade-caller-compile"
JDK_LOCALE = ("-J-Duser.language=en", "-J-Duser.country=US")
SOURCE_FLAGS = ("--release", "17", "-parameters", "-proc:none", "-encoding", "UTF-8", "-XDrawDiagnostics")
HEX = re.compile(r"[0-9a-f]{64}")
RUN = re.compile(r"[0-9a-f]{32}")
OUTER_RUN = re.compile(r"(?:[0-9a-f]{32}|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})")


def _require(ok, reason):
    if not ok:
        raise ValueError(reason)


def _keys(value, names, reason):
    _require(isinstance(value, dict) and value.keys() == set(names), reason)


def _matches(pattern, value):
    return isinstance(value, str) and re.fullmatch(pattern, value) is not None


def _sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fingerprint(value):
    """Canonical digest of a report object (including the module -> [version, SHA] graph)."""
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode("ascii")).hexdigest()


def _sources(case):
    return [HERE / "callers" / (name + ".java") for name in ("Evidence", case)] + (
        [HERE / "scanner/java/upgrade/scanner" / (name + ".java") for name in ("ScannerExample", "ScannerTypes")]
        if case == SCANNER else [HERE / "callers/Probe.java"])


def _source_hashes(case):
    return {p.name: _sha(p) for p in _sources(case)}


def _classes(case):
    if case == SCANNER:
        return {PACKAGE + case, PACKAGE + "Evidence", *(
            "upgrade.scanner." + s for s in ("ScannerExample", "ScannerTypes", "ScannerTypes$ReflectiveValue",
                                            "ScannerTypes$ExplicitValue", "ScannerTypes$ExplicitValueSerializer"))}
    return {PACKAGE + case, PACKAGE + "Evidence", PACKAGE + "Probe", *(
        PACKAGE + "Probe$" + s for s in ("Fixture", "Combined", "TaggedCombined", "MapOnly", "TaggedMapOnly"))}


def _expected_targets(case):
    if case == SCANNER:
        return {"main": ["invokestatic", "upgrade.scanner.ScannerExample", "verify", "()V"]}
    owner, descriptor = CASES[case]
    return {site: [op, owner, "<init>", descriptor] for site, op in SITE_OPS.items()}


def _targets(disassembly):
    """Read instructions and resolve the constructor handle of each actually used bootstrap."""
    code, _, bootstrap = disassembly.partition("\nBootstrapMethods:\n")
    bootstraps = {}
    current = None
    for line in bootstrap.splitlines():
        entry = re.fullmatch(r"  (\d+): #\d+ (.*)", line)
        if entry:
            current = int(entry[1])
            _require(current not in bootstraps, "Duplicate javap bootstrap")
            bootstraps[current] = (entry[2], [])
        elif current is not None and (argument := re.fullmatch(r"      #\d+ (.*)", line)):
            bootstraps[current][1].append(argument[1])
        elif line and not line.startswith(" "):
            break

    actual = {}

    def add(site, opcode, owner, method, descriptor):
        _require(site is not None and site not in actual, "Duplicate or unassigned constructor target")
        actual[site] = [opcode, owner.replace("/", "."), method, descriptor]

    site = None
    for line in code.partition("\n{\n")[2].splitlines():
        if declaration := re.fullmatch(r"  \S.*? ([\w.$<>]+)\([^)]*\).*;", line):
            site = declaration[1]
        if invoke := re.fullmatch(r'\s*\d+:\s+(invokespecial|invokestatic)\s+#\d+\s+// Method '
                                 r'([^ .]+)\.(?:"(<init>)"|(\w+)):(\S+)', line):
            op, owner, constructor, method, descriptor = invoke.groups()
            dotted = owner.replace("/", ".")
            if (constructor and dotted.startswith(METRICS)) or dotted == "upgrade.scanner.ScannerExample":
                add(site, op, owner, constructor or method, descriptor)
        if dynamic := re.fullmatch(r"\s*\d+:\s+invokedynamic\s+#\d+,\s+0\s+// InvokeDynamic #(\d+):.*", line):
            _require(int(dynamic[1]) in bootstraps, "Missing javap bootstrap for invokedynamic")
            factory, arguments = bootstraps[int(dynamic[1])]
            for arg in arguments:
                if handle := re.fullmatch(r'(REF_\w+) ([^ .]+)\."<init>":(\S+)', arg):
                    op, owner, descriptor = handle.groups()
                    if owner.replace("/", ".").startswith(METRICS):
                        _require(factory.startswith("REF_invokeStatic java/lang/invoke/LambdaMetafactory.metafactory:")
                                 and len(arguments) == 3 and arg == arguments[1], "Unexpected constructor bootstrap")
                        add(site, op, owner, "<init>", descriptor)
    return actual


def _expected_negative(case):
    if case == "TaggedCombined":
        return {site: "compiler.err.prob.found.req" if site == "reference" else "compiler.err.cant.apply.symbols"
                for site in SITE_OPS}
    return dict(importType="compiler.err.cant.resolve.location", useType="compiler.err.cant.resolve.location")


def _negative_diagnostics(case, result):
    message = "Expected only javac diagnostics for the missing " + (
        "combined constructor" if case == "TaggedCombined" else "IMap binder type")
    lines = result.stderr.splitlines()
    _require(result.returncode == 1 and not result.stdout and len(lines) > 1 and
             lines[-1] == f"{len(lines) - 1} errors", message)
    actual = {}
    locations = set()
    _, source, _ = _sources(case)
    sites = {}
    if case == "TaggedCombined":
        site = None
        for number, line in enumerate(source.read_text(encoding="utf-8").splitlines(), 1):
            if match := re.search(r"\b(direct|reference|literalNulls|typedNulls)\(", line):
                site = match[1]
            if "new HazelcastNearCacheMetricsBinder(" in line or "HazelcastNearCacheMetricsBinder::new" in line:
                sites[number] = site
    for line in lines[:-1]:
        match = re.fullmatch(r"([\w]+\.java):(\d+):(\d+): (compiler\.err\.[\w.]+): (.*)", line)
        _require(match is not None and match[1] == source.name, message)
        _, number, column, code, detail = match.groups()
        _require((number, column) not in locations, message)
        locations.add((number, column))
        if case == "TaggedCombined":
            site = sites.get(int(number))
            prefix = "kindname.constructor, HazelcastNearCacheMetricsBinder, "
            if site == "reference":
                prefix = "(compiler.misc.invalid.mref: kindname.constructor, (compiler.misc.cant.apply.symbols: " + prefix
            signature = ("compiler.misc.type.null," * 4 + "compiler.misc.type.null" if site == "literalNulls" else
                         "javax.cache.CacheManager,com.hazelcast.core.HazelcastInstance,java.util.List<java.lang.String>,"
                         "java.util.List<java.lang.String>,java.lang.String")
            _require(site is not None and site not in actual and detail.startswith(prefix + signature + ",{")
                     and detail.count("compiler.misc.arg.length.mismatch") == 2, message)
        else:
            prefix = "kindname.class, HazelcastIMapNearCacheMetricsBinder, , , (compiler.misc.location: "
            site = {prefix + f"kindname.package, {METRICS[:-1]}, null)": "importType",
                    prefix + f"kindname.class, {PACKAGE + case}, null)": "useType"}.get(detail)
            _require(site is not None, message)
        _require(code == _expected_negative(case)[site], message)
        actual[site] = code
    _require(actual == _expected_negative(case), message)
    return actual


def _origin_modules(case):
    own = {PACKAGE + case, PACKAGE + "Evidence"}
    if case == SCANNER:
        anchor = GROUP + ".hazelcast.toolkit."
        return {**{name: "caller" for name in own | {n for n in _classes(case) if n.startswith("upgrade.scanner.")
                                                     and n != "upgrade.scanner.ScannerTypes"}},
                anchor + "annotation.HzCompact": TOOLKIT + "core",
                anchor + "hazelcast.compact.CompactClientConfigSupport": TOOLKIT + "runtime",
                anchor + "scan.api.ClassScanner": TOOLKIT + "scan-api",
                **{anchor + "scan.reflections." + name: TOOLKIT + "scan-reflections" for name in (
                    "ReflectionsClassScanner", "compat.CompactClassesScanner", "compat.CompactScanResult")},
                "com.hazelcast.config.SerializationConfig": "com.hazelcast:hazelcast",
                "org.reflections.Reflections": "org.reflections:reflections"}
    return {**{name: "caller" for name in own | {PACKAGE + "Probe"}},
            CASES[case][0]: TOOLKIT + "metrics-spring",
            **{"com.hazelcast." + name: "com.hazelcast:hazelcast"
               for name in ("core.HazelcastInstance", "map.IMap", "nearcache.NearCacheStats")},
            **{"io.micrometer.core.instrument." + name: "io.micrometer:micrometer-core"
               for name in ("binder.MeterBinder", "simple.SimpleMeterRegistry")},
            "javax.cache.CacheManager": "javax.cache:cache-api",
            "org.springframework.beans.factory.DisposableBean": "org.springframework:spring-beans",
            "org.springframework.util.PatternMatchUtils": "org.springframework:spring-core"}


def _expected_observations(case):
    if case == SCANNER:
        return {"scanner." + name: "verified" for name in ("legacySplit", "annotatedDiscovery", "registrations")}
    tagged = case in TAGGED
    full = case == "LegacyTwo"
    values = dict(maps="orders-keep,orders-skip,other" if full else "orders-keep", kind="imap",
                  client="west-1" if tagged else "untagged", meters="24" if full else "8", enabled="1.0",
                  hits="7.0,11.0", remaining="upgrade.application", listeners="1,1")
    if tagged:
        values.update(nullAlias="IllegalArgumentException", malformedAlias="IllegalArgumentException")
    return {path + "." + key: value for path in ("direct", "reference") for key, value in values.items()}


def _classpath(paths):
    _require(all(os.pathsep not in str(path) for path in paths), "Invalid caller classpath entry")
    return os.pathsep.join(map(str, paths))


def _external(graph):
    return {name: data for name, data in graph.items() if not name.startswith(GROUP + ":")}


def _compile_stamp(compile_info, caller):
    return fingerprint({"compile": compile_info, "caller": caller})


def _rows(path):
    rows = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        key, sep, value = line.partition("=")
        _require(sep and key and key not in rows, "Malformed or duplicate caller result")
        rows[key] = value
    return rows


class _Rehearsal:
    def __init__(self, config, work, env, execute, files, graphs):
        self.config, self.work, self.env, self.execute = config, work, env, execute
        self.files, self.graphs = files, graphs
        self.inputs = {lane: fingerprint(graph) for lane, graph in graphs.items()}
        self.externals = fingerprint(_external(graphs["baseline"]))

    def tool(self, tool, args, work, locale=()):
        return self.execute(self.config["jdk"], tool, args, work, self.env, launcher_args=locale,
                            capture_output=True, encoding="utf-8", errors="replace")

    def libraries(self, lane):
        return [self.files[lane][name] for name in sorted(self.files[lane])]

    def compile(self, case, lane, reject=False):
        run = uuid.uuid4().hex
        work = self.work / run
        classes = work / "classes"
        classes.mkdir(parents=True)
        sources = _sources(case)
        hashes = _source_hashes(case)
        # Compile the exact bytes that were hashed, from a private fresh directory.
        for source in sources:
            (work / source.name).write_bytes(source.read_bytes())
            _require(_sha(work / source.name) == hashes[source.name], "Source changed before caller compilation")
        info = dict(boot=self.config["boot"], case=case, lane=lane, run=run, release="17", sources=hashes,
                    outerRun=self.config["run"], inputs=self.inputs[lane], externals=self.externals)
        result = self.tool("javac", [*SOURCE_FLAGS, "-d", classes, "-cp", _classpath(self.libraries(lane)),
                                    *(p.name for p in sources)], work, JDK_LOCALE)
        if reject:
            return dict(compile=info, diagnostics=_negative_diagnostics(case, result))
        _require(result.returncode == 0, f"Caller compilation failed: {case} ({lane})")
        paths = sorted(classes.rglob("*.class"))
        actual = {".".join(p.relative_to(classes).with_suffix("").parts): _sha(p) for p in paths}
        _keys(actual, _classes(case), f"Unexpected class inventory: {case}")
        caller = fingerprint(actual)
        jar = work / "caller.jar"
        with ZipFile(jar, "x") as archive:
            # Reflections discovers the scanner package through its directory entries.
            for path in sorted(classes.rglob("*")):
                name = path.relative_to(classes).as_posix()
                if path.is_dir():
                    archive.writestr(ZipInfo(name + "/"), b"")
                else:
                    archive.writestr(ZipInfo(name), path.read_bytes())
            archive.writestr(ZipInfo(COMPILE_STAMP), _compile_stamp(info, caller))
        digest = _sha(jar)
        # The javap executable does not expand the runner's @argument files; java does.
        listing = self.tool("java", ["-Duser.language=en", "-Duser.country=US", "-m",
                                     "jdk.jdeps/com.sun.tools.javap.Main", "-cp", jar, "-c", "-s", "-v", "-p",
                                     PACKAGE + case], work)
        _require(listing.returncode == 0, f"Cannot inspect caller bytecode: {case}")
        targets = _targets(listing.stdout)
        _require(targets == _expected_targets(case), f"Unexpected constructor or scanner targets: {case} ({lane})")
        return jar, dict(compile=info, classes=actual, caller=caller, archive=digest, targets=targets)

    def launch(self, built, lane):
        jar, evidence = built
        case = evidence["compile"]["case"]
        _require(_sha(jar) == evidence["archive"], "Changed caller archive before launch")
        run = uuid.uuid4().hex
        work = self.work / run
        work.mkdir()
        result = work / "result.txt"
        process = self.tool("java", ["-cp", _classpath([jar, *self.libraries(lane)]),
                                     PACKAGE + case, run, result], work)
        if process.returncode != 0:
            detail = next((line for line in process.stderr.splitlines() if line.startswith("Exception in thread")), "")
            # Exception messages can carry machine paths; only surface the exception type.
            kind = re.match(r'Exception in thread "[^"]+" ([\w.$]+)', detail)
            raise ValueError(f"Caller runtime failed: {case} ({lane})" + (f": {kind[1]}" if kind else ""))
        _require(result.is_file() and _sha(jar) == evidence["archive"], "Missing result or changed caller archive")
        rows = _rows(result)
        _require(rows.pop("run", None) == run, "Missing or replayed caller launch nonce")
        stamp = rows.pop("compileStamp", None)
        _require(stamp == _compile_stamp(evidence["compile"], evidence["caller"]), "Wrong caller compilation stamp")
        origins = {}
        for name, module in _origin_modules(case).items():
            value = rows.pop("origin." + name, None)
            _require(value is not None, f"Missing observed caller origin: {name}")
            expected = jar if module == "caller" else self.files[lane][module]
            observed = Path(value).resolve(strict=True)
            _require(observed == expected.resolve(strict=True), f"Wrong observed caller origin: {name} ({lane})")
            version, digest = (None, evidence["archive"]) if module == "caller" else self.graphs[lane][module]
            _require(_sha(observed) == digest, f"Changed observed caller origin: {module}")
            origins[name] = [module, version, digest]
        _require(rows == _expected_observations(case), f"Unexpected caller observations: {case} ({lane})")
        return {**evidence, "runtime": dict(lane=lane, run=run, inputs=self.inputs[lane], externals=self.externals,
                                           compileStamp=stamp, origins=origins, observations=rows)}


def _verify_files(files, graph):
    _keys(files, graph, "Unexpected caller dependency inventory")
    for name, path in files.items():
        _require(_sha(path) == graph[name][1], f"Changed caller dependency: {name}")


def _check_context(boot, run, before, after):
    _require(boot in ("2", "3", "4"), "Unexpected Boot line for callers")
    _require(_matches(OUTER_RUN, run), "Invalid outer caller run")
    _require(before.keys() == after.keys() and before != after and _external(before) == _external(after),
             "Mixed or unchanged caller graphs")


def rehearse(config, work, env, baseline, candidate, before, after, execute):
    """Check real Java callers with the already verified upgrade inputs; return path-free evidence."""
    boot = config["boot"]
    _check_context(boot, config["run"], before, after)
    _verify_files(baseline, before)
    _verify_files(candidate, after)
    run = _Rehearsal(config, work / "callers", env, execute, dict(baseline=baseline, candidate=candidate),
                     dict(baseline=before, candidate=after))
    evidence = {lane: {} for lane in ("control", "unchanged", "rebuilt", "new", "negative")}
    for case in LEGACY:
        old = run.compile(case, "baseline")
        evidence["control"][case] = run.launch(old, "baseline")
        evidence["unchanged"][case] = run.launch(old, "candidate")
        evidence["rebuilt"][case] = run.launch(run.compile(case, "candidate"), "candidate")
    for case in NEW:
        evidence["new"][case] = run.launch(run.compile(case, "candidate"), "candidate")
        evidence["negative"][case] = run.compile(case, "baseline", reject=True)
    if boot == "3":
        evidence["scanner"] = {SCANNER: run.launch(run.compile(SCANNER, "candidate"), "candidate")}
    _verify_files(baseline, before)
    _verify_files(candidate, after)
    return evidence


def validate(evidence, boot, run, before, after):
    """Reject incomplete, inconsistent or replayed caller evidence for this Boot line."""
    _check_context(boot, run, before, after)
    graphs = dict(baseline=before, candidate=after)
    fingerprints = {side: fingerprint(graph) for side, graph in graphs.items()}
    external_inputs = fingerprint(_external(before))
    cases = dict(control=LEGACY, unchanged=LEGACY, rebuilt=LEGACY, new=NEW, negative=NEW)
    if boot == "3":
        cases["scanner"] = (SCANNER,)
    _keys(evidence, cases, "Wrong caller lane set")
    for lane, names in cases.items():
        _keys(evidence[lane], names, f"Wrong caller case set: {lane}")

    pins = json.loads((HERE.parents[1] / "gradle/api-baseline.json").read_text(encoding="utf-8"))["artifacts"]
    ids, archives = set(), set()
    versions = {"baseline": set(), "candidate": set()}

    def unique(value, seen, pattern, subject):
        _require(_matches(pattern, value) and value not in seen, f"Invalid or replayed {subject}")
        seen.add(value)

    def inputs(record, side):
        _require(record["inputs"] == fingerprints[side], "Wrong caller graph inputs")
        _require(record["externals"] == external_inputs, "Wrong caller external inputs")

    for lane, names in cases.items():
        runtime_side = "baseline" if lane == "control" else "candidate"
        compile_side = "baseline" if lane in ("control", "unchanged", "negative") else "candidate"
        for case in names:
            record = evidence[lane][case]
            if lane == "negative":
                _keys(record, {"compile", "diagnostics"}, "Invalid caller negative evidence")
            else:
                _keys(record, {"compile", "classes", "caller", "archive", "targets", "runtime"}, "Invalid caller evidence")
            compile_info = record["compile"]
            _keys(compile_info, {"boot", "case", "lane", "run", "outerRun", "release", "sources", "inputs", "externals"},
                  "Invalid caller compile evidence")
            _require(compile_info["outerRun"] == run, "Wrong outer caller run")
            _require(compile_info["boot"] == boot and compile_info["case"] == case and
                     compile_info["lane"] == compile_side and compile_info["release"] == "17", "Wrong caller compilation lane")
            _require(compile_info["sources"] == _source_hashes(case), f"Changed caller source: {case}")
            inputs(compile_info, compile_side)
            if lane != "unchanged":
                unique(compile_info["run"], ids, RUN, "caller compilation nonce")
            if lane == "negative":
                _require(record["diagnostics"] == _expected_negative(case), f"Wrong compiler rejection: {case}")
                continue

            _keys(record["classes"], _classes(case), f"Wrong caller class set: {case}")
            _require(all(_matches(HEX, value) for value in record["classes"].values()) and
                     record["caller"] == fingerprint(record["classes"]), f"Wrong caller class digest: {case}")
            _require(record["targets"] == _expected_targets(case), f"Wrong call targets: {case}")
            if lane == "unchanged":
                control = evidence["control"][case]
                _require(all(record[key] == control[key] for key in record if key != "runtime"),
                         f"Unchanged caller did not reuse the baseline compilation: {case}")
            else:
                unique(record["archive"], archives, HEX, "caller archive")

            runtime = record["runtime"]
            _keys(runtime, {"lane", "run", "inputs", "externals", "compileStamp", "origins", "observations"},
                  "Invalid caller runtime evidence")
            _require(runtime["lane"] == runtime_side, "Wrong caller runtime lane")
            unique(runtime["run"], ids, RUN, "caller launch nonce")
            inputs(runtime, runtime_side)
            _require(runtime["compileStamp"] == _compile_stamp(compile_info, record["caller"]),
                     "Wrong caller compilation stamp")
            _require(runtime["observations"] == _expected_observations(case), f"Wrong caller runtime observations: {case}")
            expected = _origin_modules(case)
            _keys(runtime["origins"], expected, f"Missing or extra caller origins: {case}")
            for name, module in expected.items():
                origin = runtime["origins"][name]
                _require(isinstance(origin, list) and len(origin) == 3 and origin[0] == module and
                         _matches(HEX, origin[2]), f"Invalid caller origin: {name}")
                if module == "caller":
                    _require(origin == [module, None, record["archive"]], f"Wrong caller archive origin: {name}")
                    continue
                version = origin[1]
                _require(_matches(r"[A-Za-z0-9][A-Za-z0-9.+_-]*", version), f"Invalid origin version: {module}")
                _require(origin[1:] == graphs[runtime_side].get(module), f"Wrong caller graph origin: {module}")
                if module.startswith(TOOLKIT):
                    versions[runtime_side].add(version)
                    if runtime_side == "baseline":
                        _require(version == "0.17.0" and origin[2] == pins[module.split(":", 1)[1]]["jar"],
                                 "Wrong pinned caller origin")
                elif module == "com.hazelcast:hazelcast":
                    _require(version == "5.7.0", "Wrong Hazelcast caller origin")

    _require(len(versions["candidate"]) == 1 and "0.17.0" not in versions["candidate"], "Wrong candidate caller origins")
