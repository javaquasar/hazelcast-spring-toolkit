import unittest

from check_expiry_trace import CASES, replay, verify

CONNECTED = [
    "direct CLIENT_CONNECTED", "OPEN 1 101 201", "reader CLIENT_CONNECTED", "BASE 1 201",
    "OPEN 2 102 202", "CLOSE 2 EOF", "END 1 201", "reader STOP", "reader SHUTTING_DOWN",
    "CLOSE 1 EOF", "reader CLIENT_DISCONNECTED", "direct STOP", "direct SHUTTING_DOWN", "CLOSED",
]
OUTAGE = CONNECTED[:4] + [
    "BLOCK", "CLOSE 1 BLOCK", "reader CLIENT_DISCONNECTED", "REJECT 103", "REOPEN",
    "OPEN 2 102 202", "reader CLIENT_CONNECTED", "END 2 202",
    "reader STOP", "reader SHUTTING_DOWN", "CLOSE 2 EOF",
] + CONNECTED[10:]


def numbered(events):
    return [f"seq={i} ns={i} {event}" for i, event in enumerate(events, 1)]


class TraceTest(unittest.TestCase):
    def test_records_are_complete_and_ordered(self):
        records = numbered(CONNECTED)
        replay("connected", records)
        for faulty in [records[:4] + records[5:], records[:5] + records[4:],
                       records[:4] + records[4:6][::-1] + records[6:], records[-1:],
                       records[:-1], [], records[:-1] + ["seq=14 ns=1 CLOSED"]]:
            with self.subTest(faulty=faulty), self.assertRaises(ValueError):
                replay("connected", faulty)

    def test_rejects_ambiguous_or_replaced_reader_even_if_renumbered(self):
        for old, new in [("OPEN 2 102 202", "OPEN 1 102 202"), ("BASE 1 201", "BASE 1 202"),
                         ("CLOSE 2 EOF", "CLOSE 1 EOF"), ("END 1 201", "END 2 201"),
                         ("reader STOP", "reader CLIENT_DISCONNECTED"),
                         ("direct STOP", "direct CLIENT_DISCONNECTED"), ("END 1 201", "END")]:
            with self.subTest(old=old), self.assertRaises(ValueError):
                replay("connected", numbered([new if event == old else event for event in CONNECTED]))
        for missing in ("BASE 1 201", "CLOSE 2 EOF", "END 1 201", "CLOSE 1 EOF"):
            with self.subTest(missing=missing), self.assertRaises(ValueError):
                replay("connected", numbered([e for e in CONNECTED if e != missing]))

    def test_disconnect_requires_gate_and_retry(self):
        replay("outage-ttl-1", numbered(OUTAGE))
        for missing in ("BLOCK", "CLOSE 1 BLOCK", "REJECT 103", "REOPEN", "reader CLIENT_DISCONNECTED"):
            with self.subTest(missing=missing), self.assertRaises(ValueError):
                replay("outage-ttl-1", numbered([e for e in OUTAGE if e != missing]))
        with self.assertRaises(ValueError):
            replay("connected", numbered(OUTAGE))
        replacement = OUTAGE[:11] + ["CLOSE 2 EOF", "OPEN 3 103 203", "END 3 203",
                                     "reader STOP", "reader SHUTTING_DOWN", "CLOSE 3 EOF"] + OUTAGE[15:]
        with self.assertRaises(ValueError):
            replay("outage-ttl-1", numbered(replacement))

    def test_control_history_cannot_be_missing_or_substituted(self):
        labels = ("extra", "replaced")

        def lines(label, events):
            prefix = f"case={label} run={label} invocation=local "
            return ["EXPIRY_SAMPLE " + prefix + "observation-end"] + [
                "EXPIRY_TRACE " + prefix + event for event in numbered(events)]

        extra, replaced = lines("extra", CONNECTED), lines("replaced", OUTAGE)
        verify(replaced + extra, "local", labels)
        for faulty in [[], extra, replaced, extra[1:] + replaced,
                       lines("extra", CONNECTED[:4] + CONNECTED[6:]) + replaced,
                       lines("extra", OUTAGE) + replaced, extra + lines("replaced", CONNECTED)]:
            with self.subTest(faulty=faulty), self.assertRaises(ValueError):
                verify(faulty, "local", labels)

    def test_case_identity_and_invocation(self):
        lines = []
        for i, label in enumerate(CASES):
            prefix = f"case={label} run={i} invocation=test "
            lines.append("EXPIRY_SAMPLE " + prefix + "observation-end")
            events = OUTAGE if label.startswith("outage") else CONNECTED
            lines.extend("EXPIRY_TRACE " + prefix + event for event in numbered(events))
        verify(lines, "test")
        for old, new in [("case=connected ", "case=connected-hot "), ("run=0", "run=1"),
                         ("invocation=test", "invocation=old")]:
            with self.subTest(old=old), self.assertRaises(ValueError):
                verify(lines[:1] + [lines[1].replace(old, new)] + lines[2:], "test")


if __name__ == "__main__":
    unittest.main()
