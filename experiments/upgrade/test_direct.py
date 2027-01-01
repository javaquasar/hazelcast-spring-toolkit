"""Direct evidence cannot be replaced with a historical pair or a replay."""
from copy import deepcopy
from pathlib import Path
import tempfile
import unittest
import uuid

import direct
import upgrade
from direct_inputs import descriptor, descriptor_digest


class DirectReports(unittest.TestCase):
    def setUp(self):
        self.pins = descriptor()
        self.identity = dict(candidate="0.56.0-SNAPSHOT", candidateRevision="a" * 40,
                             manifest="b" * 64, verificationRun="100-2")
        # Same bytes across releases: lane identity must still be checked.
        self.hashes = self.pins["artifacts"]
        self.boots = {"2": "2.7.18", "3": "3.5.7", "4": "4.0.0"}

    def report(self, boot):
        version = self.boots[boot]
        sequence = uuid.uuid4().hex
        rows, graphs = [], {}
        profiles = direct.profiles_for(boot)
        for phase in direct.PHASES:
            release = phase != "candidate"
            revision = self.pins["version"] if release else self.identity["candidate"]
            loaded = {name: [revision, self.hashes[name]["jar"]] for name in upgrade.toolkit_modules(boot)}
            graph = {upgrade.GROUP + ":" + k: v for k, v in loaded.items()}
            for name in ("hazelcast", "hazelcast-spring"):
                graph["com.hazelcast:" + name] = ["5.7.0", "1" * 64]
            graph["org.springframework.boot:spring-boot"] = [version, "2" * 64]
            if boot == "2":
                graph["org.slf4j:slf4j-api"] = ["1.7.36", "3" * 64]
                graph["ch.qos.logback:logback-classic"] = ["1.2.12", "4" * 64]
            graphs["baseline" if release else phase] = graph
            result = dict(upgrade.EXPECTED[boot], phase=phase, sequence=sequence,
                          challenge=direct.challenge(self.identity, boot, "c" * 64),
                          java="17.0.12+7", cluster=phase, run=uuid.uuid4().hex,
                          recovery="miss-refilled-read", sentinel="absent" if release else "written")
            rows.append(dict(phase=phase, consumer="c" * 64, profiles=profiles, result=result, loaded=loaded))
        return dict(phase="passed", boot=version, published=self.pins["version"], source=self.pins["revision"],
                    candidate=self.identity["candidate"], descriptor=descriptor_digest(), stage=self.identity["manifest"],
                    verificationRun=self.identity["verificationRun"], revision=self.identity["candidateRevision"],
                    consumer="c" * 64, profiles=profiles, classpaths=graphs, run=sequence, launches=rows)

    def verify(self, report):
        direct.validate(report, "3", self.boots["3"], self.identity, self.pins, self.hashes)

    def test_requires_fresh_three_step_sequence(self):
        report = self.report("3")
        self.verify(report)
        a, b, c = report["launches"]
        for rows in ([a, b], [a, a, b], [a, b, a], [b, a, c], [a, b, c, c]):
            with self.assertRaises(ValueError):
                self.verify(dict(report, launches=rows))
        for key in ("phase", "boot", "published", "source", "descriptor", "candidate", "stage",
                    "revision", "verificationRun", "profiles", "consumer", "run"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.verify(dict(report, **{key: "stale"}))

    def test_rejects_replayed_results_and_incomplete_recovery(self):
        report = self.report("3")
        a, b, c = report["launches"]
        for key, value in (("run", a["result"]["run"]), ("cluster", b["result"]["cluster"]),
                           ("sequence", "0" * 32), ("java", "17.0.11"), ("shutdown", "skipped"),
                           ("sentinel", "written"), ("recovery", "skipped"), ("phase", "baseline")):
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.verify(dict(report, launches=[a, b, dict(c, result=dict(c["result"], **{key: value}))]))
        for changes in (dict(consumer="d" * 64), dict(profiles={}), dict(loaded=b["loaded"]), dict(loaded={})):
            with self.assertRaises(ValueError):
                self.verify(dict(report, launches=[a, b, dict(c, **changes)]))
        with self.assertRaises(ValueError):
            self.verify(dict(report, launches=[a, dict(b, loaded=a["loaded"]), c]))
        self.identity["verificationRun"] = "100-3"
        with self.assertRaises(ValueError):
            self.verify(dict(report, verificationRun="100-3"))

    def test_rejects_changed_graph_or_candidate_digest(self):
        boot2 = self.report("2")
        for graph in boot2["classpaths"].values():
            graph["org.slf4j:slf4j-api"][0] = "2.0.16"
        with self.assertRaisesRegex(ValueError, "logging"):
            direct.validate(boot2, "2", self.boots["2"], self.identity, self.pins, self.hashes)
        for module in ("org.springframework.boot:spring-boot", "io.github.javaquasar:hazelcast-toolkit-core"):
            for action in ("drop", "drift"):
                report = self.report("3")
                graph = report["classpaths"]["candidate"]
                if action == "drop":
                    del graph[module]
                else:
                    graph[module][1] = "d" * 64
                with self.assertRaises(ValueError):
                    self.verify(report)

    def test_exact_matrix_bound_to_api_inputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            api = root / "api-compatibility"
            api.mkdir()
            inputs = {k: {"candidate": {"hashes": v}} for k, v in self.hashes.items()}
            upgrade.write(api / "report.json", dict(self.identity, inputs=inputs))
            def verify():
                return direct.verify_matrix(root, self.boots, self.identity)
            for boot in self.boots:
                with self.assertRaises(ValueError):
                    verify()
                folder = root / f"direct-boot-{boot}-100-2"
                folder.mkdir()
                upgrade.write(folder / "report.json", self.report(boot))
            self.assertEqual(verify(), 3)
            extra = root / "direct-boot-3-100-1"
            extra.mkdir()
            with self.assertRaises(ValueError):
                verify()
            extra.rmdir()
            stale = deepcopy(inputs)
            stale["hazelcast-toolkit-core"]["candidate"]["hashes"]["jar"] = "d" * 64
            upgrade.write(api / "report.json", dict(self.identity, inputs=stale))
            with self.assertRaises(ValueError):
                verify()


if __name__ == "__main__":
    unittest.main()
