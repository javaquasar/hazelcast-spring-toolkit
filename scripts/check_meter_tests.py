"""Require execution, not just discovery, of Micrometer contract tests."""

from pathlib import Path
from xml.etree import ElementTree as ET


def require_suite(module, suite, *required):
    files = list((module / "build/test-results/test").glob(f"TEST-*.{suite}.xml"))
    if len(files) != 1:
        raise ValueError(f"{suite}: expected one JUnit report, found {len(files)}")
    root = ET.parse(files[0]).getroot()
    cases = root.findall("testcase")
    if (root.get("name", "").split(".")[-1] != suite or not cases
            or int(root.get("tests", "-1")) != len(cases)
            or any(int(root.get(key, "-1")) != 0 for key in ("errors", "failures", "skipped"))
            or any(case.find(tag) is not None for case in cases for tag in ("error", "failure", "skipped"))):
        raise ValueError(f"{suite}: incomplete, skipped or failed tests")
    methods = {case.attrib["name"].removesuffix("()") for case in cases}
    missing = set(required) - methods
    if missing:
        raise ValueError(f"{suite}: missing {sorted(missing)}")
    print(f"{suite}: {len(cases)} passed")


def main():
    root = Path(__file__).resolve().parents[1]
    metrics = root / "toolkit-metrics-spring"
    require_suite(metrics, "MeterContractTest", "renamePreservesCountButBreaksQueries",
                  "liveTargetRejectsAnExtraKindAndInvalidGauge",
                  "ignoresOrderButRejectsChangedTagsAndMultiplicity", "distinguishesGaugesAndBothKindsOfCounter")
    require_suite(metrics, "HazelcastNearCacheMetricsBinderTest",
                  "mapOnlyBinderIgnoresOtherObjectsAndOwnsItsListener",
                  "failedRegistryBindingRollsBackOnlyNewMetersAndCanRetry",
                  "ignoresStaleCallbacksAfterRetryAndRollsBackFailedDynamicRegistration",
                  "failingRemovalCallbackDoesNotStrandListenerOrHideOriginalFailure",
                  "replacement[true]", "replacement[false]",
                  "emptyBindingsReserveAliasAndSchemaBeforeListenerOrDiscovery",
                  "twoLegacyBindingsStillShareEightIdsAndBothBlockTaggedBinding",
                  "filterMergingClientIdsCannotBorrowOrRemovePeerMeters",
                  "meterAddedErrorRollsBackListenerMetersAndAliasBeforeRetry",
                  "destroyDuringListenerInstallationDetachesReturnedIdBeforeDiscovery",
                  "reportsExactInventoryAndLiveReadingsForBothKinds",
                  "swappingHitAndMissReadingsKeepsInventoryButFailsReadingContract",
                  "removesDestroyedObjectsAndReadsFreshCountersOnRecreation",
                  "filtersExistingAndNewNamesWithExclusionsTakingPrecedence",
                  "registersExistingCacheWithEveryBoundRegistry",
                  "scrape[100/1]", "scrape[100/2]", "scrape[1000/1]", "scrape[1000/2]",
                  "lateDestroy[imap]", "lateDestroy[jcache]", "initialScan[imap]", "initialScan[jcache]",
                  "ownership[imap/true]", "ownership[imap/false]",
                  "ownership[jcache/true]", "ownership[jcache/false]")
    for boot in (2, 3, 4):
        module = root / f"toolkit-spring-boot{boot}"
        if boot == 3:
            require_suite(module, "Boot3MultiClusterBindingsTest",
                          "bothOutagesRecoverTheOriginalProxiesListenersAndIndependentMeters",
                          "detachedBindingStaysDetachedAcrossReconnectAndDoubleClose")
            require_suite(module, "Boot3MultiClusterValidationTest",
                          "secondRegistrationFailureRollsBackFirstAndAllowsRetry",
                          "rejectsTwoProxiesForTheSameEndpoint", "rejectsImplicitSpringManagerOnAPrimaryPeer")
        require_suite(module, f"Boot{boot}OptionalCacheMetricsTest",
                      "missingAdapterKeepsDefaultJCacheManagerWithoutNativeFallback",
                      "defaultClientExposesLiveIMapMetricsWithoutJCache",
                      "nativeModeExposesLiveMetricsWithAndWithoutJCache",
                      "backsOffByConcreteTypeUnderAnotherNameWithOrWithoutApi")
        require_suite(module, f"Boot{boot}HibernateMetricsContractTest",
                      "reflectiveStatisticsMetersPreserveInventoryAndReadings",
                      "retriesAfterTransientUnwrapFailure",
                      "retriesPartialRegistrationWithFreshLiveStatistics",
                      "overlappingBindsFailFastWithoutBlockingAnotherRegistry",
                      "rejectsPreexistingFunctionCounterWithoutTakingOwnership",
                      "repeatedBindsRespectMicrometerFilters")
        require_suite(module, f"Boot{boot}MetricsIntegrationTest",
                      "publishesHibernateAndNearCacheMetersAndAutoRegistersRuntimeCaches")
        require_suite(module, f"Boot{boot}AutoConfigurationConditionTest",
                      "clientModeStartsWithoutMicrometerCore",
                      "diagnosticControllerWorksWithoutMicrometerCore",
                      "clientNearCacheMetricsBinderRequiresExplicitOptIn",
                      "clientNearCacheMetricsBinderBacksOffForUserBinder",
                      "diagnosticControllerIsControlledSeparatelyFromMicrometerMetrics",
                      "nearCacheMetricsBinderUsesAutoConfiguredClientInstance",
                      "hibernateL2CustomizerRequiresExplicitProperty",
                      "publicHibernateL2MetricsFactoryRetainsItsOriginalDescriptor",
                      "userDefinedBeansTakePrecedence",
                      "memberModeDoesNotCreateClientNearCacheMetricsBinder",
                      "metricsBindersDoNotRequireMeterRegistryAtBeanCreationTime")


if __name__ == "__main__":
    main()
