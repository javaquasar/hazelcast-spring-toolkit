package sample.outage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import sample.outage.LocalExpiryScenario.KeyEvidence;
import sample.outage.LocalExpiryScenario.Log;
import sample.outage.LocalExpiryScenario.Read;
import sample.outage.LocalExpiryScenario.Stats;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExpiryReadFreshnessTest {
    @Test
    void foreignValuesAndUnexpectedAbsenceAreNeverOrdinaryStaleness() {
        assertThatThrownBy(() -> LocalExpiryScenario.requireValue("original", "revised", "other tenant"))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> LocalExpiryScenario.requireValue("original", "revised", null))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> LocalExpiryScenario.requireValue("removed", null, "other tenant"))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void distinguishesDemandAndBackgroundExpiryAndRemembersRegression() {
        var log = new Log("unit", UUID.randomUUID(), System.nanoTime());
        var hit = new Read("old", false, new Stats(1, 0, 0, 0, 0));
        for (boolean demand : new boolean[]{true, false}) {
            var key = new KeyEvidence("new");
            var delta = demand ? new Stats(0, 0, 1, 1, 0) : new Stats(0, 1, 0, 0, 0);
            assertThat(key.record(hit, true, true, "one", log)).isFalse();
            assertThat(key.record(new Read("new", false, delta), true, true, "one", log)).isTrue();
            assertThat(key.demandExpiry).isEqualTo(demand ? 1 : 0);
            assertThat(key.record(hit, true, false, "one", log)).isFalse();
            assertThat(key.diverged).isTrue();
        }
        var invalidated = new Read("new", false, new Stats(0, 0, 1, 2, 0));
        assertThatThrownBy(() -> new KeyEvidence("new").record(invalidated, true, true, "one", log))
                .isInstanceOf(AssertionError.class).hasMessageContaining("inconclusive");
    }

    @Test
    @Timeout(85)
    void localExpiryAfterMissedInvalidations() throws Exception {
        assertThat(LocalExpiryScenario.run()).isEqualTo(
                "connected=verified isolated=true direct=verified ttlSeconds=5 expiry=verified");
    }

    @Test
    void freshValuesWithoutExpirationDoNotProveTtl() {
        assertInconclusive(2, 0, 0, 0);
    }

    @Test
    void globalExpirationCountDoesNotReplaceCheckingBothKeys() {
        assertInconclusive(1, 2, 2, 0);
    }

    @Test
    void backgroundExpiryInvalidatesBeforeTheNextMiss() {
        LocalExpiryScenario.requireExpiry(1, 1, 1, 1, 0);
        LocalExpiryScenario.requireExpiry(2, 2, 2, 2, 0);
    }

    @Test
    void unmatchedInvalidationOrEvictionMakesFreshRefetchesInconclusive() {
        assertInconclusive(2, 2, 1, 0);
        assertInconclusive(2, 2, 3, 0);
        assertInconclusive(2, 2, 2, 1);
    }

    @Test
    void alreadyFreshFirstReconnectReadDoesNotProveTtl() {
        assertThatThrownBy(() -> LocalExpiryScenario.requireInitialHit(
                "update", "original title", "revised title", false, 0, 1, 1))
                .isInstanceOf(AssertionError.class).hasMessageContaining("inconclusive");
    }

    private static void assertInconclusive(int refetches, long expirations, long invalidations, long evictions) {
        assertThatThrownBy(() -> LocalExpiryScenario.requireExpiry(2, refetches, expirations, invalidations, evictions))
                .isInstanceOf(AssertionError.class).hasMessageContaining("inconclusive");
    }
}
