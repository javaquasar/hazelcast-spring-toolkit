package sample.outage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class BoundedTenantScenarioTest {
    @Test
    @Timeout(90)
    void outageOutcomesAndSameClientRecovery() throws Exception {
        BoundedTenantScenario.run();
    }
}
