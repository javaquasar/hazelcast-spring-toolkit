package io.github.javaquasar.hazelcast.toolkit.consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import sample.outage.LocalExpiryScenario;
import sample.outage.StrictReadScenario;

@Timeout(90)
class ReadFreshnessCompatibilityTest {
    private static final String RUN = System.getProperty("freshness.run");

    @BeforeAll
    static void reportRun() {
        System.out.println("READ_FRESHNESS_RUN=" + RUN);
    }

    @Test
    void strictTenantReadsStayUncached() throws Exception {
        report("strict", StrictReadScenario.run());
    }

    @Test
    void localExpiryAfterMissedInvalidations() throws Exception {
        report("ttl", LocalExpiryScenario.run());
    }

    private static void report(String mode, String result) {
        System.out.printf("READ_FRESHNESS=%s manifest=%s provider=%s mode=%s %s%n", RUN,
                System.getProperty("freshness.manifest"), System.getProperty("freshness.provider"), mode, result);
    }
}
