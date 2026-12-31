package io.github.javaquasar.hazelcast.toolkit.hazelcast.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import org.junit.jupiter.api.Test;

import java.beans.Introspector;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpringConfigurationMetadataTest {

    @Test
    void inventoryMatchesLegacyDefaultsAndDynamicMapFields() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        try (InputStream stream = getClass().getResourceAsStream("/configuration-contract.json")) {
            assertNotNull(stream);
            JsonNode contract = mapper.readTree(stream);
            var client = new HazelcastClientProperties();
            var defaults = Map.of("cluster-name", client.getClusterName(),
                    "enterprise-license-key", client.getEnterpriseLicenseKey(),
                    "instance-name", client.getInstanceName(),
                    "network.cluster-members", client.getNetwork().getClusterMembers(),
                    "network.smart-routing", client.getNetwork().isSmartRouting());
            assertTrue(contract.required("legacyClient").equals(mapper.valueToTree(defaults)),
                    "Review legacy client defaults");

            assertEquals(Set.of(mapper.treeToValue(contract.required("mapEntryFields"), String[].class)),
                    fieldsOf(NearCacheProperties.MapSettings.class, NearCacheProperties.Eviction.class));
            assertEquals(Set.of(mapper.treeToValue(contract.required("memberMapEntryFields"), String[].class)),
                    fieldsOf(MemberMapProperties.class, MemberMapProperties.Eviction.class));
            assertEquals(contract.required("candidateRuntimeTypes").required("member.maps"),
                    entries("properties").get("hazelcast.toolkit.member.maps").required("type"));
        }
    }

    private static Set<String> fieldsOf(Class<?> entry, Class<?> eviction) throws Exception {
        var fields = new HashSet<String>();
        for (var type : List.of(entry, eviction)) {
            String prefix = type == eviction ? "eviction." : "";
            for (var property : Introspector.getBeanInfo(type, Object.class).getPropertyDescriptors()) {
                if (property.getWriteMethod() != null) {
                    fields.add(prefix + property.getName().replaceAll("([A-Z])", "-$1")
                            .toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        return fields;
    }

    @Test
    void memberMapGuidanceSeparatesSizeFromEvictionPolicy() throws IOException {
        String guidance = entries("properties").get("hazelcast.toolkit.member.maps")
                .required("description").textValue();
        assertTrue(guidance.contains("eviction.policy (LRU or LFU)"),
                "Only LRU and LFU are member eviction policies");
        assertTrue(guidance.contains("positive eviction.size") && guidance.contains("fixed PER_NODE"),
                "Member map sizing must be positive and fixed to PER_NODE");
    }

    @Test
    void laterHintCannotSupplyMissingInstanceMode() throws IOException {
        var hints = entries("hints");
        String property = "hazelcast.toolkit.instance.mode";
        var values = (ArrayNode) hints.get(property).required("values");
        for (int i = 0; i < values.size(); i++) {
            if ("NONE".equals(values.get(i).required("value").textValue())) {
                values.remove(i);
                break;
            }
        }
        assertHintValues(hints, "hazelcast.toolkit.spring-cache.mode", HzToolkitProperties.SpringCache.Mode.values());
        var failure = assertThrows(AssertionError.class, () ->
                assertHintValues(hints, property, HzToolkitProperties.Instance.Mode.values()));
        assertTrue(failure.getMessage().contains(property));
        assertTrue(failure.getMessage().contains("NONE"));
    }

    @Test
    void metadataContainsAllPublicToolkitProperties() throws IOException {
        assertEquals(Set.copyOf(expectedProperties()), entries("properties").keySet());
    }

    @Test
    void metadataContainsEnumHintsForModeProperties() throws IOException {
        var hints = entries("hints");
        assertHintValues(hints, "hazelcast.toolkit.instance.mode", HzToolkitProperties.Instance.Mode.values());
        assertHintValues(hints, "hazelcast.toolkit.client.reconnect-mode", ReconnectMode.values());
        assertHintValues(hints, "hazelcast.toolkit.spring-cache.mode", HzToolkitProperties.SpringCache.Mode.values());
        assertHintValues(hints, "hazelcast.toolkit.hibernate.l2.region-factory",
                HzToolkitProperties.Hibernate.L2.RegionFactoryType.values());
    }

    private static List<String> expectedProperties() {
        return List.of(
                "hazelcast.toolkit.cluster-name",
                "hazelcast.toolkit.enterprise-license-key",
                "hazelcast.toolkit.network.seed-members",
                "hazelcast.toolkit.compact.base-package",
                "hazelcast.toolkit.compact.base-packages",
                "hazelcast.toolkit.client.base-name",
                "hazelcast.toolkit.client.reconnect-mode",
                "hazelcast.toolkit.client.retry.cluster-connect-timeout-millis",
                "hazelcast.toolkit.client.retry.initial-backoff-millis",
                "hazelcast.toolkit.client.retry.max-backoff-millis",
                "hazelcast.toolkit.client.retry.multiplier",
                "hazelcast.toolkit.client.retry.jitter",
                "hazelcast.toolkit.near-cache.enabled",
                "hazelcast.toolkit.near-cache.maps",
                "hazelcast.toolkit.instance.mode",
                "hazelcast.toolkit.member.instance-name",
                "hazelcast.toolkit.member.cluster-name",
                "hazelcast.toolkit.member.lite-member",
                "hazelcast.toolkit.member.maps",
                "hazelcast.toolkit.member.network.port",
                "hazelcast.toolkit.member.network.port-auto-increment",
                "hazelcast.toolkit.member.network.public-address",
                "hazelcast.toolkit.member.network.join.auto-detection-enabled",
                "hazelcast.toolkit.member.network.join.multicast-enabled",
                "hazelcast.toolkit.member.network.join.tcp-ip-members",
                "hazelcast.toolkit.metrics.enabled",
                "hazelcast.toolkit.metrics.near-cache-include",
                "hazelcast.toolkit.metrics.near-cache-exclude",
                "hazelcast.toolkit.metrics.diagnostic-endpoint.enabled",
                "hazelcast.toolkit.health.enabled",
                "hazelcast.toolkit.health.require-data-member",
                "hazelcast.toolkit.actuator.near-cache-check.enabled",
                "hazelcast.toolkit.actuator.toolkit-endpoint.enabled",
                "hazelcast.toolkit.actuator.near-cache-check.entity-class",
                "hazelcast.toolkit.actuator.near-cache-check.entity-id",
                "hazelcast.toolkit.spring-cache.mode",
                "hazelcast.toolkit.hibernate.l2.enabled",
                "hazelcast.toolkit.hibernate.l2.region-factory",
                "hazelcast.toolkit.hibernate.l2.extended-config",
                "hazelcast.toolkit.hibernate.l2.use-query-cache",
                "hazelcast.toolkit.hibernate.l2.use-statistics"
        );
    }

    private static void assertHintValues(Map<String, JsonNode> hints, String property, Enum<?>[] constants) {
        assertNotNull(hints.get(property), property);
        Set<String> actual = new HashSet<>();
        for (JsonNode item : hints.get(property).required("values")) {
            assertTrue(actual.add(item.required("value").textValue()), "Duplicate hint for " + property);
        }
        assertEquals(Arrays.stream(constants).map(Enum::name).collect(Collectors.toSet()), actual, property);
    }

    private static Map<String, JsonNode> entries(String section) throws IOException {
        try (InputStream stream = SpringConfigurationMetadataTest.class.getClassLoader()
                .getResourceAsStream("META-INF/spring-configuration-metadata.json")) {
            assertNotNull(stream, "spring-configuration-metadata.json must be packaged as a runtime resource");
            var items = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .readTree(stream).required(section);
            assertTrue(items.isArray(), section);
            Map<String, JsonNode> result = new HashMap<>();
            for (JsonNode item : items) {
                String name = item.required("name").textValue();
                assertNotNull(name, section);
                assertNull(result.put(name, item), "Duplicate " + section + " entry: " + name);
            }
            return result;
        }
    }
}
