package io.github.javaquasar.hazelcast.toolkit.spring.test;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.RoutingMode;
import com.hazelcast.config.Config;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.spi.properties.ClusterProperty;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastClientProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.SpringCache;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindingPostProcessor;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ByteArrayResource;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public abstract class ConfigurationCompatibilityBindingTestSupport {

    private static final String LEGACY = """
            hazelcast:
              client:
                cluster-name: legacy-client
                enterprise-license-key: synthetic-legacy
                instance-name: legacy-instance
                network:
                  cluster-members: ["192.0.2.2:5701"]
                  smart-routing: false
              toolkit:
                member:
                  cluster-name: legacy-member
                  network:
                    join:
                      tcp-ip-members: ["192.0.2.3:5701"]
            """;

    private static final String SHARED = """
            hazelcast:
              toolkit:
                cluster-name: shared
                enterprise-license-key: synthetic-shared
                network:
                  seed-members: ["192.0.2.1:5701"]
            """;

    private static final String LICENSE_PROPERTY = ClusterProperty.ENTERPRISE_LICENSE_KEY.getName();
    private static final String MANAGED_CONTEXT = "com.hazelcast.spring.context.SpringManagedContext";

    private final Class<?>[] configurations;

    protected ConfigurationCompatibilityBindingTestSupport(Class<?>... configurations) {
        this.configurations = configurations;
    }

    @Test
    protected void omittedSettingsKeepClientAndMemberDefaults() throws IOException {
        var client = new ConfigCapture();
        try (var context = context(client, null, null, null, "{}")) {
            var toolkit = context.getBean(HzToolkitProperties.class);
            assertEquals("", toolkit.getClusterName());
            assertTrue(toolkit.getNetwork().getSeedMembers().isEmpty());
            assertEquals(Mode.CLIENT, toolkit.getInstance().getMode());
            assertEquals(SpringCache.Mode.JCACHE, toolkit.getSpringCache().getMode());
            var legacyClient = context.getBean(HazelcastClientProperties.class);
            assertEquals("dev", legacyClient.getClusterName());
            assertEquals("", legacyClient.getEnterpriseLicenseKey());
            assertEquals("", legacyClient.getInstanceName());
            assertEquals(List.of(), legacyClient.getNetwork().getClusterMembers());
            assertTrue(legacyClient.getNetwork().isSmartRouting());
            assertInstanceBean(context, "hazelcastInstance");
            assertEquals("dev", client.clientConfig.getClusterName());
            assertEquals(RoutingMode.ALL_MEMBERS,
                    client.clientConfig.getNetworkConfig().getClusterRoutingConfig().getRoutingMode());
            assertNull(client.memberConfig);
        }

        var member = new ConfigCapture();
        try (var context = context(member, null, null, null, mode("member"))) {
            var toolkit = context.getBean(HzToolkitProperties.class);
            assertEquals(5701, toolkit.getMember().getNetwork().getPort());
            assertInstanceBean(context, "hazelcastMemberInstance");
            assertEquals("dev", member.memberConfig.getClusterName());
            assertEquals(5701, member.memberConfig.getNetworkConfig().getPort());
            assertNull(member.clientConfig);
        }
    }

    @Test
    protected void optionalFlagsDefaultOffWithOrWithoutOptionalClasses() throws IOException {
        try (var filtered = new FilteredClassLoader("javax.cache", "com.hazelcast.spring",
                "org.springframework.boot.actuate", "org.springframework.boot.health",
                "io.micrometer", "org.hibernate", "javax.persistence", "jakarta.persistence")) {
            for (boolean optionalClassesPresent : List.of(true, false)) {
                var capture = new ConfigCapture();
                try (var context = context(capture, optionalClassesPresent ? null : filtered, null, null, mode("member"))) {
                    var toolkit = context.getBean(HzToolkitProperties.class);
                    assertFalse(toolkit.getNearCache().isEnabled());
                    assertFalse(toolkit.getMetrics().isEnabled());
                    assertFalse(toolkit.getMetrics().getDiagnosticEndpoint().isEnabled());
                    assertFalse(toolkit.getHealth().isEnabled());
                    assertFalse(toolkit.getHealth().isRequireDataMember());
                    assertFalse(toolkit.getActuator().getToolkitEndpoint().isEnabled());
                    assertFalse(toolkit.getActuator().getNearCacheCheck().isEnabled());
                    var l2 = toolkit.getHibernate().getL2();
                    assertFalse(l2.isEnabled());
                    assertFalse(l2.isExtendedConfig());
                    assertFalse(l2.isUseQueryCache());
                    assertFalse(l2.isUseStatistics());

                    // Inspect the JCache conditions without constructing a live cache provider.
                    assertEquals(optionalClassesPresent, context.containsBeanDefinition("jCacheManager"));
                    assertEquals(optionalClassesPresent, context.containsBeanDefinition("springCacheManager"));
                    assertInstanceBean(context, "hazelcastMemberInstance");
                    if (optionalClassesPresent) {
                        assertEquals(MANAGED_CONTEXT, capture.memberConfig.getManagedContext().getClass().getName());
                    } else {
                        assertNull(capture.memberConfig.getManagedContext());
                    }
                }
            }
        }
    }

    @Test
    protected void sharedSettingsWinForClientAndMember() throws IOException {
        for (String mode : List.of("client", "member")) {
            assertConnection(mode, "shared", "192.0.2.1:5701", "synthetic-shared", List.of("192.0.2.1:5701"),
                    SHARED);
        }
    }

    @Test
    protected void emptySharedSeedsAndBlankSharedStringsUseModeSpecificSettings() throws IOException {
        String emptyShared = """
                hazelcast:
                  toolkit:
                    cluster-name: " "
                    enterprise-license-key: " "
                    network:
                      seed-members: []
                """;
        // The empty YAML list must clear the lower-priority populated list before legacy fallback.
        assertConnection("client", "legacy-client", "192.0.2.2:5701", "synthetic-legacy", List.of(), SHARED, emptyShared);
        assertConnection("member", "legacy-member", "192.0.2.3:5701", "synthetic-legacy", List.of(), SHARED, emptyShared);
    }

    @Test
    protected void invalidSharedSeedFailsWithoutFallbackAndRedactsTheValue() throws IOException {
        for (String seed : List.of("192.0.2.10:65536", " ")) {
            var capture = new ConfigCapture();
            try (var context = context(capture, null, null, null, LEGACY, invalidSeed(seed))) {
                assertEquals(List.of(seed), context.getBean(HzToolkitProperties.class).getNetwork().getSeedMembers());
                var error = assertThrows(BeanCreationException.class, () -> context.getBean("hazelcastInstance"));
                var cause = assertInstanceOf(IllegalArgumentException.class, error.getMostSpecificCause());
                assertTrue(cause.getMessage().contains("hazelcast.toolkit.network.seed-members[0]"));
                for (Throwable failure = error; failure != null; failure = failure.getCause()) {
                    assertFalse(String.valueOf(failure.getMessage()).contains("192.0.2.10"),
                            "Exception must not disclose the original address");
                    assertFalse(String.valueOf(failure.getMessage()).contains("65536"),
                            "Exception must not disclose the original port");
                }
                assertNull(capture.clientConfig);
                assertFalse(context.getBeanFactory().containsSingleton("hazelcastInstance"));
            }
        }
    }

    @Test
    protected void userCustomizerCanRepairPortBeforeEffectiveValidation() throws IOException {
        var capture = new ConfigCapture();
        HazelcastClientConfigCustomizer repair = config -> {
            assertEquals(List.of("192.0.2.10:65536"), config.getNetworkConfig().getAddresses());
            config.getNetworkConfig().setAddresses(List.of("192.0.2.10:5701"));
        };
        try (var context = context(capture, null, null, repair, LEGACY, invalidSeed("192.0.2.10:65536"))) {
            assertInstanceBean(context, "hazelcastInstance");
            assertEquals(List.of("192.0.2.10:5701"), capture.clientConfig.getNetworkConfig().getAddresses());
        }
    }

    @Test
    protected void noneModeIgnoresInactiveSeedsAndKeepsCallerOwnership() throws IOException {
        var capture = new ConfigCapture();
        var shutdowns = new AtomicInteger();
        HazelcastInstance callerInstance = instance("caller-owned", shutdowns);
        try (var context = context(capture, null, null, null, invalidSeed(" "), mode("none"))) {
            assertEquals(Mode.NONE, context.getBean(HzToolkitProperties.class).getInstance().getMode());
            assertEquals(List.of(" "), context.getBean(HzToolkitProperties.class).getNetwork().getSeedMembers());
            assertEquals(0, context.getBeanNamesForType(HazelcastInstance.class, true, false).length);
        }
        try (var context = context(capture, null, callerInstance, null, invalidSeed(" "), mode("none"))) {
            assertInstanceBean(context, "callerInstance");
            assertSame(callerInstance, context.getBean(HazelcastInstance.class));
        }
        assertEquals(0, shutdowns.get());
        assertEquals("caller-owned", callerInstance.getName());
        assertNull(capture.clientConfig);
        assertNull(capture.memberConfig);
    }

    @Test
    protected void bindsCompactRootsAndOptionalFlagsFromYaml() throws IOException {
        try (var context = context(new ConfigCapture(), null, null, null, """
                hazelcast:
                  toolkit:
                    compact:
                      base-package: fixture.legacy
                      base-packages: [fixture.first, fixture.second]
                    health:
                      enabled: true
                      require-data-member: true
                    metrics:
                      enabled: true
                      diagnostic-endpoint:
                        enabled: true
                    actuator:
                      toolkit-endpoint:
                        enabled: true
                      near-cache-check:
                        enabled: true
                """)) {
            var toolkit = context.getBean(HzToolkitProperties.class);
            assertEquals("fixture.legacy", toolkit.getCompact().getBasePackage());
            assertEquals(List.of("fixture.first", "fixture.second"), toolkit.getCompact().getBasePackages());
            assertTrue(toolkit.getHealth().isEnabled());
            assertTrue(toolkit.getHealth().isRequireDataMember());
            assertTrue(toolkit.getMetrics().isEnabled());
            assertTrue(toolkit.getMetrics().getDiagnosticEndpoint().isEnabled());
            assertTrue(toolkit.getActuator().getToolkitEndpoint().isEnabled());
            assertTrue(toolkit.getActuator().getNearCacheCheck().isEnabled());
        }
    }

    private void assertConnection(String mode, String cluster, String seed, String license, List<String> rawSeeds,
                                  String... sharedSources) throws IOException {
        var capture = new ConfigCapture();
        var documents = new java.util.ArrayList<String>();
        documents.add(LEGACY);
        documents.addAll(List.of(sharedSources));
        documents.add(mode(mode));
        try (var context = context(capture, null, null, null, documents.toArray(String[]::new))) {
            var toolkit = context.getBean(HzToolkitProperties.class);
            assertEquals(rawSeeds, toolkit.getNetwork().getSeedMembers());
            if ("client".equals(mode)) {
                var legacyClient = context.getBean(HazelcastClientProperties.class);
                assertEquals("legacy-client", legacyClient.getClusterName());
                assertTrue("synthetic-legacy".equals(legacyClient.getEnterpriseLicenseKey()), "Legacy client license binding");
                assertEquals("legacy-instance", legacyClient.getInstanceName());
                assertEquals(List.of("192.0.2.2:5701"), legacyClient.getNetwork().getClusterMembers());
                assertFalse(legacyClient.getNetwork().isSmartRouting());
                assertInstanceBean(context, "hazelcastInstance");
                var config = capture.clientConfig;
                assertEquals(cluster, config.getClusterName());
                assertEquals(List.of(seed), config.getNetworkConfig().getAddresses());
                assertEquals(RoutingMode.SINGLE_MEMBER, config.getNetworkConfig().getClusterRoutingConfig().getRoutingMode());
                assertTrue(license.equals(config.getProperties().getProperty(LICENSE_PROPERTY)), "Client license precedence");
                assertNull(capture.memberConfig);
            } else {
                assertInstanceBean(context, "hazelcastMemberInstance");
                var config = capture.memberConfig;
                assertEquals(cluster, config.getClusterName());
                var tcpIp = config.getNetworkConfig().getJoin().getTcpIpConfig();
                assertTrue(tcpIp.isEnabled());
                assertEquals(List.of(seed), tcpIp.getMembers());
                assertTrue(license.equals(config.getProperties().getProperty(LICENSE_PROPERTY)), "Member license precedence");
                assertNull(capture.clientConfig);
            }
        }
    }

    private static String mode(String value) {
        return "hazelcast.toolkit.instance.mode: " + value;
    }

    private static String invalidSeed(String seed) {
        return "hazelcast.toolkit.network.seed-members: [\"" + seed + "\"]";
    }

    private static void assertInstanceBean(AnnotationConfigApplicationContext context, String name) {
        assertEquals(List.of(name), List.of(context.getBeanNamesForType(HazelcastInstance.class, true, false)));
        assertInstanceOf(HazelcastInstance.class, context.getBean(name));
    }

    private AnnotationConfigApplicationContext context(ConfigCapture capture, ClassLoader classLoader,
                                                       HazelcastInstance callerInstance,
                                                       HazelcastClientConfigCustomizer customizer,
                                                       String... yamlDocuments) throws IOException {
        // Spring's annotated reader captures its loader when the context is constructed.
        var thread = Thread.currentThread();
        var originalLoader = thread.getContextClassLoader();
        try {
            if (classLoader != null) {
                thread.setContextClassLoader(classLoader);
            }
            return createContext(capture, callerInstance, customizer, yamlDocuments);
        } finally {
            thread.setContextClassLoader(originalLoader);
        }
    }

    private AnnotationConfigApplicationContext createContext(ConfigCapture capture, HazelcastInstance callerInstance,
                                                             HazelcastClientConfigCustomizer customizer,
                                                             String... yamlDocuments) throws IOException {
        var context = new AnnotationConfigApplicationContext();
        try {
            var sources = context.getEnvironment().getPropertySources();
            sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
            sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
            for (int i = 0; i < yamlDocuments.length; i++) {
                var yaml = new ByteArrayResource(yamlDocuments[i].getBytes(StandardCharsets.UTF_8));
                new YamlPropertySourceLoader().load("configuration-compatibility-" + i, yaml).forEach(sources::addFirst);
            }
            ConfigurationPropertiesBindingPostProcessor.register(context);
            if (callerInstance != null) {
                context.getBeanFactory().registerSingleton("callerInstance", callerInstance);
            }
            if (customizer != null) {
                context.registerBean(HazelcastClientConfigCustomizer.class, () -> customizer);
            }
            context.register(configurations);
            context.addBeanFactoryPostProcessor(factory -> {
                for (String name : factory.getBeanDefinitionNames()) {
                    factory.getBeanDefinition(name).setLazyInit(true);
                }
                factory.addBeanPostProcessor(capture);
            });
            context.refresh();
            return context;
        } catch (IOException | RuntimeException | Error failure) {
            context.close();
            throw failure;
        }
    }

    private static HazelcastInstance instance(String name, AtomicInteger shutdowns) {
        return (HazelcastInstance) Proxy.newProxyInstance(HazelcastInstance.class.getClassLoader(),
                new Class<?>[]{HazelcastInstance.class}, (proxy, method, arguments) -> switch (method.getName()) {
                    case "getName", "toString" -> name;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == arguments[0];
                    case "shutdown" -> {
                        shutdowns.incrementAndGet();
                        yield null;
                    }
                    default -> throw new AssertionError("Unexpected instance method: " + method.getName());
                });
    }

    // Let each starter resolve and configure its own factories; replace only the step that would start networking.
    private static final class ConfigCapture implements BeanPostProcessor {
        private ClientConfig clientConfig;
        private Config memberConfig;

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (bean instanceof HazelcastClientFactory client) {
                return new HazelcastClientFactory(new ReflectionsClassScanner()) {
                    @Override
                    public HazelcastInstance createClient(String name, String cluster, List<String> seeds,
                                                          boolean smartRouting, String compactRoot) {
                        throw new AssertionError("Expected the starter's full client factory call");
                    }

                    @Override
                    public HazelcastInstance createClient(String baseName, String explicitName, String applicationName,
                                                          String cluster, List<String> seeds, boolean smartRouting,
                                                          String compactRoot) {
                        clientConfig = client.createClientConfig(baseName, explicitName, applicationName, cluster, seeds,
                                smartRouting, compactRoot);
                        return instance("captured-client", new AtomicInteger());
                    }
                };
            }
            if (bean instanceof HazelcastMemberFactory member) {
                return new HazelcastMemberFactory(new ReflectionsClassScanner()) {
                    @Override
                    public HazelcastInstance createMember(String name, String cluster, boolean liteMember, int port,
                                                          boolean autoIncrement, String publicAddress,
                                                          boolean autoDetection, boolean multicast, List<String> seeds,
                                                          String compactRoot) {
                        memberConfig = member.createMemberConfig(name, cluster, liteMember, port, autoIncrement,
                                publicAddress, autoDetection, multicast, seeds, compactRoot);
                        return instance("captured-member", new AtomicInteger());
                    }
                };
            }
            return bean;
        }
    }
}
