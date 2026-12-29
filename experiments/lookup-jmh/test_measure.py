import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import measure


def fixture(profile):
    forks, warmups, iterations, period = measure.PROFILES[profile]

    def metric(unit):
        return dict(scoreUnit=unit, score=forks * iterations if unit == "ops" else 1,
                    rawData=[[1] * iterations for _ in range(forks)])

    def case(suite, completion, result, mode):
        params = dict(result=result, mode=mode)
        if suite == measure.LOCAL:
            params["completion"] = completion
        return dict(benchmark=f"sample.tracing.{suite}.lookup", jmhVersion="1.37",
                    mode="avgt", threads=1, forks=forks, warmupIterations=warmups,
                    warmupTime=period, warmupBatchSize=1, measurementIterations=iterations,
                    measurementTime=period, measurementBatchSize=1, params=params,
                    jvm="java", jdkVersion="17", vmName="vm", vmVersion="17", jvmArgs=measure.FLAGS,
                    primaryMetric=metric("ns/op"), secondaryMetrics={
                        "gc.alloc.rate.norm": metric("B/op"), "lookup.ops": metric("ops")})

    return {suite: [case(suite, *key) for key in keys] for suite, keys in measure.EXPECTED.items()}


class MeasurementTest(unittest.TestCase):
    def test_hash_project_with_gradle_cache(self):
        with patch.object(measure, "command", return_value="a" * 40), patch.dict("os.environ", {}, clear=True):
            self.assertEqual(len(measure.identity()["source_sha256"]), 64)

    def test_complete(self):
        for profile in measure.PROFILES:
            self.assertEqual(len(measure.verify(profile, fixture(profile))["rows"]), 22)

    def test_smoke_is_not_full(self):
        with self.assertRaises(ValueError):
            measure.verify("full", fixture("smoke"))

    @patch.dict("os.environ", {}, clear=True)
    def test_full_requires_host_record(self):
        with self.assertRaisesRegex(ValueError, "LOOKUP_LOAD"):
            measure.host_info("full")

    def test_bad_evidence(self):
        for mutate in (
            lambda cases: cases.pop(),
            lambda cases: cases.append(cases[0]),
            lambda cases: cases[0].update(vmName="different VM"),
            lambda cases: cases[0].update(jvmArgs=[]),
            lambda cases: cases[0]["primaryMetric"]["rawData"].pop(),
            lambda cases: cases[0]["primaryMetric"]["rawData"][0].pop(),
            lambda cases: cases[0]["primaryMetric"].update(scoreUnit="ms/op"),
            lambda cases: cases[0]["primaryMetric"].update(score=2),
            lambda cases: cases[0]["secondaryMetrics"]["lookup.ops"].update(score=1),
            lambda cases: cases[0]["secondaryMetrics"]["lookup.ops"].update(score=0),
            lambda cases: cases[0]["secondaryMetrics"]["gc.alloc.rate.norm"].update(score=float("nan")),
        ):
            reports = fixture("full")
            mutate(reports[measure.LOOPBACK])
            with self.subTest(line=mutate.__code__.co_firstlineno), self.assertRaises(ValueError):
                measure.verify("full", reports)

    def test_mixed_checkout(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(measure, "identity", side_effect=["a", "b"]), \
                patch.object(measure, "run_suite", return_value=(["graph"], [])):
            with self.assertRaisesRegex(ValueError, "Source changed"):
                measure.run("smoke", Path(temp) / "new")

    def test_refuses_to_overwrite(self):
        with tempfile.TemporaryDirectory() as temp, self.assertRaises(FileExistsError):
            measure.run("smoke", Path(temp))
