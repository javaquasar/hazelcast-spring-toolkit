package io.github.javaquasar.hazelcast.toolkit.boot4;

import io.github.javaquasar.hazelcast.toolkit.spring.test.HibernateMetricsTestSupport;
import org.junit.jupiter.api.Test;

class Boot4HibernateMetricsContractTest {

    @Test
    void reflectiveStatisticsMetersPreserveInventoryAndReadings() {
        HibernateMetricsTestSupport.assertReflectiveStatisticsContracts();
    }
}
