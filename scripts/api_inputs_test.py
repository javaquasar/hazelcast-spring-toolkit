"""Negative controls for the report's artifact boundary."""

import tempfile
import unittest
from pathlib import Path

from api_compatibility import pom_graph, sha, staged, write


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

    def test_missing_jar_even_with_matching_manifest(self):
        self.jars[0].unlink()
        self.inventory()
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            self.load()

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


if __name__ == "__main__":
    unittest.main()
