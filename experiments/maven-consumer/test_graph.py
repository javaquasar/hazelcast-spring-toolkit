import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from graph import verify_graph, verify_stage


GROUP = "io.github.javaquasar"
VERSION = "0.29.0-SNAPSHOT"
STAMP = "0.29.0-20260101.000000-1"
SUPPORT = ("core", "metrics-spring", "runtime", "scan-api", "scan-reflections", "spring-common")
MODULES = SUPPORT + ("spring-boot2", "spring-boot3", "spring-boot4", "test")
PROVIDER = "META-INF/services/org.slf4j.spi.SLF4JServiceProvider"
BINDER = "org/slf4j/impl/StaticLoggerBinder.class"
MICROMETER = "io.micrometer"
CORE_VERSIONS = {"2": "1.9.17", "3": "1.15.5", "4": "1.16.0"}
METER_REGISTRY = "io/micrometer/core/instrument/MeterRegistry.class"
METER_BINDER = "io/micrometer/core/instrument/binder/MeterBinder.class"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def directory(group, artifact, version):
    return Path(*group.split("."), artifact, version)


def jar(path, entries):
    with ZipFile(path, "w") as archive:
        for name, value in entries.items():
            archive.writestr(name, value)


class GraphTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name).resolve(strict=True)
        self.repo = root / "stage with spaces"
        self.cache = root / "private cache"
        self.manifest = root / "manifest.json"
        for suffix in MODULES:
            artifact = "hazelcast-toolkit-" + suffix
            stage = self.repo / directory(GROUP, artifact, VERSION)
            stage.mkdir(parents=True)
            metadata = f"""<metadata><groupId>{GROUP}</groupId><artifactId>{artifact}</artifactId>
                <version>{VERSION}</version><versioning><snapshotVersions>
                <snapshotVersion><extension>pom</extension><value>{STAMP}</value></snapshotVersion>
                <snapshotVersion><extension>jar</extension><value>{STAMP}</value></snapshotVersion>
                <snapshotVersion><extension>jar</extension><classifier>sources</classifier>
                <value>{STAMP}</value></snapshotVersion>
                </snapshotVersions></versioning></metadata>"""
            (stage / "maven-metadata.xml").write_text(metadata, encoding="utf-8")
            (stage / f"{artifact}-{STAMP}.pom").write_text(
                f"<project><groupId>{GROUP}</groupId><artifactId>{artifact}</artifactId>"
                f"<version>{VERSION}</version></project>", encoding="utf-8"
            )
            jar(stage / f"{artifact}-{STAMP}.jar", {"payload": artifact})
        self.write_manifest()
        self.select_profile("2")

    def write_manifest(self):
        self.inventory = {
            path.relative_to(self.repo).as_posix(): sha(path)
            for path in self.repo.rglob("*") if path.is_file()
        }
        self.manifest.write_text(json.dumps(self.inventory), encoding="utf-8")

    def select_profile(self, boot, *, with_core=True, minimal=False):
        self.boot = boot
        self.tree = {"groupId": "fixture", "artifactId": "consumer", "version": "1",
                     "type": "jar", "scope": "", "classifier": "", "children": []}
        self.paths = {}
        self.compile_cp = []
        self.runtime_cp = []
        starter = self.toolkit("spring-boot" + boot)
        for suffix in SUPPORT:
            child = self.toolkit(suffix, "runtime" if suffix == "scan-reflections" else "compile")
            self.tree["children"].remove(child)
            starter.setdefault("children", []).append(child)
        boot_version, slf4j, logback = {
            "2": ("2.7.18", "1.7.36", "1.2.12"),
            "3": ("3.5.7", "2.0.17", "1.5.20"),
            "4": ("4.0.0", "2.0.17", "1.5.21"),
        }[boot]
        base = self.dependency("org.springframework.boot", "spring-boot-starter", boot_version)
        for artifact in ("spring-boot", "spring-boot-autoconfigure"):
            self.move_under(self.dependency("org.springframework.boot", artifact, boot_version), base)
        self.dependency("com.hazelcast", "hazelcast", "5.7.0")
        if not minimal:
            self.dependency("com.hazelcast", "hazelcast-spring", "5.7.0")
            self.dependency("javax.cache", "cache-api", "1.1.1")
        elif boot == "3":
            cache_api = self.dependency("javax.cache", "cache-api", "1.1.1", "runtime")
            self.move_under(cache_api, starter)
        if with_core:
            self.dependency(MICROMETER, "micrometer-core", CORE_VERSIONS[boot])
        if boot != "2":
            for artifact in ("micrometer-observation", "micrometer-commons"):
                node = self.dependency(MICROMETER, artifact, CORE_VERSIONS[boot])
                if minimal:
                    self.move_under(node, base)
        self.move_under(self.dependency("org.slf4j", "slf4j-api", slf4j), base)
        self.move_under(self.dependency("ch.qos.logback", "logback-core", logback), base)
        classic = self.dependency("ch.qos.logback", "logback-classic", logback, entries={
            BINDER if boot == "2" else PROVIDER: "expected"
        })
        self.move_under(classic, base)

    def move_under(self, node, parent):
        self.tree["children"].remove(node)
        parent.setdefault("children", []).append(node)

    def toolkit(self, suffix, scope="compile"):
        artifact = "hazelcast-toolkit-" + suffix
        return self.dependency(GROUP, artifact, VERSION, scope)

    def dependency(self, group, artifact, version, scope="compile", entries=None):
        rel = directory(group, artifact, version)
        cache = self.cache / rel
        cache.mkdir(parents=True, exist_ok=True)
        path = cache / f"{artifact}-{version}.jar"
        if group == GROUP and version == VERSION:
            for ext in ("pom", "jar"):
                (cache / f"{artifact}-{version}.{ext}").write_bytes(
                    (self.repo / rel / f"{artifact}-{STAMP}.{ext}").read_bytes()
                )
        else:
            jar(path, entries or {"payload": artifact})
        self.paths[artifact] = path
        self.runtime_cp.append(path)
        if scope == "compile":
            self.compile_cp.append(path)
        node = {"groupId": group, "artifactId": artifact, "version": version,
                "type": "jar", "scope": scope, "classifier": "", "optional": "false"}
        self.tree["children"].append(node)
        return node

    def verify_stage(self, version=VERSION):
        return verify_stage(self.repo, self.manifest, sha(self.manifest), version)

    def verify_graph(self, *, with_core=True, l2=False, jcache=True, transitive_api=False, adapter=False, minimal=False):
        return verify_graph(self.repo, self.inventory, self.cache, VERSION, self.boot,
                            self.tree, self.compile_cp, self.runtime_cp, with_core=with_core, l2=l2, jcache=jcache,
                            transitive_api=transitive_api, adapter=adapter, minimal=minimal)

    def test_minimal_boots_keep_only_boot3_runtime_jcache_and_reviewed_logging(self):
        for boot in ("2", "3", "4"):
            with self.subTest(boot=boot):
                self.select_profile(boot, with_core=False, minimal=True)
                origins, report = self.verify_graph(with_core=False, minimal=True)
                self.assertNotIn("hazelcast-spring", origins)
                self.assertEqual(boot == "3", "cache-api" in origins)
                if boot == "3":
                    self.assertIn(origins["cache-api"], self.runtime_cp)
                    self.assertNotIn(origins["cache-api"], self.compile_cp)
                    self.assertIn({"gav": "javax.cache:cache-api:1.1.1", "scope": "runtime",
                                   "sha256": sha(origins["cache-api"])}, report)
                jar(origins["logback-classic"], {PROVIDER if boot == "2" else BINDER: "wrong"})
                with self.assertRaisesRegex(ValueError, "Unexpected SLF4J provider"):
                    self.verify_graph(with_core=False, minimal=True)

    def test_minimal_requires_boot3_jcache_to_be_transitive_at_runtime(self):
        self.select_profile("3", with_core=False, minimal=True)
        starter = self.tree["children"][0]
        api = starter["children"].pop()
        with self.assertRaisesRegex(ValueError, "Missing selected.*cache-api"):
            self.verify_graph(with_core=False, minimal=True)
        self.tree["children"].append(api)
        with self.assertRaisesRegex(ValueError, "Expected transitive.*JCache"):
            self.verify_graph(with_core=False, minimal=True)
        self.move_under(api, starter)
        api["scope"] = "compile"
        with self.assertRaisesRegex(ValueError, r"cache-api.*expected 1\.1\.1 \(runtime\)"):
            self.verify_graph(with_core=False, minimal=True)

    def test_minimal_rejects_optional_or_injected_jar_on_either_graph(self):
        for scope in ("compile", "runtime"):
            for group, artifact in (("com.hazelcast", "hazelcast-spring"), ("example", "injected"),
                                    ("org.springframework.boot", "spring-boot-actuator"),
                                    ("org.springframework", "spring-web")):
                with self.subTest(scope=scope, artifact=artifact):
                    self.select_profile("4", with_core=False, minimal=True)
                    node = self.dependency(group, artifact, "4.0.0", scope)
                    with self.assertRaisesRegex(ValueError, "minimal Maven direct dependencies.*" + artifact):
                        self.verify_graph(with_core=False, minimal=True)
                    self.move_under(node, self.tree["children"][0])
                    with self.assertRaisesRegex(ValueError, "minimal Maven dependencies.*" + artifact):
                        self.verify_graph(with_core=False, minimal=True)
        self.select_profile("3", with_core=False, minimal=True)
        yaml = self.dependency("org.yaml", "snakeyaml", "2.4")
        self.move_under(yaml, self.tree["children"][1])
        yaml["optional"] = "true"
        with self.assertRaisesRegex(ValueError, "snakeyaml.*unexpected optional Maven dependency"):
            self.verify_graph(with_core=False, minimal=True)

    def test_minimal_rejects_wrong_starter_mixed_stage_and_project_substitution(self):
        self.select_profile("2", with_core=False, minimal=True)
        other = self.toolkit("spring-boot3")
        with self.assertRaisesRegex(ValueError, "spring-boot3.*unexpected toolkit module"):
            self.verify_graph(with_core=False, minimal=True)
        self.tree["children"].remove(other)
        self.runtime_cp.pop()
        self.compile_cp.pop()
        path = self.paths["hazelcast-toolkit-core"]
        index = self.runtime_cp.index(path)
        self.runtime_cp[index] = self.cache.parent / "project/build/classes"
        with self.assertRaisesRegex(ValueError, "runtime classpath: unexpected origin"):
            self.verify_graph(with_core=False, minimal=True)
        self.runtime_cp[index] = path
        jar(path, {"payload": "same coordinate from another stage"})
        with self.assertRaisesRegex(ValueError, "core.*differs from staged jar"):
            self.verify_graph(with_core=False, minimal=True)

    def test_minimal_rejects_hidden_classes_or_classpath_in_an_allowed_jar(self):
        self.select_profile("3", with_core=False, minimal=True)
        for entries, error in (
            ({"META-INF/MANIFEST.MF": "Manifest-Version: 1.0\nClass-Path: surprise.jar\n"}, "manifest Class-Path"),
            ({"META-INF/versions/17/jakarta/persistence/Entity.class": "embedded"}, "unexpected optional class"),
            ({"javax/cache/CacheManager.class": "embedded"}, "Unexpected JCache class"),
        ):
            with self.subTest(entries=entries):
                jar(self.paths["hazelcast"], entries)
                with self.assertRaisesRegex(ValueError, error):
                    self.verify_graph(with_core=False, minimal=True)

    def test_paired_adapter_is_explicit_and_spring_aligned(self):
        self.select_profile("3")
        self.dependency("org.springframework", "spring-context", "6.2.12")
        with self.assertRaisesRegex(ValueError, "direct Boot 3"):
            self.verify_graph(adapter=True)
        support = self.dependency("org.springframework", "spring-context-support", "6.2.12")
        self.verify_graph(adapter=True)
        with self.assertRaisesRegex(ValueError, "Unexpected Spring JCache adapter"):
            self.verify_graph()
        support["version"] = "6.2.0"
        with self.assertRaisesRegex(ValueError, "expected 6.2.12"):
            self.verify_graph(adapter=True)

    def test_boot3_default_requires_transitive_runtime_only_api(self):
        self.select_profile("3", with_core=False)
        children = self.tree["children"]
        api = next(node for node in children if node["artifactId"] == "cache-api")
        children.remove(api)
        children[0]["children"].append(api)
        with self.assertRaisesRegex(ValueError, "runtime"):
            self.verify_graph(with_core=False, transitive_api=True)
        api["scope"] = "runtime"
        self.compile_cp.remove(self.paths["cache-api"])
        self.verify_graph(with_core=False, transitive_api=True)
        with self.assertRaisesRegex(ValueError, "compile"):
            self.verify_graph(with_core=False)
        children[0]["children"].remove(api)
        children.append(api)
        with self.assertRaisesRegex(ValueError, "transitive"):
            self.verify_graph(with_core=False, transitive_api=True)

    def test_jcache_boundary_in_both_core_variants(self):
        for boot in ("2", "3", "4"):
            for core in (True, False):
                with self.subTest(boot=boot, core=core):
                    self.select_profile(boot, with_core=core)
                    with self.assertRaisesRegex(ValueError, "Unexpected JCache"):
                        self.verify_graph(with_core=core, jcache=False)
                    self.tree["children"] = [c for c in self.tree["children"] if c["artifactId"] != "cache-api"]
                    for cp in (self.compile_cp, self.runtime_cp):
                        cp.remove(self.paths["cache-api"])
                    with self.assertRaisesRegex(ValueError, "Missing selected Maven artifact: javax.cache"):
                        self.verify_graph(with_core=core)
                    self.verify_graph(with_core=core, jcache=False)
                    for entry in ("javax/cache/CacheManager.class", "META-INF/versions/17/javax/cache/Cache.class"):
                        jar(self.paths["hazelcast"], {entry: "embedded"})
                        with self.assertRaisesRegex(ValueError, "Unexpected JCache"):
                            self.verify_graph(with_core=core, jcache=False)

    def test_persistence_dependencies_are_required_only_in_l2_profiles(self):
        for boot in ("2", "3", "4"):
            with self.subTest(boot=boot):
                self.select_profile(boot, with_core=False)
                with self.assertRaisesRegex(ValueError, "Missing selected Maven artifact"):
                    self.verify_graph(with_core=False, l2=True)
                if boot == "2":
                    self.dependency("javax.persistence", "javax.persistence-api", "2.2")
                else:
                    self.dependency("jakarta.persistence", "jakarta.persistence-api",
                                    "3.1.0" if boot == "3" else "3.2.0")
                if boot == "4":
                    self.dependency("org.springframework.boot", "spring-boot-hibernate", "4.0.0")
                    with self.assertRaisesRegex(ValueError, "hibernate-core"):
                        self.verify_graph(with_core=False, l2=True)
                    self.dependency("org.hibernate.orm", "hibernate-core", "7.1.8.Final")
                self.verify_graph(with_core=False, l2=True)
                with self.assertRaisesRegex(ValueError, "Unexpected persistence dependency"):
                    self.verify_graph(with_core=False)

    def test_l2_without_jcache_rejects_transitive_api_and_wrong_namespace(self):
        self.select_profile("3", with_core=False)
        self.dependency("jakarta.persistence", "jakarta.persistence-api", "3.1.0")
        children = self.tree["children"]
        api = next(node for node in children if node["artifactId"] == "cache-api")
        children.remove(api)
        children[0].setdefault("children", []).append(api)
        with self.assertRaisesRegex(ValueError, "Unexpected JCache"):
            self.verify_graph(with_core=False, l2=True, jcache=False)
        children[0]["children"].remove(api)
        for cp in (self.compile_cp, self.runtime_cp):
            cp.remove(self.paths["cache-api"])
        self.verify_graph(with_core=False, l2=True, jcache=False)
        self.dependency("javax.persistence", "javax.persistence-api", "2.2")
        with self.assertRaisesRegex(ValueError, "Unexpected persistence"):
            self.verify_graph(with_core=False, l2=True, jcache=False)

    def test_inventory_and_all_profiles(self):
        self.assertEqual(self.inventory, self.verify_stage())
        for boot in ("2", "3", "4"):
            for with_core in (False, True):
                with self.subTest(boot=boot, with_core=with_core):
                    self.select_profile(boot, with_core=with_core)
                    self.runtime_cp.reverse()
                    origins, report = self.verify_graph(with_core=with_core)
                    self.assertEqual(self.paths, origins)
                    self.assertEqual([sha(path) for path in self.runtime_cp],
                                     [row["sha256"] for row in report])
                    self.assertEqual(f"ch.qos.logback:logback-classic:{self.paths['logback-classic'].parent.name}",
                                     report[0]["gav"])
                    self.assertNotIn(str(self.cache), json.dumps(report))

    def test_no_core_rejects_direct_and_transitive_core(self):
        self.select_profile("3", with_core=False)
        node = self.dependency(MICROMETER, "micrometer-core", CORE_VERSIONS["3"])
        for direct in (True, False):
            with self.subTest(direct=direct):
                if not direct:
                    self.tree["children"].remove(node)
                    self.tree["children"][0]["children"].append(node)
                with self.assertRaisesRegex(ValueError, r"Unexpected Micrometer core.*io\.micrometer:micrometer-core:1\.15\.5"):
                    self.verify_graph(with_core=False)

    def test_no_core_rejects_embedded_classes_in_compile_and_runtime_jars(self):
        for scope in ("compile", "runtime"):
            for entry in (METER_REGISTRY, METER_BINDER, "META-INF/versions/17/" + METER_BINDER):
                with self.subTest(scope=scope, entry=entry):
                    self.select_profile("4", with_core=False)
                    self.dependency("example", "embedded", "1", scope, {entry: "embedded"})
                    with self.assertRaisesRegex(ValueError, rf"example:embedded:1:.*{entry}"):
                        self.verify_graph(with_core=False)

    def test_with_core_requires_core_at_reviewed_version_and_compile_scope(self):
        self.select_profile("2", with_core=False)
        with self.assertRaisesRegex(ValueError, r"Missing selected Maven artifact: io\.micrometer:micrometer-core:1\.9\.17"):
            self.verify_graph()
        node = self.dependency(MICROMETER, "micrometer-core", "1.9.16", "runtime")
        with self.assertRaisesRegex(ValueError, r"micrometer-core:1\.9\.16.*expected 1\.9\.17"):
            self.verify_graph()
        node["version"] = CORE_VERSIONS["2"]
        with self.assertRaisesRegex(ValueError, r"micrometer-core:1\.9\.17 \(runtime\).*expected 1\.9\.17 \(compile\)"):
            self.verify_graph()

    def test_modern_boot_retains_observation_and_commons(self):
        for boot in ("3", "4"):
            for name in ("micrometer-observation", "micrometer-commons"):
                for with_core in (False, True):
                    with self.subTest(boot=boot, name=name, with_core=with_core):
                        self.select_profile(boot, with_core=with_core)
                        children = self.tree["children"]
                        node = next(item for item in children if item["artifactId"] == name)
                        node["version"] = "0.1"
                        with self.assertRaisesRegex(ValueError, name + ".*expected"):
                            self.verify_graph(with_core=with_core)
                        children.remove(node)
                        with self.assertRaisesRegex(ValueError, "Missing selected Maven artifact.*" + name):
                            self.verify_graph(with_core=with_core)

    def test_jcache_api_is_required_in_both_lanes(self):
        for with_core in (False, True):
            with self.subTest(with_core=with_core):
                self.select_profile("4", with_core=with_core)
                self.tree["children"] = [node for node in self.tree["children"]
                                         if node["artifactId"] != "cache-api"]
                with self.assertRaisesRegex(ValueError, r"Missing selected Maven artifact: javax\.cache:cache-api:1\.1\.1"):
                    self.verify_graph(with_core=with_core)

    def test_manifest_digest_and_expected_version_are_independent(self):
        with self.assertRaisesRegex(ValueError, "manifest.*digest"):
            verify_stage(self.repo, self.manifest, "0" * 64, VERSION)
        with self.assertRaisesRegex(ValueError, "0.30.0-SNAPSHOT"):
            self.verify_stage("0.30.0-SNAPSHOT")

    def test_stage_inventory_rejects_altered_and_extra_file(self):
        target = next(self.repo.rglob("hazelcast-toolkit-core-*.pom"))
        with self.subTest("extra"):
            extra = target.with_suffix(".extra")
            extra.write_bytes(b"extra")
            with self.assertRaisesRegex(ValueError, "hazelcast-toolkit-core.*extra"):
                self.verify_stage()
            extra.unlink()
        target.write_bytes(b"substituted")
        with self.assertRaisesRegex(ValueError, "hazelcast-toolkit-core.*pom"):
            self.verify_stage()

    def test_manifest_cannot_point_snapshot_metadata_outside_stage(self):
        artifact = "hazelcast-toolkit-core"
        metadata = self.repo / directory(GROUP, artifact, VERSION) / "maven-metadata.xml"
        metadata.write_text(metadata.read_text(encoding="utf-8").replace(STAMP, "../other"),
                            encoding="utf-8")
        self.write_manifest()
        with self.assertRaisesRegex(ValueError, "hazelcast-toolkit-core.*snapshot"):
            self.verify_stage()

    def test_substituted_pom_at_normalized_snapshot_path(self):
        target = self.paths["hazelcast-toolkit-core"].with_suffix(".pom")
        target.write_bytes(b"substituted")
        with self.assertRaisesRegex(ValueError, "hazelcast-toolkit-core.*pom"):
            self.verify_graph()

    def test_warmed_cache_timestamped_pom_cannot_hide_bad_normalized_pom(self):
        artifact = "hazelcast-toolkit-core"
        target = self.paths[artifact].with_suffix(".pom")
        target.with_name(f"{artifact}-{STAMP}.pom").write_bytes(target.read_bytes())
        target.write_bytes(b"old cached POM")
        with self.assertRaisesRegex(ValueError, "hazelcast-toolkit-core.*pom"):
            self.verify_graph()

    def test_warmed_cache_rejects_an_older_timestamped_pom(self):
        artifact = "hazelcast-toolkit-core"
        target = self.paths[artifact].with_name(f"{artifact}-0.29.0-20250101.000000-1.pom")
        target.write_bytes(b"old cached POM")
        with self.assertRaisesRegex(ValueError, "hazelcast-toolkit-core.*20250101.*pom"):
            self.verify_graph()

    def test_timestamped_cache_payloads_are_accepted(self):
        artifact = "hazelcast-toolkit-core"
        old = self.paths[artifact]
        new = old.with_name(f"{artifact}-{STAMP}.jar")
        old.rename(new)
        old.with_suffix(".pom").rename(new.with_suffix(".pom"))
        self.compile_cp[self.compile_cp.index(old)] = new
        self.runtime_cp[self.runtime_cp.index(old)] = new
        self.assertEqual(new, self.verify_graph()[0][artifact])

    def test_swapped_jar_at_valid_cache_path(self):
        target = self.paths["hazelcast-toolkit-runtime"]
        target.write_bytes(self.paths["hazelcast-toolkit-core"].read_bytes())
        with self.assertRaisesRegex(ValueError, "hazelcast-toolkit-runtime.*jar"):
            self.verify_graph()

    def test_missing_transitive_in_graph_and_classpaths(self):
        starter = self.tree["children"][0]
        starter["children"] = [node for node in starter["children"]
                               if node["artifactId"] != "hazelcast-toolkit-scan-api"]
        target = self.paths["hazelcast-toolkit-scan-api"]
        self.compile_cp.remove(target)
        self.runtime_cp.remove(target)
        with self.assertRaisesRegex(ValueError, "hazelcast-toolkit-scan-api"):
            self.verify_graph()

    def test_other_starter_and_mixed_toolkit_version(self):
        with self.subTest("other starter"):
            node = self.toolkit("spring-boot3")
            with self.assertRaisesRegex(ValueError, "hazelcast-toolkit-spring-boot3"):
                self.verify_graph()
            self.tree["children"].remove(node)
            self.compile_cp.pop()
            self.runtime_cp.pop()
        self.tree["children"][0]["children"][0]["version"] = "0.28.0-SNAPSHOT"
        with self.assertRaisesRegex(ValueError, "hazelcast-toolkit-core.*0.28.0-SNAPSHOT"):
            self.verify_graph()

    def test_extra_provider_by_jar_content_not_artifact_name(self):
        self.dependency("example", "innocent-looking", "1", "runtime",
                        {PROVIDER: "example.ExtraProvider"})
        with self.assertRaisesRegex(ValueError, "provider.*example:innocent-looking:1"):
            self.verify_graph()

    def test_wrong_version_and_missing_second_hazelcast_artifact(self):
        node = next(node for node in self.tree["children"] if node["artifactId"] == "hazelcast-spring")
        node["version"] = "5.5.0"
        with self.assertRaisesRegex(ValueError, "com.hazelcast:hazelcast-spring.*5.5.0"):
            self.verify_graph()
        self.tree["children"].remove(node)
        with self.assertRaisesRegex(ValueError, "com.hazelcast:hazelcast-spring"):
            self.verify_graph()

    def test_runtime_scope_and_unlisted_classpath_file(self):
        scan = self.paths["hazelcast-toolkit-scan-reflections"]
        self.compile_cp.append(scan)
        with self.assertRaisesRegex(ValueError, "compile classpath.*hazelcast-toolkit-scan-reflections"):
            self.verify_graph()
        self.compile_cp.pop()
        self.runtime_cp.append(self.repo / scan.relative_to(self.cache))
        with self.assertRaisesRegex(ValueError, "runtime classpath.*hazelcast-toolkit-scan-reflections"):
            self.verify_graph()

    def test_duplicate_selected_artifact_is_not_an_omitted_conflict(self):
        starter = self.tree["children"][0]
        duplicate = {"groupId": "com.hazelcast", "artifactId": "hazelcast", "version": "5.1.7",
                     "type": "jar", "scope": "compile", "classifier": ""}
        starter["children"].append(duplicate)
        with self.assertRaisesRegex(ValueError, "com.hazelcast:hazelcast"):
            self.verify_graph()
        duplicate["omitted"] = "conflict"
        self.verify_graph()

    def test_classpath_cannot_use_an_alias_to_private_cache(self):
        alias = self.cache.parent / "alias"
        try:
            os.symlink(self.cache, alias, target_is_directory=True)
        except OSError as error:
            self.skipTest(str(error))
        self.runtime_cp = [alias / path.relative_to(self.cache) for path in self.runtime_cp]
        with self.assertRaisesRegex(ValueError, "runtime classpath"):
            self.verify_graph()


if __name__ == "__main__":
    unittest.main()
