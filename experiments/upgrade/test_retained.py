"""Cold restart success must not qualify a retained rollback."""
import io
from pathlib import Path
import queue
import subprocess
import tempfile
import unittest
import uuid
from contextlib import nullcontext
from copy import deepcopy
from unittest.mock import MagicMock, patch

import direct
import retained
import test_direct
import upgrade


def retained_report(boot, spring, identity, hashes):
    samples = test_direct.DirectReports()
    samples.setUp()
    samples.identity = identity
    cold = samples.report(boot)
    graph = cold["classpaths"]
    for lane in graph.values():
        lane["javax.cache:cache-api"] = ["1.1.1", "f" * 64]
    for name in upgrade.toolkit_modules(boot):
        graph["candidate"][upgrade.GROUP + ":" + name][1] = hashes[name]["jar"]
    report = dict(upgrade.report_identity(identity), boot=spring, classpaths=graph, phase="passed",
                  source=cold["source"], published=cold["published"], descriptor=cold["descriptor"],
                  consumer="d" * 64, memberJar="e" * 64, run=uuid.uuid4().hex, elapsedMs=550,
                  negative=dict(run=uuid.uuid4().hex))
    if "inputKind" in report:
        report["candidateHashes"] = hashes
    else:
        report["inputKind"] = "snapshot"
    for negative, case in ((False, report), (True, report["negative"])):
        sequence = case["run"]
        stamp = retained.challenge(report, sequence)
        runs = [uuid.uuid4().hex for _ in direct.PHASES]
        digests = retained.values(sequence, stamp, runs)
        server = dict(member=str(uuid.uuid4()), port="54321", pid="10")
        case.update(stopped=True, expected=digests, launches=[], checkpoints=[dict(server, phase="ready")])
        for i, phase in enumerate(direct.PHASES):
            lost = negative and i == 2
            data = "A" if i == 0 else None if lost else "B"
            row = dict(server, clients="0", phase=phase, size="1" if lost else "2",
                       puts="2" if i == 0 else "3", removals="1" if lost else "0",
                       data=digests[data] if data else "absent", control=digests["C"])
            if lost:
                case["checkpoints"].append(dict(row, phase="remove"))
            case["checkpoints"].append(row)
            ops = retained.operations(phase, lost)
            result = dict(server, phase=phase, run=runs[i], boot=boot, client=str(uuid.uuid4()), java="17.0.12",
                          sequence=sequence, challenge=stamp, cluster="retained-" + sequence,
                          cache="retained-" + sequence, dataKey="data-" + sequence, controlKey="control-" + sequence,
                          control=str(negative).lower(), provider=retained.PROVIDER, mode="client", springMode="jcache",
                          jcacheOwner="client", cacheSharing="raw-spring", shutdown="verified",
                          result="missing-B" if lost else "ok", ops=",".join(name for name, kind in ops))
            result["pid"] = str(11 + i)
            if phase == "candidate" and not negative:
                result["failedMigration"] = "invalid-cache-mode:rejected:closed"
            for n, (op, kind) in enumerate(ops, 1):
                result[f"op.{n}"] = digests[kind] if kind else "absent"
                result[f"op.{n}.reads"] = "1" if kind and ".get:" in op else "0"
                result[f"op.{n}.writes"] = "1" if ".put:" in op else "0"
            runtime = graph["candidate" if i == 1 else "baseline"]
            loaded = {k: list(runtime[upgrade.GROUP + ":" + k]) for k in upgrade.toolkit_modules(boot)}
            case["launches"].append(dict(phase=phase, result=result, consumer=report["consumer"],
                                         loaded=loaded, elapsedMs=50))
    return report


