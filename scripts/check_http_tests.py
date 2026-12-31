"""Check the required loopback HTTP scenarios independently on each Boot line."""

from pathlib import Path

import junit_contract


PACKAGE = "io.github.javaquasar.hazelcast.toolkit.http"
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
        "disconnectAndReconnectDuringMembershipReadInvalidatesReadiness",
        "disconnectAndReconnectDuringMembershipReadInvalidatesSummary",
        "connectedEventAloneDoesNotInvalidateMembershipRead",
        "offlineSocketBeforeAnyEventFailsReadinessButNotLiveness",
        "unknownClientSocketDoesNotProveDisconnection",
        "runningMemberReportsMemberDetails",
        "liteOnlyClientIsUpByDefault",
        "strictLiteOnlyClientFailsReadinessAndRejectsHttp200Mutation",
        "emptyAndUnavailableMembershipHaveDifferentReasonsAndCounts",
        "disabledHealthLeavesSummaryAvailable",
        "disabledSummaryLeavesHealthAndProbesAvailable",
        "visibleDetailsConfirmNameInspectionFailure",
        "healthReadsArePassiveAndRejectDistributedObjectAccess",
        "healthDetailsRejectUnexpectedVisibleAndHiddenFields",
        "visibleComponentsRedactDetailsWhenNever",
        "visibleComponentsRedactDetailsWhenAnonymous",
        "hiddenComponentsBlockDirectReadsWhenNever",
        "hiddenComponentsBlockDirectReadsWhenAnonymous",
    },
}
DIAGNOSTIC_SUITES = {
    "DiagnosticHttpTest": ("httpTest", {
        "diagnosticsOffWithoutManager",
        "diagnosticsOnWithoutManager",
        "diagnosticsOnWithApplicationManager",
        "diagnosticsOnWithStarterManager",
    }),
    "DiagnosticWithoutJCacheHttpTest": ("httpWithoutJCacheTest", {
        "diagnosticsOffWithoutJCacheApi",
        "diagnosticsOnWithoutJCacheApi",
    }),
}


def check_suite(folder, suite, required):
    return junit_contract.check_suite(folder, suite, required, unique=True)


def check_reports(root_dir):
    for boot in (2, 3, 4):
        results = root_dir / f"toolkit-spring-boot{boot}" / "build" / "test-results"
        for name, scenarios in SCENARIOS.items():
            yield boot, name, check_suite(results / "httpTest", f"{PACKAGE}.{name}", scenarios)
        for name, (task, scenarios) in DIAGNOSTIC_SUITES.items():
            suite = f"{PACKAGE}.{name}"
            count = check_suite(results / task, suite, scenarios)
            if count != len(scenarios):
                raise ValueError(f"{results / task}: {suite}: expected exactly {len(scenarios)} named cases; got {count}")
            other_task = "httpWithoutJCacheTest" if task == "httpTest" else "httpTest"
            misplaced = results / other_task / f"TEST-{suite}.xml"
            if misplaced.exists():
                raise ValueError(f"{misplaced}: unexpected diagnostic report; expected only under {task}")
            yield boot, name, count


if __name__ == "__main__":
    root_dir = Path(__file__).resolve().parents[1]
    for boot, name, count in check_reports(root_dir):
        print(f"Boot {boot} {name}: {count} passed")
