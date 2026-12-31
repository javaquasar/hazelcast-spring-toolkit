package io.github.javaquasar.hazelcast.toolkit.spring.test;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastClientProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.config.InstantiationAwareBeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.CompositePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ByteArrayResource;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public abstract class StartupPropertyDiagnosticsTestSupport {

    protected static final String WRONG_MODE = "hazelcast.toolkit.instance-mode";
    private static final String WRONG_SHARED = "hazelcast.toolkit.network.cluster-members";
    private static final String WRONG_CLIENT = "hazelcast.client.network.seed-members";
    private static final String MODE = "hazelcast.toolkit.instance.mode";
    private static final String SHARED_SEEDS = "hazelcast.toolkit.network.seed-members";
    private static final String CLIENT_SEEDS = "hazelcast.client.network.cluster-members";
    private static final String MEMBER_SEEDS = "hazelcast.toolkit.member.network.join.tcp-ip-members";
    protected static final String MODE_WARNING = "Ignored " + WRONG_MODE + "; use " + MODE + " (client, member or none).";
    private static final String SHARED_WARNING = "Ignored " + WRONG_SHARED + "; use " + SHARED_SEEDS + " (shared).";
    private static final String CLIENT_WARNING = "Ignored " + WRONG_CLIENT + "; use " + CLIENT_SEEDS
            + " (client only) or " + SHARED_SEEDS + " (shared).";
    private static final String SECRET = "synthetic-license-sentinel";
    private static final String SEED = "192.0.2.1:5701";
    private static final String LEGACY_SEED = "192.0.2.2:5701";
    private static final String INVALID_SEED = "192.0.2.3:65536";
    private static final String PLACEHOLDER_KEY = "startup-diagnostics-placeholder";
    private static final String PLACEHOLDER = "${" + PLACEHOLDER_KEY + "}";
    private static final String STOP = "synthetic-factory-stop";

    private final Class<?>[] configurations;
    private final List<LogRecord> records = new ArrayList<>();
    private final Logger logger = Logger.getLogger(
            "io.github.javaquasar.hazelcast.toolkit.spring.config.StartupPropertyDiagnostics");
    private final Handler capture = new Handler() {
        @Override public void publish(LogRecord record) { records.add(record); }
        @Override public void flush() {}
        @Override public void close() {}
    };

    protected StartupPropertyDiagnosticsTestSupport(Class<?>... configurations) {
        this.configurations = configurations;
    }

    @BeforeEach
    protected void captureDiagnostics() {
        logger.addHandler(capture);
    }

    @AfterEach
    protected void stopCapturingDiagnostics() {
        logger.removeHandler(capture);
    }

    @Test
    protected void misplacedModeWarnsAndLeavesDefaultClient() {
        assertClient(Map.of(WRONG_MODE, "member"), List.of(MODE_WARNING), List.of());
    }

    @Test
    protected void misplacedSharedSeedWarnsForCommaSeparatedValue() {
        assertClient(Map.of(WRONG_SHARED, SECRET + "," + INVALID_SEED), List.of(SHARED_WARNING), List.of());
    }

    @Test
    protected void misplacedClientSeedWarnsForIndexedValue() {
        assertClient(Map.of(WRONG_CLIENT + "[0]", PLACEHOLDER), List.of(CLIENT_WARNING), List.of());
    }

    @Test
    protected void binderDoesNotTreatTheThreeMistakesAsAliases() {
        var toolkit = new HzToolkitProperties();
        var client = new HazelcastClientProperties();
        var binder = new Binder(new MapConfigurationPropertySource(Map.of(
                WRONG_MODE, "member", WRONG_SHARED + "[0]", SEED, WRONG_CLIENT + "[0]", SEED)));
        binder.bind("hazelcast.toolkit", Bindable.ofInstance(toolkit));
        binder.bind("hazelcast.client", Bindable.ofInstance(client));
        assertEquals(Mode.CLIENT, toolkit.getInstance().getMode());
        assertEquals(List.of(), toolkit.getNetwork().getSeedMembers());
        assertEquals(List.of(), client.getNetwork().getClusterMembers());
    }

    @Test
    protected void yamlListsAndRepeatedSourcesWarnOnceBeforeThrowingFactory() throws IOException {
        var probe = new FactoryProbe();
        var yaml = new ByteArrayResource("""
                hazelcast:
                  toolkit:
                    instance-mode: synthetic-license-sentinel
                    network:
                      cluster-members: ["192.0.2.3:65536", "synthetic-license-sentinel"]
                  client:
                    network:
                      seed-members: ["${startup-diagnostics-placeholder}", "synthetic-license-sentinel"]
                """.getBytes(StandardCharsets.UTF_8));
        var loader = new YamlPropertySourceLoader();
        var sources = loader.load("startup-properties", yaml);
        var repeated = loader.load("repeated-startup-properties", yaml);
        withMap(runner(probe), Map.of(MODE, "client", SHARED_SEEDS, SEED, CLIENT_SEEDS, INVALID_SEED,
                "hazelcast.toolkit.cluster-name", "shared", "hazelcast.client.cluster-name", "legacy"))
                .withInitializer(context -> {
                    var properties = context.getEnvironment().getPropertySources();
                    sources.forEach(properties::addFirst);
                    repeated.forEach(properties::addFirst);
                })
                .run(context -> {
                    assertFactoryFailure(context.getStartupFailure());
                    probe.assertCall(Mode.CLIENT, "shared", List.of(SEED),
                            List.of(MODE_WARNING, SHARED_WARNING, CLIENT_WARNING));
                });
    }

    @Test
    protected void managedMemberWarnsOnlyAboutSharedKeys() {
        var probe = new FactoryProbe();
        withMap(runner(probe), Map.of(MODE, "member", WRONG_MODE, SECRET,
                WRONG_SHARED + "[0]", PLACEHOLDER, WRONG_CLIENT, SECRET, CLIENT_SEEDS, INVALID_SEED,
                SHARED_SEEDS, SEED, MEMBER_SEEDS, INVALID_SEED,
                "hazelcast.toolkit.cluster-name", "shared", "hazelcast.toolkit.member.cluster-name", "legacy"))
                .run(context -> {
                    assertFactoryFailure(context.getStartupFailure());
                    probe.assertCall(Mode.MEMBER, "shared", List.of(SEED), List.of(MODE_WARNING, SHARED_WARNING));
                });
    }

    @Test
    protected void warnsForClientWithoutJCache() throws IOException {
        assertWithoutJCache(Mode.CLIENT,
                Map.of(WRONG_MODE, "member", WRONG_SHARED, SECRET, WRONG_CLIENT, SECRET),
                List.of(MODE_WARNING, SHARED_WARNING, CLIENT_WARNING));
    }

    @Test
    protected void warnsForMemberWithoutJCache() throws IOException {
        assertWithoutJCache(Mode.MEMBER,
                Map.of(MODE, "member", WRONG_MODE, SECRET, WRONG_SHARED, SECRET, WRONG_CLIENT, SECRET),
                List.of(MODE_WARNING, SHARED_WARNING));
    }

    @Test
    protected void validLegacySeedsAndUnrelatedKeysAreSilent() {
        assertClient(Map.of(CLIENT_SEEDS + "[0]", LEGACY_SEED,
                "hazelcast.toolkit.network.unrelated-key", SECRET), List.of(), List.of(LEGACY_SEED));
    }

    @Test
    protected void validLegacyMemberSeedsAndInactiveClientMistakeAreSilent() {
        var probe = new FactoryProbe();
        withMap(runner(probe), Map.of(MODE, "member", MEMBER_SEEDS, LEGACY_SEED, WRONG_CLIENT, SECRET))
                .run(context -> {
                    assertFactoryFailure(context.getStartupFailure());
                    probe.assertCall(Mode.MEMBER, "dev", List.of(LEGACY_SEED), List.of());
                });
    }

    @Test
    protected void omittedInputsAreSilent() {
        assertClient(Map.of(), List.of(), List.of());
    }

    @Test
    protected void validCamelCaseSeedsAreSilent() {
        assertClient(Map.of("hazelcast.toolkit.network.seedMembers", SEED,
                "hazelcast.client.network.clusterMembers", INVALID_SEED), List.of(), List.of(SEED));
    }

    @Test
    protected void environmentAliasesAreNotMistakenForMisplacedKeys() {
        var probe = new FactoryProbe();
        runner(probe).withInitializer(context -> {
            var environment = context.getEnvironment();
            environment.getPropertySources().addFirst(
                    new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, Map.of(
                            "HAZELCAST_TOOLKIT_INSTANCE_MODE", "client",
                            "HAZELCAST_TOOLKIT_NETWORK_SEEDMEMBERS", SEED,
                            "HAZELCAST_CLIENT_NETWORK_CLUSTERMEMBERS", INVALID_SEED,
                            "HAZELCAST_TOOLKIT_NETWORK_CLUSTER_MEMBERS", SECRET,
                            "HAZELCAST_CLIENT_NETWORK_SEED_MEMBERS", SECRET)));
            ConfigurationPropertySources.attach(environment);
        })
                .run(context -> {
                    assertFactoryFailure(context.getStartupFailure());
                    probe.assertCall(Mode.CLIENT, "dev", List.of(SEED), List.of());
                });
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    protected void diagnosticsSkipOpaqueSourcesAndOnlyProbeKnownKeys(CapturedOutput output) {
        String sentinel = "synthetic-property-source-exception";
        var opaqueReads = new AtomicInteger();
        var rejectedMapProbes = new AtomicInteger();
        var opaque = new PropertySource<Object>("opaque-startup-source") {
            @Override
            public Object getProperty(String name) {
                if (WRONG_MODE.equals(name) || name.startsWith(WRONG_SHARED) || name.startsWith(WRONG_CLIENT)) {
                    opaqueReads.incrementAndGet();
                    throw new IllegalStateException(sentinel);
                }
                return null;
            }
        };
        var guarded = new HashMap<String, Object>(Map.of(WRONG_SHARED + "[0]", SECRET)) {
            @Override
            public boolean containsKey(Object key) {
                if (WRONG_MODE.equals(key)) {
                    rejectedMapProbes.incrementAndGet();
                    throw new IllegalStateException(sentinel);
                }
                return super.containsKey(key);
            }

            @Override
            public Set<String> keySet() {
                throw new AssertionError("Diagnostics enumerated keys");
            }

            @Override
            public Set<Map.Entry<String, Object>> entrySet() {
                throw new AssertionError("Diagnostics enumerated entries");
            }
        };
        var nested = new CompositePropertySource("nested-startup-sources");
        nested.addPropertySource(new MapPropertySource("guarded-startup-map", guarded));
        nested.addPropertySource(new MapPropertySource("mode-startup-map", Map.of(WRONG_MODE, SECRET)));
        nested.addPropertySource(new SimpleCommandLinePropertySource("--" + WRONG_CLIENT + "=" + SECRET));
        var composite = new CompositePropertySource("composite-startup-sources");
        composite.addPropertySource(opaque);
        composite.addPropertySource(nested);

        var instance = standInInstance("created", true);
        var probe = new FactoryProbe(instance);
        withMap(runner(probe), Map.of(SHARED_SEEDS, SEED)).withInitializer(context ->
                context.getBeanFactory().addBeanPostProcessor(new InstantiationAwareBeanPostProcessor() {
                    @Override
                    public Object postProcessBeforeInstantiation(Class<?> beanClass, String beanName) {
                        if ("hazelcastInstance".equals(beanName)) {
                            // Bind first so guarded sources measure diagnostics, not Spring's binder.
                            context.getBean(HzToolkitProperties.class);
                            context.getBean(HazelcastClientProperties.class);
                            context.getEnvironment().getPropertySources().addFirst(composite);
                        }
                        return null;
                    }
                })).run(context -> {
                    assertSame(instance, context.getBean(HazelcastInstance.class));
                    probe.assertCall(Mode.CLIENT, "dev", List.of(SEED),
                            List.of(MODE_WARNING, SHARED_WARNING, CLIENT_WARNING));
                    assertEquals(0, opaqueReads.get());
                    assertEquals(1, rejectedMapProbes.get());
                    assertFalse(output.getAll().contains(sentinel));
                });
    }

    @Test
    protected void noneAndSuppliedInstanceDoNotWarn() {
        var probe = new FactoryProbe();
        var mistakes = Map.<String, Object>of(WRONG_MODE, SECRET, WRONG_SHARED, SECRET, WRONG_CLIENT, SECRET);
        withMap(runner(probe).withPropertyValues(MODE + "=none"), mistakes).run(context -> {
            assertEquals(0, context.getBeanNamesForType(HazelcastInstance.class).length);
            assertEquals(List.of(), warnings());
        });
        var supplied = standInInstance("supplied", false);
        for (String mode : List.of("client", "member")) {
            withMap(runner(probe).withPropertyValues(MODE + "=" + mode).withInitializer(context ->
                    context.getBeanFactory().registerSingleton("supplied", supplied)), mistakes).run(context -> {
                        assertSame(supplied, context.getBean(HazelcastInstance.class));
                        assertEquals(List.of(), warnings());
                    });
        }
        assertEquals(List.of(), probe.calls);
    }

    private static HazelcastInstance standInInstance(String name, boolean managed) {
        return (HazelcastInstance) Proxy.newProxyInstance(
                HazelcastInstance.class.getClassLoader(), new Class<?>[]{HazelcastInstance.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName", "toString" -> name;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "shutdown" -> {
                        if (!managed) {
                            throw new AssertionError(method.getName());
                        }
                        yield null;
                    }
                    default -> throw new AssertionError(method.getName());
                });
    }

    @Test
    protected void invalidEffectiveSeedKeepsItsIndexedPath() {
        var probe = new FactoryProbe();
        // The resolver rejects blank entries before the probe replaces factory-level port validation.
        withMap(runner(probe), Map.of(WRONG_SHARED, SECRET, SHARED_SEEDS + "[0]", " ",
                CLIENT_SEEDS, LEGACY_SEED)).run(context -> {
                    var failure = assertInstanceOf(IllegalArgumentException.class, rootCause(context.getStartupFailure()));
                    assertEquals(SHARED_SEEDS + "[0] must be a non-blank address with an optional port in the range 1-65535",
                            failure.getMessage());
                    assertEquals(List.of(SHARED_WARNING), warnings());
                    assertEquals(List.of(), probe.calls);
                });
    }

    @Test
    protected void warningContractRejectsHiddenValues() {
        var record = new LogRecord(Level.WARNING, MODE_WARNING);
        records.add(record);
        assertEquals(List.of(MODE_WARNING), warnings());
        record.setParameters(new Object[]{SECRET});
        assertThrows(AssertionError.class, this::warnings);
        record.setParameters(new Object[0]);
        assertEquals(List.of(MODE_WARNING), warnings());
        record.setThrown(new IllegalArgumentException(SECRET));
        assertThrows(AssertionError.class, this::warnings);
    }

    protected final List<String> warnings() {
        return records.stream().map(record -> {
            assertEquals(Level.WARNING, record.getLevel());
            assertTrue(record.getParameters() == null || record.getParameters().length == 0,
                    "Startup warnings must not carry parameters");
            assertTrue(record.getThrown() == null, "Startup warnings must not carry an exception");
            return record.getMessage();
        }).toList();
    }

    private void assertClient(Map<String, Object> values, List<String> expected, List<String> seeds) {
        var probe = new FactoryProbe();
        withMap(runner(probe), values).run(context -> {
            assertFactoryFailure(context.getStartupFailure());
            probe.assertCall(Mode.CLIENT, "dev", seeds, expected);
        });
    }

    private void assertWithoutJCache(Mode mode, Map<String, Object> values, List<String> expected) throws IOException {
        var probe = new FactoryProbe();
        try (var loader = new FilteredClassLoader("javax.cache", "com.hazelcast.spring")) {
            withMap(runner(probe).withClassLoader(loader), values).run(context -> {
                assertFactoryFailure(context.getStartupFailure());
                probe.assertCall(mode, "dev", List.of(), expected);
            });
        }
    }

    private ApplicationContextRunner runner(FactoryProbe probe) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
                .withConfiguration(AutoConfigurations.of(configurations))
                .withInitializer(context -> {
                    var sources = context.getEnvironment().getPropertySources();
                    sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                    sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                })
                .withBean(HazelcastClientFactory.class, probe::clientFactory)
                .withBean(HazelcastMemberFactory.class, probe::memberFactory);
    }

    private static ApplicationContextRunner withMap(ApplicationContextRunner runner, Map<String, Object> values) {
        return runner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("startup-property-map", values) {
                    @Override
                    public Object getProperty(String name) {
                        if (PLACEHOLDER_KEY.equals(name)) {
                            throw new AssertionError("A misplaced value's placeholder was resolved");
                        }
                        return super.getProperty(name);
                    }
                }));
    }

    private static void assertFactoryFailure(Throwable startupFailure) {
        assertEquals(STOP, rootCause(startupFailure).getMessage());
    }

    private static Throwable rootCause(Throwable failure) {
        assertNotNull(failure, "Expected the context startup to fail without connecting");
        while (failure.getCause() != null) {
            failure = failure.getCause();
        }
        return failure;
    }

    private record Call(Mode mode, String cluster, List<String> seeds, List<String> warnings) {
    }

    private final class FactoryProbe {
        private final List<Call> calls = new ArrayList<>();
        private final HazelcastInstance result;

        private FactoryProbe() {
            this(null);
        }

        private FactoryProbe(HazelcastInstance result) {
            this.result = result;
        }

        private HazelcastClientFactory clientFactory() {
            return new HazelcastClientFactory(new ReflectionsClassScanner()) {
                @Override
                public HazelcastInstance createClient(String baseName, String explicitName, String applicationName,
                                                       String cluster, List<String> seeds, boolean smartRouting,
                                                       String compactRoot) {
                    return recordCall(Mode.CLIENT, cluster, seeds);
                }
            };
        }

        private HazelcastMemberFactory memberFactory() {
            return new HazelcastMemberFactory(new ReflectionsClassScanner()) {
                @Override
                public HazelcastInstance createMember(String name, String cluster, boolean liteMember, int port,
                                                       boolean autoIncrement, String publicAddress,
                                                       boolean autoDetection, boolean multicast, List<String> seeds,
                                                       String compactRoot) {
                    return recordCall(Mode.MEMBER, cluster, seeds);
                }
            };
        }

        private HazelcastInstance recordCall(Mode mode, String cluster, List<String> seeds) {
            calls.add(new Call(mode, cluster, List.copyOf(seeds), warnings()));
            if (result != null) {
                return result;
            }
            throw new IllegalStateException(STOP);
        }

        private void assertCall(Mode mode, String cluster, List<String> seeds, List<String> expected) {
            assertEquals(List.of(new Call(mode, cluster, seeds, expected)), calls);
            assertEquals(expected, warnings());
        }
    }
}