class RetainedReports(unittest.TestCase):
    def setUp(self):
        self.samples = test_direct.DirectReports()
        self.samples.setUp()
        self.samples.identity["candidate"] = "0.59.0-SNAPSHOT"

    def test_cold_restart_is_not_retention(self):
        s = self.samples
        report = s.report("3")
        args = (report, "3", s.boots["3"], s.identity, s.pins, s.hashes)
        direct.validate(*args)
        with self.assertRaisesRegex(ValueError, "retained"):
            retained.validate(*args)

    def test_require_exact_reads_member_continuity_and_loss_control(self):
        s = self.samples
        args = ("3", s.boots["3"], s.identity)
        report = retained_report(*args, s.hashes)
        retained.validate(report, *args, s.pins, s.hashes)
        a, b, c = report["launches"]
        for path, value in [
                (("launches", 1, "result", "failedMigration"), "accepted"),
                (("checkpoints", 2, "member"), str(uuid.uuid4())),
                (("checkpoints", 3, "puts"), "4"), (("elapsedMs",), 0),
                (("negative", "failure"), {"error": "TimeoutExpired"}), (("negative", "phase"), "failed"),
                (("checkpoints", 1, "clients"), "1"), (("checkpoints", 3, "size"), "3"),
                (("checkpoints", 2, "data"), report["expected"]["A"]),
                (("negative", "checkpoints", 3, "control"), "absent"),
                (("negative", "launches", 2, "result", "result"), "crash"),
                (("negative", "launches", 2, "result", "op.1"), report["expected"]["B"]),
                (("negative", "stopped"), False), (("negative", "run"), report["run"]),
                (("launches", 2, "loaded"), b["loaded"]), (("launches", 0, "consumer"), "a" * 64),
                (("launches", 2, "result", "op.1"), report["expected"]["A"]),
                (("launches", 2, "result", "op.1.writes"), "1"),
                (("launches", 1, "result", "op.1.reads"), "0"),
                (("launches", 1, "result", "ops"), "spring.put:data,raw.get:data"),
                (("launches", 1, "result", "client"), a["result"]["client"]),
                (("launches", 2, "result", "run"), a["result"]["run"]),
                (("launches", 2, "result", "cache"), "other"),
                (("launches", 2, "result", "shutdown"), "skipped"),
                (("launches",), [a, c, b]), (("memberJar",), "f" * 64)]:
            copy = deepcopy(report)
            target = copy
            for key in path[:-1]:
                target = target[key]
            target[path[-1]] = value
            with self.subTest(path=path), self.assertRaises(ValueError):
                retained.validate(copy, *args, s.pins, s.hashes)


class SupervisorFailures(unittest.TestCase):
    def test_abort_does_not_launch_another_client_or_leave_a_live_member(self):
        ready = "RETAINED phase=ready pid=11 port=54001 member=" + str(uuid.uuid4()) + "\n"
        for problem in ("readiness", "early-exit", "timeout", "interrupt"):
            with self.subTest(problem=problem), tempfile.TemporaryDirectory() as tmp:
                work = Path(tmp)
                inputs = work / "inputs.json"
                upgrade.write(inputs, {"jdk": "jdk", "boot": "3"})
                child = MagicMock(pid=11)
                child.__enter__.return_value = child
                child.poll.return_value = 1 if problem == "early-exit" else None
                child.stdout = io.StringIO("" if problem == "early-exit" else ready)
                error = {"readiness": queue.Empty(), "early-exit": ValueError(),
                         "timeout": subprocess.TimeoutExpired("private path", 150),
                         "interrupt": KeyboardInterrupt()}[problem]

                def start(config, folder, report):
                    digest = upgrade.sha(inputs)
                    files = dict.fromkeys(retained.MEMBER_DEPS, inputs)
                    graph = {name: ["test", digest] for name in files}
                    report.update(run=uuid.uuid4().hex, consumer=digest, memberJar=digest,
                                  classpaths={"baseline": graph})
                    retained.run_sequence(config, folder, {}, report, report, (inputs, inputs),
                                          {"baseline": (files, {})}, False)

                timeout = patch("queue.Queue.get", side_effect=error) if problem == "readiness" else nullcontext()
                with patch("retained.rehearse", side_effect=start), patch("subprocess.Popen", return_value=child), \
                        patch("upgrade.execute", side_effect=error) as launch, timeout:
                    with self.assertRaises(type(error)):
                        retained.main(inputs)
                self.assertEqual(launch.call_count, int(problem in ("timeout", "interrupt")))
                if problem == "early-exit":
                    child.kill.assert_not_called()
                else:
                    child.kill.assert_called_once()
                    child.wait.assert_called_once_with(timeout=10)
                evidence = upgrade.read(work / "report.json")
                self.assertEqual(evidence["phase"], "failed")
                self.assertEqual(evidence["failure"]["error"], type(error).__name__)
                self.assertNotIn("private path", str(evidence))
