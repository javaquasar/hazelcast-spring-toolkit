package io.github.javaquasar.hazelcast.toolkit.http;

import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONParserConfiguration;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DiagnosticHttpFixture implements AutoCloseable {
    private static final String LOOPBACK = "127.0.0.1";
    private static final String MAPS_PATH = "/hz-toolkit/hz/maps";
    private static final String CONTROLLER = "hzToolkitMetricsController";
    private static final String MEMBER = "diagnosticMember";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).version(HttpClient.Version.HTTP_1_1).build();
    private static final JSONParserConfiguration STRICT_JSON = new JSONParserConfiguration().withStrictMode();

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class Application {}

    private final String runId = UUID.randomUUID().toString();
    private final String mapName = "diagnostic-orders-" + runId;
    final HazelcastInstance member;

    DiagnosticHttpFixture() {
        var config = new Config().setClusterName("diagnostic-http-" + runId);
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.setProperty("hazelcast.socket.bind.any", "false");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface(LOOPBACK);
        network.getJoin().getAutoDetectionConfig().setEnabled(false);
        network.getJoin().getMulticastConfig().setEnabled(false);
        network.getJoin().getTcpIpConfig().setEnabled(false);
        member = Hazelcast.newHazelcastInstance(config);
    }

    ConfigurableApplicationContext start(boolean diagnostics, boolean excludeJCache) {
        return start(diagnostics, excludeJCache, beans -> {});
    }

    ConfigurableApplicationContext start(boolean diagnostics, boolean excludeJCache,
                                         Consumer<GenericApplicationContext> registerApplicationBeans) {
        assertEquals(1, member.getCluster().getMembers().size());
        member.getMap(mapName).put("order", "seeded");

        String bootLine = System.getProperty("httpTest.bootLine");
        assertTrue(Set.of("2", "3", "4").contains(String.valueOf(bootLine)), "missing or invalid httpTest.bootLine");
        assertTrue(SpringBootVersion.getVersion().startsWith(bootLine + "."), "wrong Spring Boot runtime");
        var properties = new HashMap<String, Object>(Map.of(
                "spring.main.banner-mode", "off",
                "logging.level.root", "WARN",
                "server.address", LOOPBACK,
                "server.port", "0",
                "management.server.port", "",
                "hazelcast.toolkit.instance.mode", "member",
                "hazelcast.toolkit.metrics.enabled", "false",
                "hazelcast.toolkit.hibernate.l2.enabled", "false",
                "hazelcast.toolkit.metrics.diagnostic-endpoint.enabled", Boolean.toString(diagnostics)));
        if (excludeJCache) {
            properties.put("spring.autoconfigure.exclude", "io.github.javaquasar.hazelcast.toolkit.springboot"
                    + bootLine + ".config.HazelcastJCacheAutoConfiguration");
        }
        return new SpringApplicationBuilder(Application.class).web(WebApplicationType.SERVLET)
                .registerShutdownHook(false)
                .initializers(ctx -> {
                    ctx.getEnvironment().getPropertySources()
                            .addFirst(new MapPropertySource("diagnosticHttpContract", properties));
                    var beans = (GenericApplicationContext) ctx;
                    beans.registerBean(MEMBER, HazelcastInstance.class, () -> member,
                            definition -> definition.setDestroyMethodName(""));
                    registerApplicationBeans.accept(beans);
                }).run();
    }

    void assertMapsMissing(ConfigurableApplicationContext context) throws Exception {
        assertFalse(context.containsBean(CONTROLLER));
        var response = getMaps(context, 404);
        var json = new JSONObject(response.body(), STRICT_JSON);
        assertEquals(404, json.getInt("status"));
        assertEquals(MAPS_PATH, json.getString("path"));
    }

    void assertMapsVisible(ConfigurableApplicationContext context) throws Exception {
        assertTrue(context.containsBean(CONTROLLER));
        var response = getMaps(context, 200);
        assertEquals(List.of(mapName), new JSONArray(response.body(), STRICT_JSON).toList());
    }

    private HttpResponse<String> getMaps(ConfigurableApplicationContext context, int expectedStatus) throws Exception {
        assertSame(member, context.getBean(HazelcastInstance.class));
        String port = context.getEnvironment().getRequiredProperty("local.server.port");
        var request = HttpRequest.newBuilder(URI.create("http://" + LOOPBACK + ":" + port + MAPS_PATH))
                .timeout(Duration.ofSeconds(10)).header("Accept", "application/json").GET().build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expectedStatus, response.statusCode(), response::body);
        assertTrue(response.headers().firstValue("Content-Type").orElse("").contains("json"), response::body);
        return response;
    }

    @Override
    public void close() {
        try {
            assertTrue(member.getLifecycleService().isRunning(), "context stopped the application member");
        } finally {
            member.shutdown();
        }
    }
}
