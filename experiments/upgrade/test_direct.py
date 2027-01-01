"""Direct evidence cannot be replaced with a historical pair or a replay."""
from copy import deepcopy
from pathlib import Path
import tempfile
import unittest
import uuid

import callers
from callers_test import sample_graphs, sample_report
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
        return dict(self.final_fields(), phase="passed", boot=version, published=self.pins["version"],
                    source=self.pins["revision"],
                    candidate=self.identity["candidate"], descriptor=descriptor_digest(), stage=self.identity["manifest"],
                    verificationRun=self.identity["verificationRun"], revision=self.identity["candidateRevision"],
                    consumer="c" * 64, profiles=profiles, classpaths=graphs, run=sequence, launches=rows)

    def final_fields(self):
        if "inputKind" not in self.identity:
            return {}
        return {key: self.identity[key] for key in ("inputKind", "bundleSha256")} | dict(candidateHashes=self.hashes)

    def historical(self, boot):
        before, _ = sample_graphs()
        pins = upgrade.read(upgrade.ROOT / "gradle/api-baseline.json")
        external = {key: value for key, value in before.items() if not key.startswith(upgrade.GROUP + ":")}
        external.update({"com.hazelcast:hazelcast-spring": ["5.7.0", "1" * 64],
                         "org.springframework.boot:spring-boot": [self.boots[boot], "2" * 64]})
        before, after = dict(external), dict(external)
        for name in upgrade.toolkit_modules(boot):
            key = f"{upgrade.GROUP}:{name}"
            before[key] = [pins["version"], pins["artifacts"][name]["jar"]]
            after[key] = [self.identity["candidate"], self.hashes[name]["jar"]]
        run = str(uuid.uuid4())
        evidence = sample_report(boot, before, after)
        ids = {}
        for cases in evidence.values():
            for record in cases.values():
                info = record["compile"]
                info.update(outerRun=run, run=ids.setdefault(info["run"], uuid.uuid4().hex))
                if "runtime" in record:
                    record["runtime"].update(run=uuid.uuid4().hex,
                                             compileStamp=callers._compile_stamp(info, record["caller"]))
        loaded = [{name: graph[f"{upgrade.GROUP}:{name}"][1] for name in upgrade.toolkit_modules(boot)}
                  for graph in (before, after)]
        report = dict(self.final_fields(), phase="passed", boot=self.boots[boot], published=pins["version"],
                      source=pins["revision"], candidate=self.identity["candidate"], stage=self.identity["manifest"],
                      verificationRun=self.identity["verificationRun"], revision=self.identity["candidateRevision"],
                      consumer="c" * 64, profiles=direct.profiles_for(boot), run=run,
                      classpaths=dict(baseline=before, candidate=after), loaded=dict(zip(("baseline", "candidate"), loaded)),
                      control=upgrade.EXPECTED[boot], upgrade=upgrade.EXPECTED[boot],
                      baselineAsCandidate="rejected", callers=evidence)
        if boot == "2":
            report.update(mutation="d" * 64, shadow=dict(rejected="NATIVE_PROFILE_REQUIRED"),
                          negative=dict(rejected="NATIVE_MANAGER_REQUIRED"))
        if boot == "3":
            report["negative"] = dict(rejected="JCACHE_PROFILE_REQUIRED")
        report["launches"] = []
        for phase in upgrade.historical_phases(boot):
            binary = report["mutation"] if boot == "2" and phase in ("shadow", "negative") else report["consumer"]
            nonce = upgrade.historical_nonce(self.identity, boot, run, phase, binary)
            report["launches"].append(dict(phase=phase, run=nonce, consumer=binary,
                                           loaded=loaded[phase == "candidate"]))
        return report

    def test_final_matrix_requires_both_lanes_on_one_attempt(self):
        self.identity.update(candidate="0.57.0", inputKind="signed", bundleSha256="e" * 64)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            reports = {root / f"boot{boot}/report.json": self.historical(boot) for boot in self.boots}
            reports.update({root / f"direct/boot{boot}/report.json": self.report(boot) for boot in self.boots})
            for path, report in reports.items():
                path.parent.mkdir(parents=True)
                upgrade.write(path, report)
            self.assertEqual(direct.verify_final(root, self.boots, self.identity, self.hashes), 3)

            path = root / "boot2/report.json"
            extra = root / "direct/boot3-copy"
            extra.mkdir()
            with self.assertRaisesRegex(ValueError, "unexpected upgrade report set"):
                direct.verify_final(root, self.boots, self.identity, self.hashes)
            extra.rmdir()
            for changes in (dict(verificationRun="100-1"), dict(inputKind="rehearsal", bundleSha256=""),
                            dict(phase="callers"), dict(shadow={}), dict(callers={}), dict(candidateHashes={}),
                            dict(launches=reports[path]["launches"][::-1])):
                with self.subTest(changes=changes), self.assertRaises(ValueError):
                    upgrade.write(path, dict(reports[path], **changes))
                    direct.verify_final(root, self.boots, self.identity, self.hashes)
            retry = dict(self.identity, verificationRun="100-3")
            upgrade.write(path, dict(reports[path], verificationRun=retry["verificationRun"]))
            with self.assertRaisesRegex(ValueError, "Stale or inconsistent historical launch"):
                direct.verify_final(root, self.boots, retry, self.hashes)
            upgrade.write(path, reports[path])
            altered = deepcopy(reports[path])
            jar = "hazelcast-toolkit-core"
            for lane in ("baseline", "candidate"):
                drift = deepcopy(altered)
                drift["classpaths"][lane][f"{upgrade.GROUP}:{jar}"][1] = "f" * 64
                drift["loaded"][lane][jar] = "f" * 64
                with self.subTest(lane=lane), self.assertRaisesRegex(ValueError, "Wrong toolkit JAR"):
                    upgrade.write(path, drift)
                    direct.verify_final(root, self.boots, self.identity, self.hashes)
            upgrade.write(path, reports[path])
            direct_path = root / "direct/boot3/report.json"
            replay = deepcopy(reports[direct_path])
            replay["launches"][0]["result"]["run"] = reports[path]["launches"][0]["run"]
            upgrade.write(direct_path, replay)
            with self.assertRaisesRegex(ValueError, "Reused upgrade run"):
                direct.verify_final(root, self.boots, self.identity, self.hashes)
            upgrade.write(direct_path, reports[direct_path])
            path.unlink()
            with self.assertRaises(ValueError):
                direct.verify_final(root, self.boots, self.identity, self.hashes)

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
