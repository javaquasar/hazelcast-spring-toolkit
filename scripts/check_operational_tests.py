"""Verify managed startup diagnostics and passive health independently of metrics."""

from pathlib import Path

from junit_contract import require_suite


COMMON = (
    "misplacedModeWarnsAndLeavesDefaultClient",
    "misplacedSharedSeedWarnsForCommaSeparatedValue",
    "misplacedClientSeedWarnsForIndexedValue",
    "binderDoesNotTreatTheThreeMistakesAsAliases",
    "yamlListsAndRepeatedSourcesWarnOnceBeforeThrowingFactory",
    "managedMemberWarnsOnlyAboutSharedKeys",
    "warnsForClientWithoutJCache",
    "warnsForMemberWithoutJCache",
    "validLegacySeedsAndUnrelatedKeysAreSilent",
    "validLegacyMemberSeedsAndInactiveClientMistakeAreSilent",
    "omittedInputsAreSilent",
    "validCamelCaseSeedsAreSilent",
    "environmentAliasesAreNotMistakenForMisplacedKeys",
    "diagnosticsSkipOpaqueSourcesAndOnlyProbeKnownKeys(CapturedOutput)",
    "noneAndSuppliedInstanceDoNotWarn",
    "invalidEffectiveSeedKeepsItsIndexedPath",
    "warningContractRejectsHiddenValues",
)


def main():
    root = Path(__file__).resolve().parents[1]
    for boot, extra in ((2, ()), (3, ("explicitTwoClientStartupDoesNotWarn",)),
                        (4, ("generatedDefinitionShapeStillWarnsBeforeItsSupplier",))):
        module = root / f"toolkit-spring-boot{boot}"
        package = f"io.github.javaquasar.hazelcast.toolkit.springboot{boot}.config"
        require_suite(module, f"{package}.StartupPropertyDiagnosticsTest", *COMMON, *extra)
    require_suite(root / "toolkit-spring-boot3",
                  "io.github.javaquasar.hazelcast.toolkit.springboot3.actuator.HazelcastToolkitHealthIndicatorTest",
                  "reconnectAllowsNewReadButInvalidatesOverlappingRead",
                  "reconnectDuringSocketInspectionRejectsOnlyTheInterruptedRead")


if __name__ == "__main__":
    main()
