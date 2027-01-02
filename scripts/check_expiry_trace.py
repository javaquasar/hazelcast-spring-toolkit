"""Replay the relay and callback history independently of the test verdict."""
import re
import sys
import xml.etree.ElementTree as ET

CASES = ("connected", "connected-hot", "outage-no-ttl-1", "outage-ttl-1",
         "outage-no-ttl-2", "outage-ttl-2")


def require(ok, detail):
    if not ok:
        raise ValueError(f"Inconclusive expiry trace: {detail}")


def replay(label, records):
    outage = label.startswith("outage-") or label == "replaced"
    active = {}
    last_id = last_ns = 0
    base = connected = None
    extra = False
    blocked = rejected = ended = False
    stages = []
    for index, record in enumerate(records, 1):
        match = re.fullmatch(r"seq=(\d+) ns=(\d+) (.+)", record)
        require(match and int(match[1]) == index and int(match[2]) >= last_ns, record)
        last_ns = int(match[2])
        event = match[3]
        if opened := re.fullmatch(r"OPEN (\d+) (\d+) (\d+)", event):
            pair, downstream, upstream = map(int, opened.groups())
            require(not blocked and not ended and pair == last_id + 1 and
                    0 < downstream <= 65535 and 0 < upstream <= 65535 and
                    upstream not in active.values(), record)
            active[pair] = upstream
            extra |= base is not None and base in active and not ended
            last_id = pair
        elif closed := re.fullmatch(r"CLOSE (\d+) (BLOCK|EOF|ERROR|TEARDOWN)", event):
            pair = int(closed[1])
            require(pair in active and blocked == (closed[2] == "BLOCK") and
                    (ended or closed[2] != "TEARDOWN"), record)
            del active[pair]
        elif check := re.fullmatch(r"(BASE|END) (\d+) (\d+)", event):
            pair = int(check[2])
            require(not blocked and active == {pair: int(check[3])} and pair == connected, record)
            if check[1] == "BASE":
                base = pair
            else:
                require(base is not None and (pair != base) == outage, record)
                ended = True
            stages.append(check[1])
        elif event == "BLOCK":
            require(base in active, record)
            blocked = True
            stages.append(event)
        elif re.fullmatch(r"REJECT [1-9]\d*", event):
            require(blocked and not active, record)
            rejected = True
        elif event == "REOPEN":
            require(blocked and rejected and not active, record)
            blocked = False
            stages.append(event)
        elif event == "CLOSED":
            require(not active and index == len(records), record)
            stages.append(event)
        elif event == "reader CLIENT_CONNECTED":
            require(len(active) == 1 and not blocked, record)
            connected = next(iter(active))
            stages.append(event)
        elif event in ("direct CLIENT_DISCONNECTED", "reader CLIENT_DISCONNECTED"):
            if ended:
                require(stages[-1] == event.split()[0] + " SHUTTING_DOWN", record)
            else:
                require(blocked and not active, record)
            stages.append(event)
        else:
            require(event in ("direct CLIENT_CONNECTED", "reader STOP", "direct STOP",
                              "reader SHUTTING_DOWN", "direct SHUTTING_DOWN"), record)
            stages.append(event)

    expected = ["direct CLIENT_CONNECTED", "reader CLIENT_CONNECTED", "BASE"]
    if outage:
        expected += ["BLOCK", "reader CLIENT_DISCONNECTED", "REOPEN", "reader CLIENT_CONNECTED"]
    expected.append("END")
    for route in ("reader", "direct"):
        expected.extend([route + " STOP", route + " SHUTTING_DOWN"])
        if route + " CLIENT_DISCONNECTED" in stages[len(expected):]:
            expected.append(route + " CLIENT_DISCONNECTED")
    require(stages == expected + ["CLOSED"], (label, stages))
    require(label != "extra" or extra, "no extra socket during observation")


def verify(lines, invocation, labels=CASES):
    samples = [line for line in lines if line.startswith("EXPIRY_SAMPLE ")]
    traces = [line for line in lines if line.startswith("EXPIRY_TRACE ")]
    seen = set()
    for label in labels:
        prefix = f"case={label} run="
        group = [line.split(" ", 4) for line in samples if line.startswith("EXPIRY_SAMPLE " + prefix)]
        require(all(len(row) == 5 and row[3] == "invocation=" + invocation for row in group), label)
        ids = {row[2] for row in group}
        require(len(ids) == 1 and not seen.intersection(ids), label)
        seen.update(ids)
        header = f"EXPIRY_TRACE case={label} {ids.pop()} invocation={invocation} "
        records = [line[len(header):] for line in traces if line.startswith(header)]
        traces = [line for line in traces if not line.startswith(header)]
        replay(label, records)
    require(not traces, "unexpected trailing trace")


def verify_controls(suite, invocation):
    expected = {"extraSocketIsNotADisconnect()", "restoredReaderDoesNotProveContinuity()",
                "lateCallbacksBeforeShutdownInvalidateEitherRoute()",
                "prematureOrRepeatedShutdownIsNotAnObservationBoundary()",
                "cannotBlockAnAlreadyLostPairOrGuessTheReader()"}
    cases = suite.findall("testcase")
    require(len(cases) == len(expected) and {case.get("name") for case in cases} == expected
            and all(not list(case) for case in cases), "missing or unsuccessful relay controls")
    verify(suite.findtext("system-out", "").splitlines(), invocation, ("extra", "replaced"))


if __name__ == "__main__":
    report, run, *controls = sys.argv[1:]
    suite = ET.parse(report).getroot()
    if suite.get("name") == "sample.outage.ExpiryReadFreshnessTest":
        require(len(controls) == 1, "expected relay control report")
        verify_controls(ET.parse(controls[0]).getroot(), run)
    else:
        require(not controls and suite.get("name") ==
                "io.github.javaquasar.hazelcast.toolkit.consumer.ReadFreshnessCompatibilityTest",
                "unexpected suite")
    cases = suite.findall("testcase[@name='localExpiryAfterMissedInvalidations()']")
    require(len(cases) == 1 and not list(cases[0]), "missing or unsuccessful expiry test")
    verify(suite.findtext("system-out", "").splitlines(), run)
    print("Verified relay continuity:", ", ".join(CASES))
