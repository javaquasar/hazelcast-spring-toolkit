import copy
import unittest
from unittest.mock import patch
from pathlib import Path
import subprocess
import tempfile
from uuid import uuid4

import evidence as ev
import native


def report(slot):
    digest = "d" * 64
    runs = {}
    for name, (mode, case) in ev.CASES.items():
        connected = case not in ("missingIndex", "drift")
        runs[name] = dict(mode=mode, case=case, outcome="pass", nonce=str(uuid4()),
                          client=str(uuid4()) if connected else "", port=44000 + len(runs),
                          ready_ms=200 if connected else 0, departed=connected,
                          exit=int(case != "success"), diagnostic=ev.DIAGNOSTICS[case],
                          callbacks=int(case == "success"))
        if mode == "native":
            runs[name]["executable"] = digest
    compilation = str(uuid4())
    data = dict(candidate="a" * 40, workflow="b" * 40, run="10", attempt="1",
                stage=digest, slot=slot, compilation=compilation, compiler=ev.COMPILER,
                target=f"catalog-client-{slot}-{compilation}", compiler_log=slot.lower() * 64,
                vendor="Temurin", runner_version="1",
                member=ev.MEMBER, arch="x86-64-v3", runner="ubuntu-24.04", jdk="17.0.21.1",
                flags=ev.FLAGS, tests=19, launches=runs, seconds=100, rss_gb=3.0,
                dependencies={gav: digest for gav in ev.REQUIRED},
                inputs={path: digest for path in ev.RESOURCES},
                outputs={"catalog-client": dict(bytes=100, sha256=digest)})
    data["binding"] = ev.binding(data)
    return data


class EvidenceTest(unittest.TestCase):
    def test_equal_binaries_can_be_independent(self):
        ev.compare(report("A"), report("B"))

    def test_incomplete_or_inconsistent(self):
        for change in (
                lambda r: r["launches"].pop("native2"),
                lambda r: r["launches"]["native1"].update(mode="jvm"),
                lambda r: r["launches"]["native1"].update(outcome="skipped"),
                lambda r: r["launches"]["native1"].update(callbacks=0),
                lambda r: r["launches"]["native1"].update(executable="b" * 64),
                lambda r: r["launches"]["nativeMissingCodec"].update(diagnostic="CATALOG_EVENT_MISSING"),
                lambda r: r["launches"]["nativeWrongMap"].update(exit=0),
                lambda r: r["launches"]["native2"].update(departed=False),
                lambda r: r["launches"]["drift"].update(departed=True),
                lambda r: r.update(compilation=str(uuid4())),
                lambda r: r["launches"]["native2"].update(nonce=r["launches"]["native1"]["nonce"]),
                lambda r: r.update(tests=0),
                lambda r: r.update(rss_gb=float("nan")),
                lambda r: r["outputs"].clear(),
                lambda r: r["inputs"].pop(ev.RESOURCES[0]),
                lambda r: r.update(attempt="2"),
                lambda r: r.update(candidate="c" * 40),
                lambda r: r.update(stage="e" * 64),
                lambda r: r.update(slot="A")):
            b = report("B")
            change(b)
            with self.subTest(line=change.__code__.co_firstlineno), self.assertRaises(ValueError):
                ev.compare(report("A"), b)

    def test_copied_record(self):
        a = report("A")
        b = copy.deepcopy(a)
        b["slot"] = "B"
        with self.assertRaises(ValueError):
            ev.compare(a, b)
        b["compilation"] = str(uuid4())
        with self.assertRaises(ValueError):
            ev.compare(a, b)

    def test_reused_compiler_output(self):
        a, b = report("A"), report("B")
        b["compiler_log"] = a["compiler_log"]
        b["binding"] = ev.binding(b)
        with self.assertRaisesRegex(ValueError, "independent builds"):
            ev.compare(a, b)

    def test_changed_input_tree(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            original = native.inventory(root)
            (root / "extra.jar").touch()
            self.assertNotEqual(original, native.inventory(root))

    @unittest.skipIf(native.os.name == "nt", "Requires ordinary symlink permissions")
    def test_rejects_symlink(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "extra.jar").symlink_to(root / "absent")
            with self.assertRaisesRegex(ValueError, "Symlink"):
                native.inventory(root)

    def test_cancellation_and_timeout_remove_only_owned_container(self):
        for error in (KeyboardInterrupt(), subprocess.TimeoutExpired("docker", 1)):
            with patch("native.subprocess.run", side_effect=[error, None]) as run:
                with self.assertRaises(type(error)):
                    native.docker(ev.MEMBER, [], [], 1)
                command = run.call_args_list[0].args[0]
                name = command[command.index("--name") + 1]
                run.assert_called_with(["docker", "rm", "-f", name], timeout=20, check=False)
