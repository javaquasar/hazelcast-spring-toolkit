package io.github.javaquasar.hazelcast.toolkit.http;

import com.hazelcast.client.Client;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.RoutingMode;
import com.hazelcast.cluster.Cluster;
import com.hazelcast.cluster.ClusterState;
import com.hazelcast.cluster.Member;
import com.hazelcast.config.Config;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent;
import com.hazelcast.core.LifecycleListener;
import com.hazelcast.core.LifecycleService;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.MapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import org.json.JSONObject;
import org.json.JSONParserConfiguration;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.cache.CacheManager;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

final class HttpFixture implements AutoCloseable {
    private static final Set<String> SUMMARY_INSTANCE_READS =
            Set.of("getCluster", "getLifecycleService", "getLocalEndpoint");
    private static final Set<String> HEALTH_INSTANCE_READS = Set.of(
            "getCluster", "getLifecycleService", "getLocalEndpoint", "getName", "getConfig", "getClientConfig");

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class Application {}

    interface ClientView extends HazelcastInstance {
        ClientConfig getClientConfig();
    }

    private record PrivateRecord(int id) {}

    @HzIMapListener(map = "private-map")
    static class TestListener implements MapListener {}

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).version(HttpClient.Version.HTTP_1_1).build();
    private final Map<UUID, LifecycleListener> listeners = new ConcurrentHashMap<>();
    private final HazelcastInstance instance;
    private final Client client = mock(Client.class);
    private final Member local = mock(Member.class);
    private final LifecycleService lifecycle = mock(LifecycleService.class);
    private final Cluster cluster = mock(Cluster.class);
    private final CacheManager first = mock(CacheManager.class);
    private final CacheManager second = mock(CacheManager.class);
    private final AtomicBoolean initialized = new AtomicBoolean();
    private final ConfigurableApplicationContext context;
    private final String base;
    private final int startupInstanceCalls;
    private final int startupLifecycleCalls;

    private enum Setup { CLIENT, MEMBER, HIDDEN_CONFIG, OFFLINE, NO_MANAGERS, LISTENER }

    static HttpFixture start(String... settings) {
        return new HttpFixture(Setup.CLIENT, settings);
    }

    static HttpFixture member(String... settings) {
        return new HttpFixture(Setup.MEMBER, settings);
    }

    static HttpFixture hiddenConfig(String... settings) {
        return new HttpFixture(Setup.HIDDEN_CONFIG, settings);
    }

    static HttpFixture offline() {
        return new HttpFixture(Setup.OFFLINE);
    }

    static HttpFixture withoutManagers() {
        return new HttpFixture(Setup.NO_MANAGERS);
    }

    static HttpFixture withListener() {
        return new HttpFixture(Setup.LISTENER);
    }

    private HttpFixture(Setup setup, String... settings) {
        if (setup == Setup.MEMBER) {
            instance = mock(HazelcastInstance.class);
            when(instance.getConfig()).thenReturn(new Config().setClusterName("private-cluster"));
            when(instance.getLocalEndpoint()).thenReturn(local);
        } else {
            var view = mock(ClientView.class);
            instance = view;
            if (setup != Setup.HIDDEN_CONFIG) {
                var config = new ClientConfig().setClusterName("private-cluster");
                config.getNetworkConfig().addAddress("192.0.2.31:5701")
                        .getClusterRoutingConfig().setRoutingMode(RoutingMode.SINGLE_MEMBER);
                config.getSerializationConfig().getCompactSerializationConfig().addClass(PrivateRecord.class);
                when(view.getClientConfig()).thenReturn(config);
            }
            when(view.getLocalEndpoint()).thenReturn(client);
            if (setup != Setup.OFFLINE) connectedSocket();
        }
        when(instance.getName()).thenReturn("private-instance");
        when(instance.getCluster()).thenReturn(cluster);
        when(cluster.getMembers()).thenReturn(Set.of(local));
        when(cluster.getClusterState()).thenReturn(ClusterState.ACTIVE);
        when(instance.getLifecycleService()).thenReturn(lifecycle);
        when(lifecycle.isRunning()).thenReturn(true);
        when(lifecycle.addLifecycleListener(any())).thenAnswer(call -> {
            UUID id = UUID.randomUUID();
            listeners.put(id, call.getArgument(0));
            return id;
        });
        when(lifecycle.removeLifecycleListener(any())).thenAnswer(call ->
                listeners.remove((UUID) call.getArgument(0)) != null);

        var properties = new HashMap<String, Object>();
        properties.put("spring.main.banner-mode", "off");
        properties.put("logging.level.root", "WARN");
        // JCache would try to open a real provider against the borrowed double.
        properties.put("spring.autoconfigure.exclude", "io.github.javaquasar.hazelcast.toolkit.springboot"
                + System.getProperty("httpTest.bootLine") + ".config.HazelcastJCacheAutoConfiguration");
        properties.put("management.health.hazelcast.enabled", "false");
        properties.put("management.endpoints.web.exposure.include", "health,hazelcastToolkit");
        properties.put("management.endpoint.health.probes.enabled", "true");
        properties.put("management.endpoint.health.group.readiness.include", "readinessState,hazelcastToolkit");
        properties.put("management.endpoint.health.group.liveness.include", "livenessState");
        properties.put("management.endpoint.health.show-components", "always");
        properties.put("management.endpoint.health.show-details", "always");
        properties.put("hazelcast.toolkit.health.enabled", "true");
        properties.put("hazelcast.toolkit.actuator.toolkit-endpoint.enabled", "true");
        for (String setting : settings) {
            String[] pair = setting.split("=", 2);
            if (pair[1].isEmpty()) properties.remove(pair[0]);
            else properties.put(pair[0], pair[1]);
        }

        properties.put("server.address", "127.0.0.1");
        properties.put("server.port", "0");
        // A separate management port (including explicit 0) would start a second server.
        properties.put("management.server.port", "");
        context = new SpringApplicationBuilder(Application.class)
                .registerShutdownHook(false)
                .initializers(ctx -> {
                    ctx.getEnvironment().getPropertySources()
                            .addFirst(new MapPropertySource("httpContract", properties));
                    assertEquals("127.0.0.1", ctx.getEnvironment().getRequiredProperty("server.address"));
                    assertEquals("0", ctx.getEnvironment().getRequiredProperty("server.port"));
                    assertNull(ctx.getEnvironment().getProperty("management.server.port", Integer.class));
                    var beans = (GenericApplicationContext) ctx;
                    beans.registerBean("private-instance", HazelcastInstance.class, () -> instance,
                            definition -> definition.setDestroyMethodName(""));
                    if (setup != Setup.NO_MANAGERS) {
                        beans.registerBean("private-first", CacheManager.class, () -> first);
                        beans.registerBean("private-second", CacheManager.class, () -> second);
                    }
                    if (setup == Setup.LISTENER) {
                        @SuppressWarnings("unchecked")
                        IMap<Object, Object> map = mock(IMap.class);
                        when(instance.getMap("private-map")).thenReturn(map);
                        when(map.addEntryListener(any(MapListener.class), anyBoolean())).thenReturn(UUID.randomUUID());
                        beans.registerBean(TestListener.class);
                    }
                }).run();
        // Isolate lazy resolution by a GET from Boot's own startup-time cache discovery.
        ((GenericApplicationContext) context).registerBean("private-lazy", CacheManager.class, () -> {
            initialized.set(true);
            return mock(CacheManager.class);
        }, definition -> definition.setLazyInit(true));
        base = "http://127.0.0.1:" + context.getEnvironment().getRequiredProperty("local.server.port");
        startupInstanceCalls = mockingDetails(instance).getInvocations().size();
        startupLifecycleCalls = mockingDetails(lifecycle).getInvocations().size();
        clearInvocations(first, second, cluster, client, local);
    }

    boolean hasBean(String name) {
        return context.containsBean(name);
    }

    void liteOnly() {
        var lite = mock(Member.class);
        when(lite.isLiteMember()).thenReturn(true);
        when(cluster.getMembers()).thenReturn(Set.of(lite));
    }

    void empty() {
        when(cluster.getMembers()).thenReturn(Set.of());
    }

    void unavailable() {
        when(cluster.getMembers()).thenThrow(new IllegalStateException("private-membership"));
    }

    void failName() {
        when(instance.getName()).thenThrow(new IllegalStateException("private-name"));
    }

    void stopLifecycle() {
        when(lifecycle.isRunning()).thenReturn(false);
    }

    void connectedSocket() {
        when(client.getSocketAddress()).thenReturn(new InetSocketAddress("192.0.2.31", 5701));
    }

    void failSocketInspection() {
        when(client.getSocketAddress()).thenThrow(new IllegalStateException("private-socket"));
    }

    void disconnect() {
        emit(LifecycleEvent.LifecycleState.CLIENT_DISCONNECTED);
    }

    void disconnectDuringNextMembershipRead() {
        duringNextMembershipRead(this::disconnect);
    }

    void disconnectAndReconnectDuringNextMembershipRead() {
        duringNextMembershipRead(() -> {
            disconnect();
            reconnect();
        });
    }

    private void duringNextMembershipRead(Runnable events) {
        var cached = cluster.getMembers();
        when(cluster.getMembers()).thenAnswer(call -> {
            events.run();
            return cached;
        }).thenReturn(cached);
        clearInvocations(cluster, client);
    }

    void verifySingleMembershipAndSocketRead() {
        verify(cluster).getMembers();
        verify(client).getSocketAddress();
    }

    void reconnect() {
        emit(LifecycleEvent.LifecycleState.CLIENT_CONNECTED);
    }

    void reconnectDuringNextMembershipRead() {
        duringNextMembershipRead(this::reconnect);
    }

    private void emit(LifecycleEvent.LifecycleState state) {
        // Keep a stale socket as well as cached members so neither path can
        // pass by relying on a socket check instead of the lifecycle event.
        assertEquals(2, listeners.size(), "health and summary must each observe the event");
        listeners.values().forEach(listener -> listener.stateChanged(new LifecycleEvent(state)));
    }

    void verifyPassive() {
        verifyPassiveInstance(SUMMARY_INSTANCE_READS);
    }

    void verifyHealthPassive() {
        verifyPassiveInstance(HEALTH_INSTANCE_READS);
        verifyAllowedCalls(lifecycle, startupLifecycleCalls, Set.of("isRunning"));
        verifyAllowedCalls(cluster, 0, Set.of("getClusterState", "getMembers"));
        verifyAllowedCalls(client, 0, Set.of("getSocketAddress"));
        verifyAllowedCalls(local, 0, Set.of("isLiteMember"));
    }

    void callMapForPassivityNegativeControl() {
        instance.getMap("private-map");
    }

    private void verifyPassiveInstance(Set<String> allowedReads) {
        assertFalse(initialized.get(), "lazy manager initialized");
        verifyNoInteractions(first, second);
        verifyAllowedCalls(instance, startupInstanceCalls, allowedReads);
    }

    private static void verifyAllowedCalls(Object mock, int startupCalls, Set<String> allowedReads) {
        for (var call : mockingDetails(mock).getInvocations().stream().skip(startupCalls).toList()) {
            String method = call.getMethod().getName();
            assertTrue(allowedReads.contains(method), () -> "Unexpected passive observation call: " + method);
        }
    }

    Response get(String path) throws Exception {
        return request("GET", path);
    }

    Response post(String path) throws Exception {
        return request("POST", path);
    }

    private Response request(String method, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10)).header("Accept", "application/json")
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        var result = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (result.statusCode() == 200 || result.statusCode() == 503) {
            assertTrue(result.headers().firstValue("Content-Type").orElse("").contains("json"), path);
        }
        return new Response(result.statusCode(), result.body());
    }

    record Response(int status, String body) {
        Map<String, Object> json() {
            try {
                return new JSONObject(body, new JSONParserConfiguration().withStrictMode()).toMap();
            } catch (org.json.JSONException invalid) {
                throw new AssertionError("Invalid or duplicate JSON field");
            }
        }
    }

    @Override
    public void close() {
        context.close();
        assertTrue(listeners.isEmpty(), "lifecycle registration leaked");
        verifyOwnership(instance, lifecycle);
    }

    static void verifyOwnership(HazelcastInstance instance, LifecycleService lifecycle) {
        verify(instance, never()).shutdown();
        verify(lifecycle, never()).shutdown();
        verify(lifecycle, never()).terminate();
    }
}
