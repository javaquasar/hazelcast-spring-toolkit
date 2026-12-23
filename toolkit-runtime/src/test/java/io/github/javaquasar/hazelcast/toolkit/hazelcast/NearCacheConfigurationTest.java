package io.github.javaquasar.hazelcast.toolkit.hazelcast;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.EvictionPolicy;
import com.hazelcast.config.NearCacheConfig;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.NearCacheProperties.MapSettings;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class NearCacheConfigurationTest {
    private final HzToolkitProperties properties = new HzToolkitProperties();

    @Test
    void exactNameWinsOverMostSpecificPatternAndSettingsAreNotShared() {
        properties.getNearCache().setEnabled(true);
        add("orders-*").setTimeToLiveSeconds(300);
        add("orders-eu-*").setTimeToLiveSeconds(30);
        add("orders-eu-live");

        var factory = factory(List.of());
        var config = build(factory);
        assertNull(config.getNearCacheConfig("products"));
        assertEquals(300, config.getNearCacheConfig("orders-us-live").getTimeToLiveSeconds());
        assertEquals(30, config.getNearCacheConfig("orders-eu-old").getTimeToLiveSeconds());
        var exact = config.getNearCacheConfig("orders-eu-live");
        assertEquals(0, exact.getTimeToLiveSeconds());
        assertEquals(0, exact.getMaxIdleSeconds());
        assertTrue(exact.isInvalidateOnChange());
        assertEquals(10_000, exact.getEvictionConfig().getSize());
        assertEquals(EvictionPolicy.LRU, exact.getEvictionConfig().getEvictionPolicy());
        exact.getEvictionConfig().setSize(1);
        assertEquals(10_000, build(factory).getNearCacheConfig("orders-eu-live").getEvictionConfig().getSize());
    }

    @Test
    void sameNameInUserCustomizerReplacesBoundConfig() {
        properties.getNearCache().setEnabled(true);
        add("users").setMaxIdleSeconds(60);
        var replacement = new NearCacheConfig("users").setTimeToLiveSeconds(5);
        var config = build(factory(List.of(client -> client.addNearCacheConfig(replacement))));
        assertSame(replacement, config.getNearCacheConfig("users"));
    }

    @Test
    void invalidSettingsIdentifyMapAndFieldBeforeUserCodeRuns() {
        properties.getNearCache().setEnabled(true);
        assertInvalid("time-to-live-seconds", map -> map.setTimeToLiveSeconds(-1));
        assertInvalid("max-idle-seconds", map -> map.setMaxIdleSeconds(-1));
        assertInvalid("eviction.size", map -> map.getEviction().setSize(0));
        assertInvalid("eviction.size", map -> map.getEviction().setSize(-1));
        assertInvalid("eviction.policy", map -> map.getEviction().setPolicy(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a*b*c", "default", "*", " ", " padded "})
    void unsafeNamesAreRejectedOnlyWhenEnabled(String name) {
        add(name);
        assertTrue(build(factory(List.of())).getNearCacheConfigMap().isEmpty());
        properties.getNearCache().setEnabled(true);
        var error = assertThrows(IllegalArgumentException.class, () -> build(factory(List.of())));
        assertTrue(error.getMessage().contains("hazelcast.toolkit.near-cache.maps[" + name + "]"));
    }

    private void assertInvalid(String field, Consumer<MapSettings> configure) {
        configure.accept(add("users"));
        var factory = factory(List.of(config -> fail("invalid settings reached a user customizer")));
        var error = assertThrows(IllegalArgumentException.class, () -> build(factory));
        assertTrue(error.getMessage().contains("hazelcast.toolkit.near-cache.maps[users]." + field));
    }

    private MapSettings add(String name) {
        var settings = new MapSettings();
        properties.getNearCache().getMaps().put(name, settings);
        return settings;
    }

    private HazelcastClientFactory factory(List<HazelcastClientConfigCustomizer> customizers) {
        return new HazelcastClientFactory(new ReflectionsClassScanner(), properties, customizers);
    }

    private static ClientConfig build(HazelcastClientFactory factory) {
        return factory.createClientConfig("client", "cluster", List.of(), true, null);
    }
}
