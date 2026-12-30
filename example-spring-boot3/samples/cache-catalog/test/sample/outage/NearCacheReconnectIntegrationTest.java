package sample.outage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;

class NearCacheReconnectIntegrationTest {

    @Test
    @Timeout(90)
    void observesNearCacheAcrossAnIsolatedReaderReconnect() throws Exception {
        NearCacheScenario.run();
    }

    @Test
    void strictRouteCannotReturnStaleOrCrossTenantData() {
        assertThrows(AssertionError.class, () -> NearCacheScenario.requireDirectValues("old", null, "other tenant title"));
        assertThrows(AssertionError.class, () -> NearCacheScenario.requireDirectValues("revised title", "old", "other tenant title"));
        assertThrows(AssertionError.class, () -> NearCacheScenario.requireDirectValues("revised title", null, "wrong tenant"));
    }

    @Test
    void offlineValuesDoNotCountAsReconnectAgreementAndFailuresAreNotStaleValues() {
        var log = new NearCacheScenario.Observations();
        var updated = new NearCacheScenario.Probe("revised title", false, 1);
        var deleted = new NearCacheScenario.Probe(null, false, 1);
        var stale = new NearCacheScenario.Probe("old", false, 2);
        var unavailable = new NearCacheScenario.Probe(null, true, 3);
        log.count("offline", updated, deleted, true, true);
        log.count("first", stale, stale, false, false);
        log.count("poll", unavailable, unavailable, false, false);
        assertEquals(new NearCacheScenario.Observation(NearCacheScenario.Status.NOT_CONVERGED, 2, 1, 1, 1, 1),
                log.result(0));
        for (int i = 0; i < 3; i++) log.count("poll", updated, deleted, true, true);
        assertEquals(new NearCacheScenario.Observation(NearCacheScenario.Status.CONVERGED, 5, 1, 1, 1, 1),
                log.result(3));
    }
}
