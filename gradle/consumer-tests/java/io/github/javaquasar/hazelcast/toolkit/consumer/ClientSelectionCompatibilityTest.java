package io.github.javaquasar.hazelcast.toolkit.consumer;

import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastClientProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class ClientSelectionCompatibilityTest {
    private static final String LOOPBACK = "127.0.0.1";
    private static final String CLIENT_BEAN = "hazelcastInstance";
    private static final String MARKER_MAP = "client-selection-marker";
    private static final String INVALID_HOST = "192.0.2.10";
    private static final String INVALID_PORT = "65536";
    private static final String INVALID_SEED = INVALID_HOST + ":" + INVALID_PORT;
    private static final String POPULATED_SHARED_LICENSE = "hazelcast.toolkit.enterprise-license-key: overlay-probe";
    private static final String BLANK_OVERLAY = """
            hazelcast:
              toolkit:
                cluster-name: " "
                enterprise-license-key: " "
                network:
                  seed-members: []
            """;

    @BeforeAll
    static void reportRun() {
        System.out.println("CLIENT_SELECTION_RUN=" + System.getProperty("client.selection.run"));
    }

    @Test
    void sharedSettingsWin() throws Exception {
        assertLiveSelection(true);
    }

    @Test
    void blankSharedSettingsFallBack() throws Exception {
        assertLiveSelection(false);
    }

    @Test
    @ResourceLock(Resources.SYSTEM_OUT)
    @ResourceLock(Resources.SYSTEM_ERR)
    void invalidSharedSeedFailsBeforeConnection() {
        String fallbackCluster = "consumer-selection-legacy-" + UUID.randomUUID();
        String fallbackAddress = LOOPBACK + ":5701";
        var guard = new PreConnectGuard();
        try (var diagnostics = new QuarantinedConsole()) {
            BeanCreationException rejection;
            try (var context = clientContext(guard::install, legacyYaml(fallbackCluster, fallbackAddress),
                    sharedYaml("consumer-selection-shared-" + UUID.randomUUID(), INVALID_SEED))) {
                assertLegacySettings(context, fallbackCluster, fallbackAddress);
                var boundSeeds = context.getBean(HzToolkitProperties.class).getNetwork().getSeedMembers();
                assertTrue(List.of(INVALID_SEED).equals(boundSeeds), "The malformed shared seed must be bound");
                rejection = assertThrows(BeanCreationException.class, () -> context.getBean(CLIENT_BEAN));
                assertFalse(context.getBeanFactory().containsSingleton(CLIENT_BEAN), "No client may be registered");
            } catch (Throwable unexpected) {
                assertRedacted(stackTrace(unexpected));
                throw new AssertionError("Invalid-seed probe failed outside the expected bean rejection: "
                        + unexpected.getClass().getSimpleName());
            } finally {
                assertRedacted(diagnostics.contents());
            }

            assertRedacted(stackTrace(rejection));
            var cause = rejection.getMostSpecificCause();
            assertEquals(IllegalArgumentException.class, cause.getClass());
            assertTrue(("hazelcast.toolkit.network.seed-members[0] must be a non-blank address "
                            + "with an optional port in the range 1-65535").equals(cause.getMessage()),
                    "Expected the indexed shared-seed port validation error");
            assertEquals(1, guard.configurationAttempts, "Do not retry with legacy settings");
            assertFalse(guard.configurationCompleted, "No configuration may reach the connection boundary");
        }
    }

    private static void assertLiveSelection(boolean sharedWins) throws Exception {
        String id = UUID.randomUUID().toString();
        String sharedCluster = "consumer-selection-shared-" + id;
        String legacyCluster = "consumer-selection-legacy-" + id;
        String expectedCluster = sharedWins ? sharedCluster : legacyCluster;
        var member = startLoopbackMember(expectedCluster);
        try (var unusedPort = new ServerSocket(0, 1, InetAddress.getByName(LOOPBACK))) {
            var local = member.getCluster().getLocalMember();
            assertTrue(local.getAddress().getInetAddress().isLoopbackAddress());
            String expectedAddress = LOOPBACK + ":" + local.getAddress().getPort();
            String losingAddress = LOOPBACK + ":" + unusedPort.getLocalPort();
            String sharedAddress = sharedWins ? expectedAddress : losingAddress;
            String legacyAddress = sharedWins ? losingAddress : expectedAddress;
            String legacy = legacyYaml(legacyCluster, legacyAddress);
            String shared = sharedYaml(sharedCluster, sharedAddress);
            String[] documents = sharedWins ? new String[]{legacy, shared}
                    : new String[]{legacy, shared, POPULATED_SHARED_LICENSE, BLANK_OVERLAY};

            String marker = UUID.randomUUID().toString();
            member.<String, String>getMap(MARKER_MAP).setAsync(id, marker).toCompletableFuture().get(10, SECONDS);
            try (var context = clientContext(ctx -> ctx.registerBean(HazelcastClientConfigCustomizer.class,
                    () -> config -> {
                        assertTrue(expectedCluster.equals(config.getClusterName()), "Wrong effective client cluster");
                        assertTrue(List.of(expectedAddress).equals(config.getNetworkConfig().getAddresses()),
                                "Wrong effective client seed list");
                        config.getNetworkConfig().getAutoDetectionConfig().setEnabled(false);
                        config.getConnectionStrategyConfig().getConnectionRetryConfig()
                                .setClusterConnectTimeoutMillis(10_000);
                        config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
                        config.setProperty("hazelcast.logging.type", "none");
                    }), documents)) {
                assertLegacySettings(context, legacyCluster, legacyAddress);
                var bound = context.getBean(HzToolkitProperties.class);
                if (sharedWins) {
                    assertTrue(sharedCluster.equals(bound.getClusterName()), "Shared cluster must be bound");
                    assertTrue(List.of(sharedAddress).equals(bound.getNetwork().getSeedMembers()),
                            "Shared seeds must be bound");
                } else {
                    assertTrue(bound.getClusterName().isBlank(), "The overlay must blank the shared cluster");
                    assertTrue(bound.getEnterpriseLicenseKey().isBlank(), "The overlay must blank the shared license");
                    assertTrue(bound.getNetwork().getSeedMembers().isEmpty(), "The overlay must clear shared seeds");
                }

                var client = context.getBean(CLIENT_BEAN, HazelcastInstance.class);
                assertTrue(Set.of(local).equals(client.getCluster().getMembers()), "Wrong member identity");
                String value = client.<String, String>getMap(MARKER_MAP).getAsync(id)
                        .toCompletableFuture().get(10, SECONDS);
                assertTrue(marker.equals(value), "The read must return the intended member's marker");
            }
        } finally {
            member.shutdown();
        }
    }

    private static HazelcastInstance startLoopbackMember(String cluster) {
        var config = new Config().setClusterName(cluster).setInstanceName(cluster);
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        config.setProperty("hazelcast.operation.call.timeout.millis", "10000");
        config.setProperty("hazelcast.graceful.shutdown.max.wait", "10");
        config.setProperty("hazelcast.logging.type", "none");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface(LOOPBACK);
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        return Hazelcast.newHazelcastInstance(config);
    }

    private static String legacyYaml(String cluster, String seed) {
        return """
                hazelcast:
                  client:
                    cluster-name: %s
                    instance-name: %s-client
                    network:
                      cluster-members: ["%s"]
                  toolkit:
                    instance:
                      mode: client
                """.formatted(cluster, cluster, seed);
    }

    private static String sharedYaml(String cluster, String seed) {
        return """
                hazelcast:
                  toolkit:
                    cluster-name: %s
                    network:
                      seed-members: ["%s"]
                """.formatted(cluster, seed);
    }

    private static void assertLegacySettings(AnnotationConfigApplicationContext context, String cluster, String seed) {
        var legacy = context.getBean(HazelcastClientProperties.class);
        assertTrue(cluster.equals(legacy.getClusterName()), "The legacy cluster must be bound");
        assertTrue(List.of(seed).equals(legacy.getNetwork().getClusterMembers()), "The legacy seed must be bound");
    }

    private static AnnotationConfigApplicationContext clientContext(Consumer<AnnotationConfigApplicationContext> setup,
                                                                      String... yamlDocuments) throws IOException {
        var context = new AnnotationConfigApplicationContext();
        try {
            var sources = context.getEnvironment().getPropertySources();
            sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
            sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
            // Preserve only the matrix exclusion required by Hazelcast Spring 5.6.0.
            String exclusion = "spring.autoconfigure.exclude";
            if (System.getProperty(exclusion) != null) {
                sources.addLast(new MapPropertySource("matrix", Map.of(exclusion, System.getProperty(exclusion))));
            }
            for (int i = 0; i < yamlDocuments.length; i++) {
                NearCacheCompatibilityTest.addYaml(context, "client-selection-" + i, yamlDocuments[i]);
            }
            setup.accept(context);
            context.register(ConsumerApplication.class);
            context.addBeanFactoryPostProcessor(factory -> {
                for (String name : factory.getBeanDefinitionNames()) {
                    factory.getBeanDefinition(name).setLazyInit(true);
                }
            });
            context.refresh();
            return context;
        } catch (IOException | RuntimeException | Error failure) {
            context.close();
            throw failure;
        }
    }

    private static String stackTrace(Throwable failure) {
        var buffer = new StringWriter();
        failure.printStackTrace(new PrintWriter(buffer));
        return buffer.toString();
    }

    private static void assertRedacted(String text) {
        assertFalse(text.contains(INVALID_HOST) || text.contains(INVALID_PORT),
                "Invalid seed host and port must not appear in diagnostics");
    }

    private static final class PreConnectGuard {
        private int configurationAttempts;
        private boolean configurationCompleted;

        private void install(AnnotationConfigApplicationContext context) {
            context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    return bean instanceof HazelcastClientFactory delegate
                            ? guard(delegate, context.getBean(ClassScanner.class)) : bean;
                }
            });
        }

        private HazelcastClientFactory guard(HazelcastClientFactory delegate, ClassScanner scanner) {
            // Invoke the packaged factory's config path with the starter's unmodified arguments, never its socket path.
            return new HazelcastClientFactory(scanner) {
                @Override
                public HazelcastInstance createClient(String name, String cluster, List<String> seeds,
                                                      boolean smartRouting, String compactRoot) {
                    throw new AssertionError("Expected the starter's full client factory call");
                }

                @Override
                public HazelcastInstance createClient(String baseName, String explicitName, String applicationName,
                                                      String cluster, List<String> seeds, boolean smartRouting,
                                                      String compactRoot) {
                    configurationAttempts++;
                    delegate.createClientConfig(baseName, explicitName, applicationName, cluster, seeds, smartRouting,
                            compactRoot);
                    configurationCompleted = true;
                    throw new AssertionError("Unexpected attempt to start a client");
                }
            };
        }
    }

    // Keep diagnostics private even on a redaction regression. JUL handlers may hold the old stderr.
    private static final class QuarantinedConsole implements AutoCloseable {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final PrintStream capture = new PrintStream(buffer, true, UTF_8);
        private final PrintStream originalOut = System.out;
        private final PrintStream originalErr = System.err;
        private final Logger julRoot = Logger.getLogger("");
        private final Handler[] originalHandlers = julRoot.getHandlers();
        private final Handler julCapture = new StreamHandler(capture, new SimpleFormatter());

        private QuarantinedConsole() {
            System.setOut(capture);
            System.setErr(capture);
            for (Handler handler : originalHandlers) {
                julRoot.removeHandler(handler);
            }
            julCapture.setLevel(Level.ALL);
            julRoot.addHandler(julCapture);
        }

        private String contents() {
            julCapture.flush();
            return buffer.toString(UTF_8);
        }

        @Override
        public void close() {
            julRoot.removeHandler(julCapture);
            for (Handler handler : originalHandlers) {
                julRoot.addHandler(handler);
            }
            System.setOut(originalOut);
            System.setErr(originalErr);
            capture.close();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(excludeName = {
            "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration",
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"
    })
    static class ConsumerApplication {}
}
