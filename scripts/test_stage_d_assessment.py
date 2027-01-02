"""Incomplete and mixed evidence must not qualify a Stage D rehearsal."""
from copy import deepcopy
import unittest

from api_inputs import ARTIFACTS, PAYLOADS
from stage_d_assessment import check_distribution, check_reconnect, check_boundaries, check_evolution, EXPECTED


class StageDTests(unittest.TestCase):
    def test_candidate_metadata_cannot_come_from_another_build(self):
        manifest = {f"io/github/javaquasar/{name}/0.65.0/{name}-0.65.0.{ext}": "b" * 64
                    for name in ARTIFACTS for ext in PAYLOADS}
        hashes = {name: dict.fromkeys(PAYLOADS, "b" * 64) for name in ARTIFACTS}
        check_distribution(manifest, hashes, "0.65.0")
        hashes["hazelcast-toolkit-core"]["module"] = "c" * 64
        with self.assertRaises(ValueError):
            check_distribution(manifest, hashes, "0.65.0")

    def test_require_read_only_rollback_on_the_same_member(self):
        ready = dict(member="seed", pid="19", port="7711", phase="ready")
        rows = [ready] + [dict(ready, phase=phase, revision=revision, label=label, puts=puts)
                          for phase, (revision, label, puts) in EXPECTED.items()]
        check_evolution(dict(checkpoints=rows, stopped=True))
        for change in (dict(member="other"), dict(puts="3"), dict(label="absent")):
            invalid = deepcopy(rows)
            invalid[3].update(change)
            with self.assertRaises(ValueError):
                check_evolution(dict(checkpoints=invalid, stopped=True))
        with self.assertRaises(ValueError):
            check_evolution(dict(checkpoints=rows, stopped=False))

    def test_asymmetric_freshness_is_an_observation_not_a_pass_for_strict_reads(self):
        row = dict(status="NOT_CONVERGED", samples=5, stale=[0, 4], unavailable=[0, 1], fresh=[5, 0])
        check_reconnect(row)
        for override in (dict(status="CONVERGED"), dict(samples=0), dict(fresh=[5, 1]),
                         dict(stale=[0, -1]), dict(unavailable=[False, 1]), dict(fresh=[5])):
            with self.subTest(override=override), self.assertRaises(ValueError):
                check_reconnect(dict(row, **override))

    def test_timeout_and_reused_member_are_not_edition_evidence(self):
        pairs = []
        for i in (5, 6):
            pairs.append(dict(seedVersion=f"5.{i}.0", attempted=f"5.{i+1}.0", phase="passed",
                         seed=f"seed{i}", restored=f"peer{i}",
                         rejection=f"Joining node's version 5.{i+1}.0 is not compatible with cluster version 5.{i} "
                                   "(Rolling Member Upgrades are only supported in Hazelcast Enterprise)"))
        check_boundaries(pairs)
        for change in (dict(restored="seed5"), dict(rejection="timeout"), dict(phase="failed")):
            invalid = deepcopy(pairs)
            invalid[0].update(change)
            with self.assertRaises(ValueError):
                check_boundaries(invalid)
        with self.assertRaises(ValueError):
            check_boundaries(pairs[:1])
