"""Negative controls for the report's artifact boundary."""

import hashlib
import os
import tempfile
import unittest
import warnings
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

import api_inputs
from api_compatibility import class_hashes
from api_inputs import GROUP, ROOT, pom_graph, published, read, sha, staged, write


class InventoryTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.repo = self.root / "repo"
        self.ids = {"hazelcast-toolkit-core", "hazelcast-toolkit-runtime"}
        self.jars = []
        for name in sorted(self.ids):
            folder = self.repo / "io/github/javaquasar" / name / "0.23.0-SNAPSHOT"
            folder.mkdir(parents=True)
            stem = folder / (name + "-0.23.0-20260101.000000-1")
            jar = Path(str(stem) + ".jar")
            jar.write_bytes(name.encode())
            self.jars.append(jar)
            write(Path(str(stem) + ".module"), {
                "component": {"group": "io.github.javaquasar", "module": name, "version": "0.23.0-SNAPSHOT"},
                "variants": [{"name": "apiElements", "files": [
                    {"name": name + "-0.23.0-SNAPSHOT.jar", "sha256": sha(jar)}
                ]}]
            })
            Path(str(stem) + ".pom").write_text(
                f"<project><groupId>io.github.javaquasar</groupId><artifactId>{name}</artifactId>"
                "<version>0.23.0-SNAPSHOT</version></project>", encoding="utf-8")
        self.inventory()

    def inventory(self):
        write(self.root / "consumer-manifest.json", {
            p.relative_to(self.repo).as_posix(): sha(p) for p in self.repo.rglob("*") if p.is_file()
        })

    def load(self):
        return staged(self.repo, "0.23.0-SNAPSHOT", self.ids)[0]

    def test_class_inventory_ignores_resources_not_changed_or_duplicate_classes(self):
        jars = self.jars
        for index, jar in enumerate(jars):
            with ZipFile(jar, "w") as archive:
                archive.writestr("resource", str(index))
                archive.writestr("Binder.class", b"before")
        self.assertEqual(class_hashes(jars[0]), class_hashes(jars[1]))
        with ZipFile(jars[1], "w") as archive:
            archive.writestr("Binder.class", b"after")
        self.assertNotEqual(class_hashes(jars[0]), class_hashes(jars[1]))
        with warnings.catch_warnings(), ZipFile(jars[1], "a") as archive:
            warnings.simplefilter("ignore", UserWarning)
            archive.writestr("Binder.class", b"duplicate")
        with self.assertRaisesRegex(ValueError, "Duplicate class"):
            class_hashes(jars[1])

    def test_missing_jar_even_with_matching_manifest(self):
        self.jars[0].unlink()
        self.inventory()
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            self.load()

    def test_published_binary_substitution(self):
        pairs = self.load()
        pins = {"artifacts": {name: {ext: sha(files[ext]) for ext in ("jar", "pom")}
                              for name, files in pairs.items()}}
        published(pairs, pins)
        self.jars[0].write_bytes(b"substitution")
        with self.assertRaisesRegex(ValueError, "Unverified baseline"):
            published(pairs, pins)

    def test_wrong_upstream_digest(self):
        with self.assertRaisesRegex(ValueError, "upstream manifest digest"):
            staged(self.repo, "0.23.0-SNAPSHOT", self.ids, "0" * 64)

    def test_variant_tampering_with_matching_manifest(self):
        variant = next(iter(self.load().values()))["module"]
        variant.write_text(variant.read_text().replace("apiElements", "other"))
        self.inventory()
        with self.assertRaisesRegex(ValueError, "Unexpected Gradle component"):
            self.load()

    def test_consumer_excludes_unpublished_edges(self):
        pairs = self.load()
        pom = pairs["hazelcast-toolkit-runtime"]["pom"]
        for attrs, expected in (("", True), ("<scope>runtime</scope>", True),
                                ("<scope>provided</scope>", False), ("<optional>true</optional>", False)):
            original = pom.read_text()
            dependency = ("<dependencies><dependency><groupId>io.github.javaquasar</groupId>"
                          "<artifactId>hazelcast-toolkit-core</artifactId><version>0.23.0-SNAPSHOT</version>"
                          + attrs + "</dependency></dependencies>")
            pom.write_text(original.replace("</project>", dependency + "</project>"))
            graph = pom_graph(pairs, "0.23.0-SNAPSHOT", consumer=True)
            self.assertEqual(expected, "hazelcast-toolkit-core" in graph["hazelcast-toolkit-runtime"])
            pom.write_text(original)

    def test_duplicate_jar(self):
        jar = self.jars[0]
        jar.with_name(jar.name.replace("-1.jar", "-2.jar")).write_bytes(jar.read_bytes())
        self.inventory()
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            self.load()

    def test_tampering(self):
        self.jars[0].write_bytes(b"modified")
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.load()

    def test_swapped_jar_bytes(self):
        a, b = self.jars
        left, right = a.read_bytes(), b.read_bytes()
        a.write_bytes(right)
        b.write_bytes(left)
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.load()
        self.inventory()
        with self.assertRaisesRegex(ValueError, "Wrong API binary for hazelcast-toolkit-"):
            self.load()

    def test_wrong_pom_even_with_matching_manifest(self):
        pairs = self.load()
        a, b = pairs.values()
        a["pom"].write_bytes(b["pom"].read_bytes())
        self.inventory()
        with self.assertRaisesRegex(ValueError, "coordinates"):
            pom_graph(self.load(), "0.23.0-SNAPSHOT")

    def test_toolkit_exclusions_are_attached_to_the_edge(self):
        pairs = self.load()
        pom = pairs["hazelcast-toolkit-runtime"]["pom"]
        edge = """<dependencies><dependency><groupId>io.github.javaquasar</groupId>
            <artifactId>hazelcast-toolkit-core</artifactId><version>0.23.0-SNAPSHOT</version>
            <exclusions><exclusion><groupId>*</groupId><artifactId>*</artifactId></exclusion></exclusions>
            </dependency></dependencies>"""
        pom.write_text(pom.read_text().replace("</project>", edge + "</project>"))
        graph = pom_graph(pairs, "0.23.0-SNAPSHOT", consumer=True)
        self.assertEqual(self.ids, graph["hazelcast-toolkit-runtime"]["hazelcast-toolkit-core"])


