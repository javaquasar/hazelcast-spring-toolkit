package io.github.javaquasar.hazelcast.toolkit.http;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealthHttpTest {
    private static final String HEALTH = "/actuator/health";
    private static final String READINESS = HEALTH + "/readiness";
    private static final String LIVENESS = HEALTH + "/liveness";
    private static final String ID = "hazelcastToolkit";
    private static final String COMPONENT = HEALTH + "/" + ID;
    private static final String READY_COMPONENT = READINESS + "/" + ID;
    private static final String SUMMARY = "/actuator/" + ID;
    private static final String INDICATOR = "hazelcastToolkitHealthIndicator";
    private static final String SHOW_COMPONENTS = "management.endpoint.health.show-components=";
    private static final String SHOW_DETAILS = "management.endpoint.health.show-details=";
    private static final String PRIVATE_MARKER = "private-";
    private static final Set<String> COMMON_DETAIL_KEYS = Set.of(
            "instanceName", "clusterName", "mode", "clusterState", "lifecycleRunning",
            "memberCount", "dataMemberCount", "liteMemberCount");
    private static final Set<String> OTHER_PRIVATE_KEYS =
            Set.of("details", "connected", "liteMember", "reason", "error", "address");

    @Test
    void clientDisconnectReconnectAndStoppedLifecyclePrecedence() throws Exception {
        try (var fixture = HttpFixture.start()) {
            assertTrue(fixture.hasBean(INDICATOR), "toolkit health indicator registered");
            var aggregate = health(fixture.get(HEALTH), 200, "UP", HEALTH);
            assertField(component(aggregate, ID, HEALTH), "status", "UP", HEALTH + "." + ID);
            assertState(fixture, "connected", false, true, "ACTIVE", 1, 1, 0, null);

            fixture.disconnect();
            assertState(fixture, "disconnected with stale members", false, true, "unknown",
                    -1, -1, -1, "CLIENT_DISCONNECTED");

            fixture.reconnect();
            assertState(fixture, "reconnected", false, true, "ACTIVE", 1, 1, 0, null);

            fixture.disconnect();
            fixture.stopLifecycle();
            assertState(fixture, "stopped and disconnected", false, false, "unknown",
                    -1, -1, -1, "LIFECYCLE_NOT_RUNNING");
        }
    }

    @Test
    void disconnectDuringMembershipReadInvalidatesHealth() throws Exception {
        try (var fixture = HttpFixture.start()) {
            fixture.disconnectDuringNextMembershipRead();
            var down = health(fixture.get(COMPONENT), 503, "DOWN", COMPONENT);
            assertDetails(down, COMPONENT, false, true, "unknown", -1, -1, -1, "CLIENT_DISCONNECTED");
            fixture.verifySingleMembershipAndSocketRead();

            fixture.reconnect();
            fixture.stopLifecycle();
            fixture.disconnectDuringNextMembershipRead();
            var stopped = health(fixture.get(COMPONENT), 503, "DOWN", COMPONENT);
            assertDetails(stopped, COMPONENT, false, false, "unknown", -1, -1, -1, "LIFECYCLE_NOT_RUNNING");
            fixture.verifySingleMembershipAndSocketRead();
        }
    }

    @Test
    void disconnectDuringMembershipReadInvalidatesSummary() throws Exception {
        try (var fixture = HttpFixture.start()) {
            fixture.disconnectDuringNextMembershipRead();
            SummaryHttpTest.assertStateSummary(fixture, "disconnect during membership read",
                    "DOWN", false, -1, -1, -1);
            fixture.verifySingleMembershipAndSocketRead();
            fixture.verifyPassive();
        }
    }

    @Test
    void disconnectAndReconnectDuringMembershipReadInvalidatesReadiness() throws Exception {
        try (var fixture = HttpFixture.start()) {
            fixture.disconnectAndReconnectDuringNextMembershipRead();
            assertReadiness(fixture, "disconnect and reconnect during readiness read", false, true, "unknown",
                    -1, -1, -1, "CLIENT_DISCONNECTED");
            assertLiveness(fixture, "interrupted readiness");
            fixture.verifySingleMembershipAndSocketRead();
            assertReadiness(fixture, "fresh readiness after reconnect", false, true, "ACTIVE", 1, 1, 0, null);
            fixture.verifyHealthPassive();
        }
    }

    @Test
    void connectedEventAloneDoesNotInvalidateMembershipRead() throws Exception {
        try (var fixture = HttpFixture.start()) {
            fixture.reconnectDuringNextMembershipRead();
            assertReadiness(fixture, "connected event during readiness read", false, true, "ACTIVE", 1, 1, 0, null);
            fixture.verifySingleMembershipAndSocketRead();

            fixture.reconnectDuringNextMembershipRead();
            SummaryHttpTest.assertStateSummary(fixture, "connected event during summary read", "UP", false, 1, 1, 0);
            fixture.verifySingleMembershipAndSocketRead();
        }
    }

    @Test
    void disconnectAndReconnectDuringMembershipReadInvalidatesSummary() throws Exception {
        try (var fixture = HttpFixture.start()) {
            fixture.disconnectAndReconnectDuringNextMembershipRead();
            SummaryHttpTest.assertStateSummary(fixture, "disconnect and reconnect during summary read",
                    "DOWN", false, -1, -1, -1);
            fixture.verifySingleMembershipAndSocketRead();
            SummaryHttpTest.assertStateSummary(fixture, "fresh summary after reconnect", "UP", false, 1, 1, 0);
            fixture.verifyPassive();
            assertLiveness(fixture, "interrupted summary");
        }
    }

    @Test
    void offlineSocketBeforeAnyEventFailsReadinessButNotLiveness() throws Exception {
        try (var fixture = HttpFixture.offline()) {
            assertState(fixture, "offline at startup with stale members", false, true, "unknown",
                    -1, -1, -1, "CLIENT_DISCONNECTED");

            fixture.reconnect();
            assertState(fixture, "reconnect event before local socket is visible", false, true, "unknown",
                    -1, -1, -1, "CLIENT_DISCONNECTED");

            fixture.connectedSocket();
            assertState(fixture, "local socket restored", false, true, "ACTIVE", 1, 1, 0, null);
        }
    }

    @Test
    void unknownClientSocketDoesNotProveDisconnection() throws Exception {
        try (var fixture = HttpFixture.start()) {
            fixture.failSocketInspection();
            assertState(fixture, "client socket inspection failed", false, true, "ACTIVE", 1, 1, 0, null);
        }
    }

    @Test
    void runningMemberReportsMemberDetails() throws Exception {
        try (var fixture = HttpFixture.member()) {
            assertState(fixture, "running member", true, true, "ACTIVE", 1, 1, 0, null);
            fixture.verifyHealthPassive();
        }
    }

    @Test
    void liteOnlyClientIsUpByDefault() throws Exception {
        try (var fixture = HttpFixture.start()) {
            fixture.liteOnly();
            assertState(fixture, "lite-only default policy", false, true, "ACTIVE", 1, 0, 1, null);
        }
    }

    @Test
    void strictLiteOnlyClientFailsReadinessAndRejectsHttp200Mutation() throws Exception {
        try (var fixture = HttpFixture.start("hazelcast.toolkit.health.require-data-member=true")) {
            fixture.liteOnly();
            var readiness = assertState(fixture, "lite-only strict policy", false, true, "ACTIVE",
                    1, 0, 1, "NO_DATA_MEMBERS");
            var mutated = new HttpFixture.Response(200, readiness.body());
            assertThrows(AssertionError.class, () -> health(mutated, 503, "DOWN", READINESS),
                    "failed readiness must reject an HTTP 200 response");
        }
    }

    @Test
    void emptyAndUnavailableMembershipHaveDifferentReasonsAndCounts() throws Exception {
        try (var fixture = HttpFixture.start()) {
            fixture.empty();
            assertState(fixture, "empty membership", false, true, "ACTIVE", 0, 0, 0, "NO_MEMBERS");

            fixture.unavailable();
            assertState(fixture, "unavailable membership", false, true, "ACTIVE",
                    -1, -1, -1, "MEMBERSHIP_UNAVAILABLE");
        }
    }

    @Test
    void disabledHealthLeavesSummaryAvailable() throws Exception {
        try (var fixture = HttpFixture.start("hazelcast.toolkit.health.enabled=false",
                "management.endpoint.health.group.readiness.include=readinessState")) {
            assertFalse(fixture.hasBean(INDICATOR), "toolkit health indicator absent");
            var aggregate = health(fixture.get(HEALTH), 200, "UP", HEALTH);
            absent(object(aggregate, "components", HEALTH), ID, HEALTH + ".components");
            var readiness = health(fixture.get(READINESS), 200, "UP", READINESS);
            absent(object(readiness, "components", READINESS), ID, READINESS + ".components");
            assertMissing(fixture, COMPONENT);
            assertMissing(fixture, READY_COMPONENT);
            assertCounts(health(fixture.get(SUMMARY), 200, "UP", SUMMARY), SUMMARY, 1, 1, 0);
            assertLiveness(fixture, "health disabled");
        }
    }

    @Test
    void disabledSummaryLeavesHealthAndProbesAvailable() throws Exception {
        try (var fixture = HttpFixture.start("hazelcast.toolkit.actuator.toolkit-endpoint.enabled=false")) {
            assertFalse(fixture.hasBean("hazelcastToolkitEndpoint"), "toolkit summary endpoint bean absent");
            assertMissing(fixture, SUMMARY);
            assertTrue(fixture.hasBean(INDICATOR), "toolkit health indicator registered");
            assertField(health(fixture.get(COMPONENT), 200, "UP", COMPONENT), "status", "UP", COMPONENT);
            var readiness = health(fixture.get(READINESS), 200, "UP", READINESS);
            assertField(component(readiness, ID, READINESS), "status", "UP", READINESS + "." + ID);
            assertLiveness(fixture, "summary disabled");
        }
    }

    @Test
    void visibleDetailsConfirmNameInspectionFailure() throws Exception {
        try (var fixture = HttpFixture.start()) {
            assertTrue(fixture.hasBean(INDICATOR), "toolkit health indicator registered");
            health(fixture.get(COMPONENT), 200, "UP", COMPONENT);
            fixture.failName();
            var details = object(health(fixture.get(COMPONENT), 503, "DOWN", COMPONENT), "details", COMPONENT);
            assertEquals(Set.of("instanceName", "error"), details.keySet(), COMPONENT + ".details keys");
            assertField(details, "instanceName", "unknown", COMPONENT + ".details");
            assertTrue(details.get("error") instanceof String error && error.contains(PRIVATE_MARKER),
                    COMPONENT + ".details.error must contain the synthetic exception marker");
            SummaryHttpTest.assertStateSummary(fixture, "name inspection failed", "UP", false, 1, 1, 0);
        }
    }

    @Test
    void healthReadsArePassiveAndRejectDistributedObjectAccess() throws Exception {
        try (var fixture = HttpFixture.start()) {
            var aggregate = health(fixture.get(HEALTH), 200, "UP", HEALTH);
            var toolkit = component(aggregate, ID, HEALTH);
            assertField(toolkit, "status", "UP", HEALTH + ".components." + ID);
            assertDetails(toolkit, HEALTH + ".components." + ID, false, true, "ACTIVE", 1, 1, 0, null);
            var direct = health(fixture.get(COMPONENT), 200, "UP", COMPONENT);
            assertDetails(direct, COMPONENT, false, true, "ACTIVE", 1, 1, 0, null);
            assertReadiness(fixture, "passive health", false, true, "ACTIVE", 1, 1, 0, null);
            var directReady = health(fixture.get(READY_COMPONENT), 200, "UP", READY_COMPONENT);
            assertDetails(directReady, READY_COMPONENT, false, true, "ACTIVE", 1, 1, 0, null);
            assertLiveness(fixture, "passive health");
            fixture.verifyHealthPassive();

            fixture.callMapForPassivityNegativeControl();
            var failure = assertThrows(AssertionError.class, fixture::verifyHealthPassive);
            assertTrue(failure.getMessage().contains("Unexpected passive observation call: getMap"));
        }
    }

    @Test
    void healthDetailsRejectUnexpectedVisibleAndHiddenFields() {
        var details = Map.of("instanceName", "private-instance", "clusterName", "private-cluster",
                "mode", "client", "clusterState", "ACTIVE", "lifecycleRunning", true,
                "memberCount", 1, "dataMemberCount", 1, "liteMemberCount", 0, "connected", true);
        assertDetails(Map.of("details", details), COMPONENT, false, true, "ACTIVE", 1, 1, 0, null);
        for (String key : Set.of("address", "error")) {
            var mutated = new HashMap<String, Object>(details);
            mutated.put(key, "private-value");
            var failure = assertThrows(AssertionError.class, () -> assertDetails(Map.of("details", mutated),
                    COMPONENT, false, true, "ACTIVE", 1, 1, 0, null));
            assertTrue(failure.getMessage().contains(COMPONENT + ".details keys"));
        }

        assertToolkitFieldsHidden(Map.of("status", "UP", "unrelated", true), HEALTH);
        assertStatusOnly(Map.of("status", "UP"), COMPONENT);
        for (String key : Set.of("memberCount", "error", "details", "unrecognized")) {
            var failure = assertThrows(AssertionError.class,
                    () -> assertStatusOnly(Map.of("status", "UP", key, 1), COMPONENT));
            assertTrue(failure.getMessage().contains(COMPONENT + " hidden component fields"));
        }
    }

    @Test
    void visibleComponentsRedactDetailsWhenNever() throws Exception {
        assertVisibility("never", true);
    }

    @Test
    void visibleComponentsRedactDetailsWhenAnonymous() throws Exception {
        assertVisibility("when_authorized", true);
    }

    @Test
    void hiddenComponentsBlockDirectReadsWhenNever() throws Exception {
        assertVisibility("never", false);
    }

    @Test
    void hiddenComponentsBlockDirectReadsWhenAnonymous() throws Exception {
        assertVisibility("when_authorized", false);
    }

    private static HttpFixture.Response assertState(HttpFixture fixture, String scenario, boolean member,
            boolean running, String clusterState, int total, int data, int lite, String reason) throws Exception {
        int healthCode = reason == null ? 200 : 503;
        String status = reason == null ? "UP" : "DOWN";
        SummaryHttpTest.assertStateSummary(fixture, scenario, status, member, total, data, lite);
        var direct = health(fixture.get(COMPONENT), healthCode, status, scenario + " " + COMPONENT);
        assertDetails(direct, scenario + " " + COMPONENT, member, running, clusterState, total, data, lite, reason);
        var readinessResponse = assertReadiness(fixture, scenario, member, running, clusterState,
                total, data, lite, reason);
        assertLiveness(fixture, scenario);
        return readinessResponse;
    }

    private static HttpFixture.Response assertReadiness(HttpFixture fixture, String scenario, boolean member,
            boolean running, String clusterState, int total, int data, int lite, String reason) throws Exception {
        int healthCode = reason == null ? 200 : 503;
        String status = reason == null ? "UP" : "DOWN";
        var readinessResponse = fixture.get(READINESS);
        String readyPath = scenario + " " + READINESS;
        var readiness = health(readinessResponse, healthCode, status, readyPath);
        var readyComponent = component(readiness, ID, readyPath);
        assertField(readyComponent, "status", status, readyPath + ".components." + ID);
        assertDetails(readyComponent, readyPath + ".components." + ID, member, running,
                clusterState, total, data, lite, reason);
        assertField(component(readiness, "readinessState", readyPath), "status", "UP",
                readyPath + ".components.readinessState");
        return readinessResponse;
    }

    private static void assertDetails(Map<?, ?> component, String path, boolean member, boolean running,
            String clusterState, int total, int data, int lite, String reason) {
        var details = object(component, "details", path);
        String detailPath = path + ".details";
        var keys = new HashSet<>(COMMON_DETAIL_KEYS);
        keys.add(member ? "liteMember" : "connected");
        if (reason != null) {
            keys.add("reason");
        }
        assertEquals(keys, details.keySet(), detailPath + " keys");
        assertField(details, "instanceName", "private-instance", detailPath);
        assertField(details, "clusterName", "private-cluster", detailPath);
        assertField(details, "clusterState", clusterState, detailPath);
        assertField(details, "mode", member ? "member" : "client", detailPath);
        assertField(details, "lifecycleRunning", running, detailPath);
        assertCounts(details, detailPath, total, data, lite);
        if (member) {
            assertField(details, "liteMember", false, detailPath);
        } else {
            assertField(details, "connected", running && total > 0, detailPath);
        }
        if (reason != null) {
            assertField(details, "reason", reason, detailPath);
        }
    }

    private static void assertVisibility(String policy, boolean showComponents) throws Exception {
        try (var fixture = HttpFixture.start(SHOW_COMPONENTS + (showComponents ? "always" : policy),
                SHOW_DETAILS + policy)) {
            assertTrue(fixture.hasBean(INDICATOR), "toolkit health indicator registered");
            assertRedacted(fixture, policy, showComponents, false);
            fixture.failName();
            assertRedacted(fixture, policy, showComponents, true);
        }
    }

    private static void assertRedacted(HttpFixture fixture, String policy, boolean showComponents, boolean failed)
            throws Exception {
        String scenario = policy + (failed ? " failed name lookup" : " healthy");
        for (String path : new String[]{HEALTH, READINESS, LIVENESS, COMPONENT, READY_COMPONENT}) {
            String label = scenario + " " + path;
            var response = fixture.get(path);
            String body = response.body();
            assertFalse(body.contains(PRIVATE_MARKER) || body.contains("192.0.2.31"),
                    label + " must not disclose synthetic values");
            boolean direct = path.equals(COMPONENT) || path.equals(READY_COMPONENT);
            if (!showComponents && direct) {
                // Component visibility gates both subpaths on all three supported Boot pins.
                assertEquals(404, response.status(), label + " HTTP status");
                assertFalse(body.contains("\"components\"") || body.contains("\"details\""),
                        label + " must not disclose health components or details");
                continue;
            }
            boolean down = failed && !path.equals(LIVENESS);
            var json = health(response, down ? 503 : 200, down ? "DOWN" : "UP", label);
            if (direct) {
                assertStatusOnly(json, label);
            } else {
                assertToolkitFieldsHidden(json, label);
            }
            assertFalse(body.contains("\"details\"") || body.contains("\"error\""),
                    label + " must not disclose health details");
            if (!showComponents) {
                absent(json, "components", label);
                assertFalse(body.contains("\"" + ID + "\"") || body.contains("\"readinessState\"")
                        || body.contains("\"livenessState\""), label + " must not disclose component names");
            } else if (path.equals(LIVENESS)) {
                var components = object(json, "components", label);
                absent(components, ID, label + ".components");
                assertField(object(components, "livenessState", label + ".components"), "status", "UP",
                        label + ".components.livenessState");
            } else if (!direct) {
                var toolkit = component(json, ID, label);
                assertField(toolkit, "status", down ? "DOWN" : "UP", label + ".components." + ID);
                assertStatusOnly(toolkit, label + ".components." + ID);
            }
        }
    }

    private static void assertStatusOnly(Map<?, ?> component, String label) {
        assertEquals(Set.of("status"), component.keySet(), label + " hidden component fields");
    }

    private static void assertToolkitFieldsHidden(Map<?, ?> json, String label) {
        for (String key : COMMON_DETAIL_KEYS) {
            absent(json, key, label);
        }
        for (String key : OTHER_PRIVATE_KEYS) {
            absent(json, key, label);
        }
    }

    private static void assertLiveness(HttpFixture fixture, String scenario) throws Exception {
        String path = scenario + " " + LIVENESS;
        var live = health(fixture.get(LIVENESS), 200, "UP", path);
        var components = object(live, "components", path);
        absent(components, ID, path + ".components");
        assertField(object(components, "livenessState", path + ".components"), "status", "UP",
                path + ".components.livenessState");
    }

    private static void assertCounts(Map<?, ?> values, String path, int total, int data, int lite) {
        assertField(values, "memberCount", total, path);
        assertField(values, "dataMemberCount", data, path);
        assertField(values, "liteMemberCount", lite, path);
    }

    private static void assertMissing(HttpFixture fixture, String path) throws Exception {
        assertEquals(404, fixture.get(path).status(), path + " HTTP status");
    }

    private static Map<String, Object> health(HttpFixture.Response response, int code, String status, String path) {
        assertEquals(code, response.status(), path + " HTTP status");
        var json = response.json();
        assertField(json, "status", status, path);
        return json;
    }

    private static Map<?, ?> component(Map<?, ?> health, String name, String path) {
        return object(object(health, "components", path), name, path + ".components");
    }

    private static Map<?, ?> object(Map<?, ?> parent, String key, String path) {
        Object value = parent.get(key);
        assertTrue(value instanceof Map<?, ?>, path + "." + key + " must be an object");
        return (Map<?, ?>) value;
    }

    private static void assertField(Map<?, ?> parent, String key, Object expected, String path) {
        assertTrue(expected.equals(parent.get(key)),
                path + "." + key + " must be " + expected.getClass().getSimpleName() + " with the expected value");
    }

    private static void absent(Map<?, ?> parent, String key, String path) {
        assertFalse(parent.containsKey(key), path + "." + key + " must be absent");
    }
}
