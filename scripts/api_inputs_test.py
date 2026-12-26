"""Negative controls for the report's artifact boundary."""

import tempfile
import unittest
import warnings
from pathlib import Path
from zipfile import ZipFile

from api_compatibility import class_hashes
from api_inputs import pom_graph, published, sha, staged, write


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


if __name__ == "__main__":
    unittest.main()