class FinalInventoryTest(unittest.TestCase):
    version = "0.57.0"

    def setUp(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.repo = root / "repo"
        self.manifest = root / "consumer-manifest.json"
        self.ids = set(read(ROOT / "gradle/api-baseline.json")["artifacts"])
        self.create_publications()

    def create_publications(self):
        self.pairs = {}
        for name in sorted(self.ids):
            folder = self.repo / "io/github/javaquasar" / name / self.version
            folder.mkdir(parents=True)
            stem = f"{name}-{self.version}"
            pair = self.pairs[name] = {ext: folder / f"{stem}.{ext}" for ext in ("jar", "pom", "module")}
            pair["jar"].write_bytes(name.encode())
            pair["pom"].write_text(
                f"<project><groupId>{GROUP}</groupId><artifactId>{name}</artifactId>"
                f"<version>{self.version}</version></project>", encoding="utf-8")
            binary = dict(name=pair["jar"].name, url=pair["jar"].name, sha256=sha(pair["jar"]))
            write(pair["module"], dict(component=dict(group=GROUP, module=name, version=self.version),
                                       variants=[dict(name=variant, files=[binary])
                                                 for variant in ("apiElements", "runtimeElements")]))
        self.inventory()

    def inventory(self):
        write(self.manifest, {path.relative_to(self.repo).as_posix(): sha(path)
                              for path in self.repo.rglob("*") if path.is_file()})
        return sha(self.manifest)

    def load(self, kind="rehearsal", digest=None):
        return api_inputs.candidate_inputs(
            self.repo, self.version, self.ids, sha(self.manifest) if digest is None else digest, kind)

    def test_explicit_final_modes_and_snapshot_control(self):
        with self.assertRaisesRegex(ValueError, "Expected snapshot version"):
            staged(self.repo, self.version, self.ids, sha(self.manifest))
        for kind in ("rehearsal", "signed"):
            with self.subTest(kind=kind):
                self.assertEqual(self.load(kind), (self.pairs, sha(self.manifest)))

    def test_missing_module_even_with_matching_manifest(self):
        for path in next(iter(self.pairs.values())).values():
            path.unlink()
        with self.assertRaisesRegex(ValueError, "Incomplete final"):
            self.load(digest=self.inventory())

    def test_release_semver(self):
        self.version = "0.57.0-rc.1+build.2"
        self.repo = self.repo.with_name("semver")
        self.create_publications()
        self.assertEqual(self.load(digest=self.inventory())[0], self.pairs)
        for version in (None, "0.57.0-Snapshot", "0.57.0+build-SNAPSHOT", "01.57.0", "0.57.0-rc..1",
                        "0.57.0+", "0.57.0\n", "../0.57.0"):
            with self.subTest(version=version):
                self.assertFalse(api_inputs.is_final_version(version))
                with self.assertRaisesRegex(ValueError, "Expected final version"):
                    api_inputs.candidate_inputs(self.repo, version, self.ids, sha(self.manifest), "signed")

    def test_full_signed_and_unsigned_inventories(self):
        payloads, metadata = [], []
        for pair in self.pairs.values():
            jar = pair["jar"]
            payloads.extend(pair.values())
            for classifier in ("sources", "javadoc"):
                doc = jar.with_name(f"{jar.stem}-{classifier}.jar")
                doc.write_bytes(classifier.encode())
                payloads.append(doc)
            path = jar.parent.parent / "maven-metadata.xml"
            path.write_bytes(b"<metadata/>")
            metadata.append(path)
        checksums = []
        for path in payloads + metadata:
            for alg in ("md5", "sha1", "sha256", "sha512"):
                sidecar = path.with_name(f"{path.name}.{alg}")
                sidecar.write_text(hashlib.new(alg, path.read_bytes(), usedforsecurity=False).hexdigest(),
                                   encoding="ascii")
                checksums.append(sidecar)
        signatures = []
        for path in payloads:
            signature = path.with_name(f"{path.name}.asc")
            signature.write_bytes(b"synthetic signature")
            signatures.append(signature)
        digest = self.inventory()
        self.assertEqual(len(read(self.manifest)), 350)
        self.assertEqual(self.load("signed", digest), (self.pairs, digest))
        mutated = signatures[0]
        mutated.write_bytes(b"changed after verification")
        with self.assertRaisesRegex(ValueError, "inventory differs"):
            self.load("signed", digest)
        self.inventory()
        with self.assertRaisesRegex(ValueError, "Unexpected upstream manifest digest"):
            self.load("signed", digest)

        # Sidecar presence is optional, but every present file is bound to the manifest.
        for path in signatures + [p for p in checksums if p.suffix == ".sha512"][:25]:
            path.unlink()
        digest = self.inventory()
        self.assertEqual(len(read(self.manifest)), 275)
        self.assertEqual(self.load("rehearsal", digest), (self.pairs, digest))

    def test_no_inferred_or_unknown_final_mode_and_digest_required(self):
        with self.assertRaisesRegex(ValueError, "Expected snapshot version"):
            api_inputs.candidate_inputs(self.repo, self.version, self.ids, sha(self.manifest))
        for kind in (None, "", "SIGNED", "final"):
            with self.subTest(kind=kind), self.assertRaisesRegex(ValueError, "Unknown candidate input kind"):
                self.load(kind)
        for digest in (None, "0" * 64):
            with self.subTest(digest=digest), self.assertRaisesRegex(ValueError, "manifest digest"):
                api_inputs.candidate_inputs(self.repo, self.version, self.ids, digest, "signed")

    def test_extra_entries_rejected_even_with_matching_manifest(self):
        jar = self.pairs["hazelcast-toolkit-core"]["jar"]
        other = jar.parent.parent / "0.56.0"
        other.mkdir()
        for extra in (other / "hazelcast-toolkit-core-0.56.0.jar",
                      jar.with_name("hazelcast-toolkit-core-0.57.0-20260101.000000-1.jar"),
                      jar.with_name(f"{jar.stem}-tests.jar"),
                      jar.with_name(f"{jar.stem}-javadoc.jar.sha256"),
                      jar.with_name("junk.txt")):
            with self.subTest(extra=extra.name):
                extra.write_bytes(b"extra")
                with self.assertRaisesRegex(ValueError, "Unexpected final repository entry|Orphan"):
                    self.load(digest=self.inventory())
                extra.unlink()
                if extra.parent == other:
                    other.rmdir()

    def test_duplicate_manifest_keys_rejected(self):
        manifest = self.manifest.read_text(encoding="utf-8")
        self.manifest.write_text(manifest.replace("{", '{"duplicate":"one","duplicate":"two",', 1),
                                 encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Duplicate JSON key"):
            self.load()

    def test_hardlinked_payload_rejected(self):
        jar = self.pairs["hazelcast-toolkit-core"]["jar"]
        try:
            os.link(jar, self.repo.parent / jar.name)
        except OSError as error:
            self.skipTest(f"Cannot create hard links: {error}")
        with self.assertRaisesRegex(ValueError, "Unexpected link"):
            self.load()

    def test_swapped_jars_with_regenerated_checksums_and_manifest(self):
        a = self.pairs["hazelcast-toolkit-core"]["jar"]
        b = self.pairs["hazelcast-toolkit-runtime"]["jar"]
        left, right = a.read_bytes(), b.read_bytes()
        a.write_bytes(right)
        b.write_bytes(left)
        for jar in (a, b):
            jar.with_name(f"{jar.name}.sha256").write_text(sha(jar), encoding="ascii")
        with self.assertRaisesRegex(ValueError, "Wrong Gradle binary"):
            self.load(digest=self.inventory())

    def test_wrong_gradle_coordinates_siblings_or_variants(self):
        module = self.pairs["hazelcast-toolkit-runtime"]["module"]
        original = read(module)
        for problem, reason in (
                ("component", "Wrong Gradle coordinates"),
                ("requires", "Invalid Gradle sibling"),
                ("url", "Wrong Gradle binary"),
                ("name", "Wrong Gradle binary"),
                ("available-at", "redirected Gradle variant"),
                ("duplicate", "Duplicate or redirected Gradle variant")):
            with self.subTest(problem=problem):
                metadata = {**original, "component": dict(original["component"])}
                variants = metadata["variants"] = [dict(v, files=[dict(v["files"][0])])
                                                   for v in original["variants"]]
                runtime = variants[1]
                if problem == "component":
                    metadata["component"]["version"] = "0.56.0"
                elif problem == "requires":
                    runtime["dependencyConstraints"] = [dict(group=GROUP, module="hazelcast-toolkit-core",
                                                              version={"requires": "0.56.0"})]
                elif problem in ("url", "name"):
                    runtime["files"][0][problem] = "foreign.jar"
                elif problem == "available-at":
                    runtime[problem] = {"url": "../foreign.module"}
                else:
                    variants.append(runtime)
                write(module, metadata)
                with self.assertRaisesRegex(ValueError, reason):
                    self.load(digest=self.inventory())

    def test_wrong_pom_sibling_with_matching_manifest(self):
        pom = self.pairs["hazelcast-toolkit-runtime"]["pom"]
        edge = f"""<dependencies><dependency><groupId>{GROUP}</groupId>
            <artifactId>hazelcast-toolkit-core</artifactId><version>0.56.0</version>
            </dependency></dependencies>"""
        pom.write_text(pom.read_text().replace("</project>", edge + "</project>"), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Invalid sibling"):
            self.load(digest=self.inventory())

    def test_verified_inputs_passes_explicit_mode(self):
        config = dict(group=GROUP, modules=self.pairs, version=self.version,
                      expectedDigest=sha(self.manifest), inputKind="signed")
        with patch.object(api_inputs, "published", return_value={}):
            self.assertEqual(api_inputs.verified_inputs(config, self.repo)[2:4],
                             (self.pairs, sha(self.manifest)))
            del config["inputKind"]
            with self.assertRaisesRegex(ValueError, "Expected snapshot version"):
                api_inputs.verified_inputs(config, self.repo)


if __name__ == "__main__":
    unittest.main()
