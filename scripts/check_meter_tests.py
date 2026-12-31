"""Require execution, not just discovery, of Micrometer contract tests."""

from pathlib import Path

from junit_contract import require_suite


PACKAGE = "io.github.javaquasar.hazelcast.toolkit"


def main():
    root = Path(__file__).resolve().parents[1]
    metrics = root / "toolkit-metrics-spring"
    require_suite(metrics, f"{PACKAGE}.metrics.test.MeterContractTest", "renamePreservesCountButBreaksQueries",
                  "liveTargetRejectsAnExtraKindAndInvalidGauge",
                  "ignoresOrderButRejectsChangedTagsAndMultiplicity", "distinguishesGaugesAndBothKindsOfCounter")
    require_suite(metrics, f"{PACKAGE}.metrics.spring.HazelcastNearCacheMetricsBinderTest",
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
                  "ownership[jcache/true]", "ownership[jcache/false]",
                  "invalidClientId[null]", "invalidClientId[empty]", "invalidClientId[leading-space]",
                  "invalidClientId[trailing-space]", "invalidClientId[uppercase]", "invalidClientId[leading-digit]",
                  "invalidClientId[underscore]", "invalidClientId[dot]", "invalidClientId[33-characters]",
                  "taggedRegistration[orders-first]", "taggedRegistration[catalog-first]",
                  "taggedConstructorsAccept32CharacterClientId")
    for boot in (2, 3, 4):
        module = root / f"toolkit-spring-boot{boot}"
        config = f"{PACKAGE}.springboot{boot}.config"
        starter = f"{PACKAGE}.boot{boot}"
        if boot == 3:
            require_suite(module, f"{starter}.Boot3MultiClusterBindingsTest",
                          "bothOutagesRecoverTheOriginalProxiesListenersAndIndependentMeters",
                          "detachedBindingStaysDetachedAcrossReconnectAndDoubleClose")
            require_suite(module, f"{starter}.Boot3MultiClusterValidationTest",
                          "secondRegistrationFailureRollsBackFirstAndAllowsRetry",
                          "rejectsTwoProxiesForTheSameEndpoint", "rejectsImplicitSpringManagerOnAPrimaryPeer")
        require_suite(module, f"{config}.Boot{boot}OptionalCacheMetricsTest",
                      "diagnosticsBackOffWithoutJCacheManager", "diagnosticsSeeStarterCreatedManager",
                      "diagnosticsAcceptApplicationManager", "excludingJCacheWithApiDoesNotSwitchToIMapOnly",
                      *(["diagnosticsHonorToolkitExclusions"] if boot != 4 else []),
                      "missingAdapterKeepsDefaultJCacheManagerWithoutNativeFallback",
                      "defaultClientExposesLiveIMapMetricsWithoutJCache",
                      "nativeModeExposesLiveMetricsWithAndWithoutJCache",
                      "backsOffByConcreteTypeUnderAnotherNameWithOrWithoutApi")
        require_suite(module, f"{starter}.Boot{boot}HibernateMetricsContractTest",
                      "reflectiveStatisticsMetersPreserveInventoryAndReadings",
                      "retriesAfterTransientUnwrapFailure",
                      "retriesPartialRegistrationWithFreshLiveStatistics",
                      "overlappingBindsFailFastWithoutBlockingAnotherRegistry",
                      "rejectsPreexistingFunctionCounterWithoutTakingOwnership",
                      "repeatedBindsRespectMicrometerFilters")
        require_suite(module, f"{starter}.Boot{boot}MetricsIntegrationTest",
                      "publishesHibernateAndNearCacheMetersAndAutoRegistersRuntimeCaches")
        require_suite(module, f"{config}.Boot{boot}AutoConfigurationConditionTest",
                      "diagnosticsRequireAnInstanceAndRespectUserController",
                      *(["diagnosticsCompanionRequiresSingleClientEvenWithBothBeans"] if boot == 3 else []),
                      *(["diagnosticFactoryRetainsDirectCallWithoutRegisteringTwice"] if boot != 4 else []),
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
