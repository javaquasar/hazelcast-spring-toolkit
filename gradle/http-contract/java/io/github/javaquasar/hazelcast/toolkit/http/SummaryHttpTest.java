package io.github.javaquasar.hazelcast.toolkit.http;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class SummaryHttpTest {
    private static final String SUMMARY = "/actuator/hazelcastToolkit";
    private static final String LIVENESS = "/actuator/health/liveness";
    private static final String ENDPOINT_BEAN = "hazelcastToolkitEndpoint";
    private static final String OPT_IN = "hazelcast.toolkit.actuator.toolkit-endpoint.enabled=";
    private static final String EXPOSURE = "management.endpoints.web.exposure.include=";
    private static final String PRIVATE_MARKER = "private-";
    private static final Set<String> SUMMARY_FIELDS = Set.of(
            "status", "mode", "memberCount", "dataMemberCount", "liteMemberCount",
            "routing", "cacheProviders", "listeners", "compact");
    private static final Set<String> PROVIDER_CATEGORIES = Set.of("JCACHE", "HAZELCAST_NATIVE", "SPRING_OTHER");
    private static final Set<String> SPRING_PROVIDERS = Set.of("SPRING_OTHER");
    private static final ExpectedSummary CONNECTED = new ExpectedSummary("UP", "client", 1, 1, 0, "SINGLE_MEMBER", 1);
    private static final ExpectedSummary DISCONNECTED =
            new ExpectedSummary("DOWN", "client", -1, -1, -1, "SINGLE_MEMBER", 1);

    @Test
    void exposureAloneDoesNotRegisterSummary() throws Exception {
        try (var fixture = HttpFixture.start(OPT_IN, EXPOSURE + "health,hazelcastToolkit")) {
            assertFalse(fixture.hasBean(ENDPOINT_BEAN), "exposure alone must not register the summary");
            assertStatus("exposure alone", SUMMARY, 404, fixture.get(SUMMARY).status());
            assertManagementControl(fixture, "exposure alone");
        }
    }

    @Test
    void optInAloneRegistersButDoesNotExposeSummary() throws Exception {
        try (var fixture = HttpFixture.start(OPT_IN + "true", EXPOSURE)) {
            assertTrue(fixture.hasBean(ENDPOINT_BEAN), "opt-in must register the summary");
            assertStatus("opt-in alone", SUMMARY, 404, fixture.get(SUMMARY).status());
            assertManagementControl(fixture, "opt-in alone");
        }
    }

    @Test
    void exposedSummaryIsReadOnlyWithoutToolkitHealth() throws Exception {
        try (var fixture = HttpFixture.start(OPT_IN + "true", EXPOSURE + "health,hazelcastToolkit",
                "hazelcast.toolkit.health.enabled=false",
                "management.endpoint.health.group.readiness.include=readinessState")) {
            assertTrue(fixture.hasBean(ENDPOINT_BEAN), "explicitly exposed summary bean");
            assertManagementControl(fixture, "health contributor disabled");
            fixture.failName();
            readSummary(fixture, "health disabled and name inaccessible", CONNECTED);
            assertStatus("POST", SUMMARY, 405, fixture.post(SUMMARY).status());
            readSummary(fixture, "GET after rejected POST", CONNECTED);
            fixture.verifyPassive();
        }
    }

    @Test
    void connectedClientSummaryIsExactAndPassive() throws Exception {
        try (var fixture = HttpFixture.start()) {
            readSummary(fixture, "connected client", CONNECTED);
            readSummary(fixture, "repeated connected client", CONNECTED);
            fixture.verifyPassive();
        }
    }

    @Test
    void memberSummaryUsesKnownMemberConfiguration() throws Exception {
        try (var fixture = HttpFixture.member()) {
            readSummary(fixture, "running member", new ExpectedSummary("UP", "member", 1, 1, 0, "NOT_APPLICABLE", 0));
            fixture.verifyPassive();
        }
    }

    @Test
    void inaccessibleStartupConfigurationUsesExplicitFallbacks() throws Exception {
        try (var fixture = HttpFixture.hiddenConfig()) {
            readSummary(fixture, "hidden client configuration",
                    new ExpectedSummary("UP", "client", 1, 1, 0, "UNKNOWN", -1));
            fixture.verifyPassive();
        }
    }

    @Test
    void disconnectSuppressesCachedMembershipAndReconnectRestoresIt() throws Exception {
        try (var fixture = HttpFixture.start()) {
            readSummary(fixture, "before disconnect", CONNECTED);
            fixture.disconnect();
            readSummary(fixture, "disconnected with cached members", DISCONNECTED);
            fixture.reconnect();
            readSummary(fixture, "reconnected", CONNECTED);
            fixture.verifyPassive();
        }
    }

    @Test
    void offlineSocketSuppressesCachedMembershipBeforeAnyEvent() throws Exception {
        try (var fixture = HttpFixture.offline()) {
            readSummary(fixture, "offline socket without disconnect event", DISCONNECTED);
            fixture.verifyPassive();
        }
    }

    @Test
    void lazyManagerIsNotAnInitializedProvider() throws Exception {
        try (var fixture = HttpFixture.withoutManagers()) {
            var json = summaryJson("no initialized manager", fixture.get(SUMMARY));
            assertSummary("no initialized manager", json, CONNECTED, Set.of());
            fixture.verifyPassive();
        }
    }

    @Test
    void ownedRegistrationIsNotReportedAsZero() throws Exception {
        try (var fixture = HttpFixture.withListener()) {
            var json = summaryJson("registered map listener", fixture.get(SUMMARY));
            assertSummary("registered map listener", json, CONNECTED, SPRING_PROVIDERS, 1);
            rejects(SUMMARY + ".listeners.map", () -> assertSummary("lost registration",
                    with(json, "listeners", Map.of("map", 0, "topic", 0, "reliableTopic", 0)),
                    CONNECTED, SPRING_PROVIDERS, 1));
            fixture.verifyPassive();
        }
    }

    @Test
    void rejectsBorrowedInstanceShutdown() {
        var instance = mock(HazelcastInstance.class);
        var lifecycle = mock(LifecycleService.class);
        HttpFixture.verifyOwnership(instance, lifecycle);
        instance.shutdown();
        assertThrows(AssertionError.class, () -> HttpFixture.verifyOwnership(instance, lifecycle));
        var running = mock(HazelcastInstance.class);
        lifecycle.shutdown();
        assertThrows(AssertionError.class, () -> HttpFixture.verifyOwnership(running, lifecycle));
        var terminated = mock(LifecycleService.class);
        terminated.terminate();
        assertThrows(AssertionError.class, () -> HttpFixture.verifyOwnership(running, terminated));
    }

    @Test
    void membershipErrorMustNotLeakIntoTheSummary() throws Exception {
        try (var fixture = HttpFixture.start()) {
            fixture.unavailable();
            var json = readSummary(fixture, "membership failed", DISCONNECTED);
            rejects(SUMMARY, () -> assertSummary("leaked membership error",
                    with(json, "error", "private-membership"), DISCONNECTED, SPRING_PROVIDERS));
            fixture.verifyPassive();
        }
    }

    @Test
    void rejectsDuplicateJsonKeys() {
        var duplicate = new HttpFixture.Response(200, "{\"listeners\":{\"map\":0,\"map\":0}}");
        assertThrows(AssertionError.class, duplicate::json);
    }

    @Test
    void summaryContractRejectsMutationsAndAcceptsReordering() throws Exception {
        try (var fixture = HttpFixture.start()) {
            var response = fixture.get(SUMMARY);
            var connected = summaryJson("unmodified mutation source", response);
            assertSummary("unmodified mutation source", connected, CONNECTED, SPRING_PROVIDERS);

            var renamed = new LinkedHashMap<>(connected);
            renamed.put("totalMembers", renamed.remove("memberCount"));
            assertStatus("rename passes HTTP-only check", SUMMARY, 200, response.status());
            assertEquals(connected.size(), renamed.size(), "rename passes field-count-only check");
            rejects(SUMMARY + ".memberCount", () -> assertSummary(
                    "renamed field", renamed, CONNECTED, SPRING_PROVIDERS));

            rejects(SUMMARY + ".listeners.topic", () -> assertSummary("missing nested field",
                    with(connected, "listeners", Map.of("map", 0, "reliableTopic", 0)), CONNECTED, SPRING_PROVIDERS));
            rejects(SUMMARY + ".compact", () -> assertSummary("extra nested field",
                    with(connected, "compact", Map.of("registrations", 1, "extra", 0)), CONNECTED, SPRING_PROVIDERS));
            rejects(SUMMARY + ".memberCount", () -> assertSummary("numeric string",
                    with(connected, "memberCount", "1"), CONNECTED, SPRING_PROVIDERS));
            rejects(SUMMARY + ".cacheProviders[1]", () -> assertSummary("duplicate provider",
                    with(connected, "cacheProviders", List.of("SPRING_OTHER", "SPRING_OTHER")),
                    CONNECTED, SPRING_PROVIDERS));
            rejects(SUMMARY + ".routing", () -> assertSummary("unexpected routing",
                    with(connected, "routing", "UNKNOWN"), CONNECTED, SPRING_PROVIDERS));
            rejects(SUMMARY + ".routing", () -> assertSummary("marker in an allowed field",
                    with(connected, "routing", "SINGLE_MEMBER-private-marker"), CONNECTED, SPRING_PROVIDERS));

            var reordered = reversed(connected);
            reordered.put("listeners", reversed(object(connected, "listeners", "reordered " + SUMMARY)));
            assertSummary("reordered object fields", reordered, CONNECTED, SPRING_PROVIDERS);
            // A second synthetic category makes the provider-order control nontrivial.
            Set<String> twoProviders = Set.of("SPRING_OTHER", "JCACHE");
            assertSummary("provider order A",
                    with(reordered, "cacheProviders", List.of("JCACHE", "SPRING_OTHER")), CONNECTED, twoProviders);
            assertSummary("provider order B",
                    with(reordered, "cacheProviders", List.of("SPRING_OTHER", "JCACHE")), CONNECTED, twoProviders);

            fixture.disconnect();
            var disconnected = readSummary(fixture, "unmodified disconnected summary", DISCONNECTED);
            var staleCounts = with(disconnected, "memberCount", 1);
            staleCounts.put("dataMemberCount", 1);
            staleCounts.put("liteMemberCount", 0);
            rejects(SUMMARY + ".memberCount", () -> assertSummary(
                    "stale positive counts", staleCounts, DISCONNECTED, SPRING_PROVIDERS));
            fixture.verifyPassive();
        }
    }

    static void assertStateSummary(HttpFixture fixture, String scenario, String status,
                                   boolean member, int total, int data, int lite) throws Exception {
        var expected = new ExpectedSummary(status, member ? "member" : "client", total, data, lite,
                member ? "NOT_APPLICABLE" : "SINGLE_MEMBER", member ? 0 : 1);
        readSummary(fixture, scenario, expected);
    }

    private static Map<String, Object> readSummary(
            HttpFixture fixture, String scenario, ExpectedSummary expected) throws Exception {
        var json = summaryJson(scenario, fixture.get(SUMMARY));
        assertSummary(scenario, json, expected, SPRING_PROVIDERS);
        return json;
    }

    private static Map<String, Object> summaryJson(String scenario, HttpFixture.Response response) {
        assertStatus(scenario, SUMMARY, 200, response.status());
        assertFalse(response.body().contains(PRIVATE_MARKER), scenario + " " + SUMMARY + ": no synthetic marker");
        assertFalse(response.body().contains("192.0.2.31"), scenario + " " + SUMMARY + ": no synthetic address");
        return response.json();
    }

    private static void assertSummary(String scenario, Map<String, Object> json, ExpectedSummary expected,
                                      Set<String> expectedProviders) {
        assertSummary(scenario, json, expected, expectedProviders, 0);
    }

    private static void assertSummary(String scenario, Map<String, Object> json, ExpectedSummary expected,
                                      Set<String> expectedProviders, int mapListeners) {
        String path = scenario + " " + SUMMARY;
        fields(json, SUMMARY_FIELDS, path);
        string(json, "status", expected.status(), path);
        string(json, "mode", expected.mode(), path);
        counts(json, expected.total(), expected.data(), expected.lite(), path);
        string(json, "routing", expected.routing(), path);

        assertTrue(json.get("cacheProviders") instanceof List<?>, path + ".cacheProviders: expected array");
        var providers = (List<?>) json.get("cacheProviders");
        var distinct = new HashSet<String>();
        for (int i = 0; i < providers.size(); i++) {
            String item = path + ".cacheProviders[" + i + "]";
            assertTrue(providers.get(i) instanceof String, item + ": expected string");
            String provider = (String) providers.get(i);
            assertTrue(PROVIDER_CATEGORIES.contains(provider), item + ": expected known provider category");
            assertTrue(distinct.add(provider), item + ": expected distinct provider category");
        }
        assertTrue(expectedProviders.equals(distinct), path + ".cacheProviders: expected initialized categories");

        var listeners = object(json, "listeners", path);
        String listenerPath = path + ".listeners";
        fields(listeners, Set.of("map", "topic", "reliableTopic"), listenerPath);
        integer(listeners, "map", mapListeners, listenerPath);
        integer(listeners, "topic", 0, listenerPath);
        integer(listeners, "reliableTopic", 0, listenerPath);

        var compact = object(json, "compact", path);
        fields(compact, Set.of("registrations"), path + ".compact");
        integer(compact, "registrations", expected.registrations(), path + ".compact");
    }

    private static void assertManagementControl(HttpFixture fixture, String scenario) throws Exception {
        var response = fixture.get(LIVENESS);
        assertStatus(scenario, LIVENESS, 200, response.status());
        string(response.json(), "status", "UP", scenario + " " + LIVENESS);
    }

    private static void assertStatus(String scenario, String path, int expected, int actual) {
        assertEquals(expected, actual, scenario + " " + path + ": HTTP status");
    }

    private static void counts(Map<?, ?> json, int total, int data, int lite, String path) {
        integer(json, "memberCount", total, path);
        integer(json, "dataMemberCount", data, path);
        integer(json, "liteMemberCount", lite, path);
        // The exact expected counts also enforce total = data + lite or the all-unavailable sentinel.
    }

    private static void fields(Map<?, ?> json, Set<String> expected, String path) {
        for (String field : expected) {
            assertTrue(json.containsKey(field), path + "." + field + ": expected field");
        }
        assertTrue(json.size() == expected.size(), path + ": expected no extra fields");
    }

    private static Map<?, ?> object(Map<?, ?> json, String field, String path) {
        Object value = json.get(field);
        assertTrue(value instanceof Map<?, ?>, path + "." + field + ": expected object");
        return (Map<?, ?>) value;
    }

    private static void string(Map<?, ?> json, String field, String expected, String path) {
        Object value = json.get(field);
        String location = path + "." + field;
        assertTrue(value instanceof String, location + ": expected string");
        assertFalse(((String) value).contains(PRIVATE_MARKER), location + ": no synthetic marker");
        assertTrue(expected.equals(value), location + ": expected " + expected);
    }

    private static void integer(Map<?, ?> json, String field, int expected, String path) {
        Object value = json.get(field);
        String location = path + "." + field;
        assertTrue(value instanceof Integer, location + ": expected integer");
        assertTrue(Integer.valueOf(expected).equals(value), location + ": expected integer " + expected);
    }

    private static Map<String, Object> with(Map<String, Object> original, String field, Object value) {
        var copy = new LinkedHashMap<>(original);
        copy.put(field, value);
        return copy;
    }

    private static <K, V> Map<K, V> reversed(Map<K, V> original) {
        var keys = new ArrayList<>(original.keySet());
        Collections.reverse(keys);
        Map<K, V> copy = new LinkedHashMap<>();
        keys.forEach(key -> copy.put(key, original.get(key)));
        return copy;
    }

    private static void rejects(String path, Runnable assertion) {
        var failure = assertThrows(AssertionError.class, assertion::run, path + ": mutation should fail");
        assertTrue(failure.getMessage().contains(" " + path + ": "), path + ": expected failure at this path");
    }

    private record ExpectedSummary(String status, String mode, int total, int data, int lite,
                                   String routing, int registrations) {
    }
}
