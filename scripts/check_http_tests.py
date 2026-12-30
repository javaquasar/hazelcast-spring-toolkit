"""Check the required loopback HTTP scenarios independently on each Boot line."""

from pathlib import Path
from xml.etree import ElementTree as ET


SCENARIOS = {
    "SummaryHttpTest": {
        "exposureAloneDoesNotRegisterSummary",
        "optInAloneRegistersButDoesNotExposeSummary",
        "exposedSummaryIsReadOnlyWithoutToolkitHealth",
        "connectedClientSummaryIsExactAndPassive",
        "memberSummaryUsesKnownMemberConfiguration",
        "inaccessibleStartupConfigurationUsesExplicitFallbacks",
        "disconnectSuppressesCachedMembershipAndReconnectRestoresIt",
        "offlineSocketSuppressesCachedMembershipBeforeAnyEvent",
        "lazyManagerIsNotAnInitializedProvider",
        "rejectsDuplicateJsonKeys",
        "membershipErrorMustNotLeakIntoTheSummary",
        "ownedRegistrationIsNotReportedAsZero",
        "rejectsBorrowedInstanceShutdown",
        "summaryContractRejectsMutationsAndAcceptsReordering",
    },
    "HealthHttpTest": {
        "clientDisconnectReconnectAndStoppedLifecyclePrecedence",
        "disconnectDuringMembershipReadInvalidatesHealth",
        "disconnectDuringMembershipReadInvalidatesSummary",
        "offlineSocketBeforeAnyEventFailsReadinessButNotLiveness",
        "unknownClientSocketDoesNotProveDisconnection",
        "runningMemberReportsMemberDetails",
        "liteOnlyClientIsUpByDefault",
        "strictLiteOnlyClientFailsReadinessAndRejectsHttp200Mutation",
        "emptyAndUnavailableMembershipHaveDifferentReasonsAndCounts",
        "disabledHealthLeavesSummaryAvailable",
        "disabledSummaryLeavesHealthAndProbesAvailable",
        "visibleDetailsConfirmNameInspectionFailure",
        "visibleComponentsRedactDetailsWhenNever",
        "visibleComponentsRedactDetailsWhenAnonymous",
        "hiddenComponentsBlockDirectReadsWhenNever",
        "hiddenComponentsBlockDirectReadsWhenAnonymous",
    },
}


def check_suite(folder, suite, required):
    report = folder / f"TEST-{suite}.xml"
    if not report.is_file():
        raise ValueError(f"{report}: missing HTTP results")
    root = ET.parse(report).getroot()
    cases = root.findall("testcase")
    if (root.tag != "testsuite" or root.get("name") != suite or not cases
            or int(root.get("tests", "-1")) != len(cases)
            or any(root.get(key) != "0" for key in ("errors", "failures", "skipped"))
            or any(case.find(tag) is not None for case in cases for tag in ("error", "failure", "skipped"))):
        raise ValueError(f"{report}: incomplete, skipped or failed tests")
    methods = {case.attrib["name"].removesuffix("()") for case in cases}
    if len(methods) != len(cases):
        raise ValueError(f"{report}: duplicate scenarios")
    if required - methods:
        raise ValueError(f"{report}: missing {sorted(required - methods)}")
    return len(cases)


if __name__ == "__main__":
    root_dir = Path(__file__).resolve().parents[1]
    for boot in (2, 3, 4):
        results = root_dir / f"toolkit-spring-boot{boot}/build/test-results/httpTest"
        for name, scenarios in SCENARIOS.items():
            count = check_suite(results, f"io.github.javaquasar.hazelcast.toolkit.http.{name}", scenarios)
            print(f"Boot {boot} {name}: {count} passed")
