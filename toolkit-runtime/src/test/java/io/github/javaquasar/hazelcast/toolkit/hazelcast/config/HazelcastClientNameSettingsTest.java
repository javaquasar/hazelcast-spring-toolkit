package io.github.javaquasar.hazelcast.toolkit.hazelcast.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class HazelcastClientNameSettingsTest {

    @ParameterizedTest
    @ValueSource(strings = {" Orders API ", "!!!"})
    void nonBlankBaseNameSuppressesExplicitNameBeforeSanitization(String baseName) {
        HazelcastClientNameSettings names = resolve(baseName);

        assertEquals(baseName, names.baseName());
        assertNull(names.explicitInstanceName());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" \t"})
    void missingOrBlankBaseNamePreservesExplicitNameVerbatim(String baseName) {
        HazelcastClientNameSettings names = resolve(baseName);

        assertEquals(baseName, names.baseName());
        assertEquals(" Legacy Client ", names.explicitInstanceName());
    }

    private static HazelcastClientNameSettings resolve(String baseName) {
        HzToolkitProperties toolkit = new HzToolkitProperties();
        toolkit.getClient().setBaseName(baseName);
        HazelcastClientProperties client = new HazelcastClientProperties();
        client.setInstanceName(" Legacy Client ");
        return HazelcastClientNameSettings.resolve(toolkit, client);
    }
}
