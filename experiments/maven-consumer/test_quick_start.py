"""The README example and both consumer builds must exercise the same recipe."""
from pathlib import Path
import re
import unittest
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]


class QuickStartTest(unittest.TestCase):
    def setUp(self):
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        self.guide = readme.split("## Quick Start\n", 1)[1].split("### Companion Dependencies", 1)[0]
        self.properties = dict(line.split("=", 1) for line in
                               (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines()
                               if "=" in line and not line.startswith("#"))

    def snippet(self, language):
        snippet, = re.findall(r"```" + language + r"\n(.*?)\n```", self.guide, re.S)
        return snippet

    def test_member_config_is_the_executed_resource(self):
        config = ROOT / "experiments/first-start/src/main/resources/application.yml"
        self.assertEqual(config.read_text(encoding="utf-8").rstrip(), self.snippet("yaml"))
        self.assertIn("./gradlew :example-spring-boot3:minimalTest --rerun", self.guide)
        self.assertIn("verify.py --minimal-only --profiles boot3", self.guide)

    def test_documented_coordinates(self):
        for line in "234":
            boot = self.properties[f"springBoot{line}Version"]
            self.assertIn(f"| {boot} | `hazelcast-toolkit-spring-boot{line}` |", self.guide)
        base = "org.springframework.boot:spring-boot-starter"
        starter = "io.github.javaquasar:hazelcast-toolkit-spring-boot3"
        self.assertEqual([f"implementation '{base}'", f'implementation "{starter}:${{toolkitVersion}}"'],
                         self.snippet("groovy").splitlines())
        deps = ET.fromstring(self.snippet("xml"))
        self.assertEqual([(starter, "${toolkit.version}"), (base, None),
                          ("com.hazelcast:hazelcast", self.properties["hazelcastVersion"])],
                         [(d.findtext("groupId") + ":" + d.findtext("artifactId"), d.findtext("version"))
                          for d in deps.findall("dependency")])
