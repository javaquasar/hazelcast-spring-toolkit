package io.github.javaquasar.hazelcast.toolkit.boot2;

import io.github.javaquasar.hazelcast.toolkit.spring.test.HibernateMetricsTestSupport;
import org.junit.jupiter.api.Test;

class Boot2HibernateMetricsContractTest {

    @Test
    void reflectiveStatisticsMetersPreserveInventoryAndReadings() {
        HibernateMetricsTestSupport.assertReflectiveStatisticsContracts();
    }
}
