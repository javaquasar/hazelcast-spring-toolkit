import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import direct_api
from api_inputs import ARTIFACTS, GROUP, PAYLOADS, ROOT, read, sha, write


CORE = "hazelcast-toolkit-core"
RUNTIME = "hazelcast-toolkit-runtime"
METRICS = "hazelcast-toolkit-metrics-spring"
RELEASE = "0.55.0"
SNAPSHOT = "0.60.0-SNAPSHOT"
HEAD = "1" * 40


class CoverageTests(unittest.TestCase):
    def test_unchanged_types_still_need_exact_dispositions(self):
        declarations = {CORE: {"io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact": []}}
        row = "| J01 | core | protected | `annotation.HzCompact` | use | test | keep |"
        self.assertEqual(direct_api.review_types([row], declarations), {"J01": 1})
        for rows in ([], [row, row], [row, row.replace("J01", "J02")],
                     [row.replace("core", "runtime")], [row.replace("core", "")],
                     [row.replace("test", "")], [row.replace("HzCompact", "Unknown")],
                     [row.replace("protected", "proposed")], [row.replace("protected", "undecided")]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                direct_api.review_types(rows, declarations)


class DirectApiTests(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory(dir=ROOT)))
        self.repo = self.root / "stage"
        self.output = self.root / "direct-api"
        self.evidence = self.output / "report.json"
        self.config_path = self.root / "inputs.json"
        self.tool = self.root / "japicmp.jar"
        self.tool.write_bytes(b"tool")
        self.gradle = self.root / "gradle"
        self.gradle.mkdir()
        self.tool_pin = dict(coordinate="japicmp fixture", sha256=sha(self.tool))
        write(self.gradle / "api-baseline.json", {"tool": self.tool_pin})
        self.lock = self.gradle / "direct-api-classpaths.json"
        self.old = self.payloads(self.root / "previous", RELEASE, optional_core=True)
        self.new = self.payloads(self.repo, SNAPSHOT, optional_core=False)
        self.old_external, self.new_external = {}, {}
        for version, files in (("1", self.old_external), ("2", self.new_external)):
            path = self.root / f"logging-{version}.jar"
            path.write_bytes(version.encode())
            files[f"example:logging:{version}"] = str(path)
        self.stage_digest = "f" * 64
        self.pins = dict(version=RELEASE, revision="2" * 40, artifacts={
            name: {ext: sha(path) for ext, path in pair.items()} for name, pair in self.old.items()
        })
        self.config = dict(group=GROUP, version=SNAPSHOT, run="test-run", inputKind="snapshot",
                           expectedDigest=self.stage_digest, modules={
            name: {**{ext: str(path) for ext, path in pair.items()},
                   "previous": self.old_external, "candidate": self.new_external}
            for name, pair in self.old.items()
        })
        self.locked = {name: list(self.old_external) for name in ARTIFACTS}
        write(self.lock, self.locked)
        self.enterContext(patch.object(direct_api, "ROOT", self.root))
        self.enterContext(patch.dict(os.environ, JAPICMP_JAR=str(self.tool), EXPECTED_SHA=HEAD))
        self.enterContext(patch.object(direct_api.subprocess, "check_output",
                                      side_effect=[HEAD + "\n", "openjdk 17\n"]))
        # Consumer graphs omit the optional edge in the old runtime POM.
        consumer = {name: {} for name in ARTIFACTS}
        self.verify = self.enterContext(patch.object(direct_api, "verified_direct", return_value=(
            self.pins, self.old, self.new, self.stage_digest, consumer, consumer)))
        (self.root / "docs").mkdir()
        (self.root / "docs/stable-contract.md").write_text("\n".join(
            f"| J{i} | {module.removeprefix('hazelcast-toolkit-')} | protected | `Api` | use | test | keep |"
            for i, module in enumerate(sorted(ARTIFACTS))))
        self.compare = self.enterContext(patch.object(direct_api, "compare", return_value={
            "types": 1, "findings": [], "declarations": {"io.github.javaquasar.hazelcast.toolkit.Api": []},
        }))

    def payloads(self, directory, version, *, optional_core):
        directory.mkdir()

        def coords(name):
            return (f"<groupId>{GROUP}</groupId><artifactId>{name}</artifactId>"
                    f"<version>{version}</version>")

        pairs = {}
        for name in ARTIFACTS:
            pairs[name] = pair = {ext: directory / f"{name}.{ext}" for ext in PAYLOADS}
            deps = (f"<dependencies><dependency>{coords(CORE)}<optional>true</optional>"
                    "</dependency></dependencies>" if name == RUNTIME and optional_core else "")
            pair["pom"].write_text(f"<project>{coords(name)}{deps}</project>", encoding="utf-8")
            for ext in ("jar", "module"):
                pair[ext].write_text(f"{name}:{version}:{ext}", encoding="utf-8")
        return pairs

    def run_report(self):
        write(self.config_path, self.config)
        direct_api.main(list(map(str, (self.root / "jdk", self.config_path, self.repo, self.output))))
        return read(self.evidence)

    def test_compares_all_ten_with_separate_pom_graphs_and_reports_inputs(self):
        report = self.run_report()
        projected = self.verify.call_args.args[0]
        self.assertEqual(projected["repo"], str(self.repo))
        self.assertEqual(projected["expectedDigest"], self.stage_digest)
        self.assertEqual(projected["modules"], {
            name: {ext: str(path) for ext, path in pair.items()} for name, pair in self.old.items()
        })
        calls = {call.args[2]: call.args for call in self.compare.call_args_list}
        self.assertEqual(self.compare.call_count, 10)
        self.assertEqual(sum(report["dispositions"].values()), 10)
        for name in ARTIFACTS:
            with self.subTest(name=name):
                _, tool, _, new, before, after = calls[self.old[name]["jar"]]
                old_siblings = {RUNTIME, CORE} if name == METRICS else {CORE} if name == RUNTIME else set()
                new_siblings = {RUNTIME} if name == METRICS else set()
                self.assertEqual(tool, self.tool)
                self.assertEqual(new, self.new[name]["jar"])
                self.assertEqual(before, [self.old[x]["jar"] for x in sorted(old_siblings)]
                                 + list(map(Path, self.old_external.values())))
                self.assertEqual(after, [self.new[x]["jar"] for x in sorted(new_siblings)]
                                 + list(map(Path, self.new_external.values())))
                for lane, version, files in (("previous", RELEASE, self.old), ("candidate", SNAPSHOT, self.new)):
                    side = report["inputs"][name][lane]
                    external = self.config["modules"][name][lane]
                    self.assertEqual(side["gav"], f"{GROUP}:{name}:{version}")
                    self.assertEqual(side["external"], list(external))
                    self.assertEqual(side["hashes"], {ext: sha(path) for ext, path in files[name].items()})
                self.assertEqual(report["modules"][name]["findingCount"], 0)
        self.assertEqual(report["status"], "complete")
        self.assertEqual(report["findingCount"], 0)
        self.assertEqual(report["candidateRevision"], HEAD)
        self.assertEqual(report["revision"], self.pins["revision"])
        self.assertEqual(report["inputKind"], "snapshot")
        self.assertEqual(report["manifest"], self.stage_digest)
        self.assertEqual(report["classpathLock"], sha(self.lock))
        self.assertEqual(report["tool"], self.tool_pin)
        self.assertEqual(list(self.output.iterdir()), [self.evidence])

    def test_any_unreviewed_finding_prevents_completion_and_is_preserved(self):
        self.output.mkdir()
        write(self.evidence, {"status": "complete"})
        finding = dict(symbol="fixture.Api#send", descriptor="(Ljava/lang/String;)V", category="overload",
                       status="NEW", severity="review", binaryCompatible=True, sourceCompatible=True)
        self.compare.side_effect = lambda jdk, tool, old, *args, **kwargs: {
            "types": 1, "findings": [finding] if old == self.old[CORE]["jar"] else [],
        }
        with self.assertRaisesRegex(ValueError, "1 unreviewed API finding"):
            self.run_report()
        report = read(self.evidence)
        self.assertEqual(report["status"], "incomplete")
        self.assertEqual(report["findingCount"], 1)
        self.assertEqual(report["modules"][CORE]["findings"], [finding])
        self.assertEqual(self.compare.call_count, 10)

    def test_previous_lock_is_checked_even_if_candidate_classpath_is_valid(self):
        self.locked[CORE] = list(self.new_external)
        write(self.lock, self.locked)
        with self.assertRaisesRegex(ValueError, "Previous classpath GAVs differ.*" + CORE):
            self.run_report()
        self.compare.assert_not_called()
        self.assertEqual(read(self.evidence)["status"], "incomplete")

    def test_unpinned_tool_cannot_run(self):
        self.tool.write_bytes(b"unexpected")
        with self.assertRaisesRegex(ValueError, "Unexpected japicmp digest"):
            self.run_report()
        self.compare.assert_not_called()
        self.assertEqual(read(self.evidence)["status"], "incomplete")


if __name__ == "__main__":
    unittest.main()
