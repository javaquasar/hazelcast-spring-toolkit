package io.github.javaquasar.hazelcast.toolkit.boot4;

import io.github.javaquasar.hazelcast.toolkit.spring.test.HibernateMetricsTestSupport;
import org.junit.jupiter.api.Test;

class Boot4HibernateMetricsContractTest {

    @Test
    void reflectiveStatisticsMetersPreserveInventoryAndReadings() {
        HibernateMetricsTestSupport.assertReflectiveStatisticsContracts();
    }

    @Test
    void retriesAfterTransientUnwrapFailure() {
        HibernateMetricsTestSupport.assertRetryAfterUnwrapFailure();
    }

    @Test
    void retriesPartialRegistrationWithFreshLiveStatistics() {
        HibernateMetricsTestSupport.assertRetryAfterPartialRegistration();
    }

    @Test
    void overlappingBindsFailFastWithoutBlockingAnotherRegistry() throws Exception {
        HibernateMetricsTestSupport.assertConcurrentRegistration();
    }

    @Test
    void rejectsPreexistingFunctionCounterWithoutTakingOwnership() {
        HibernateMetricsTestSupport.assertPreexistingCounterConflict();
    }

    @Test
    void repeatedBindsRespectMicrometerFilters() {
        HibernateMetricsTestSupport.assertFilteredRegistration();
    }
}
