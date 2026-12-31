package io.github.javaquasar.hazelcast.toolkit.spring.test;

import com.hazelcast.config.Config;
import com.hazelcast.config.EvictionPolicy;
import com.hazelcast.config.MapConfig;
import com.hazelcast.config.MaxSizePolicy;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import io.github.javaquasar.hazelcast.toolkit.spring.test.compact.ManagedCompactTestSupport.InjectedSerializer;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

public abstract class MemberMapBindingTestSupport {

    protected static final String MAPS = "hazelcast.toolkit.member.maps";
    protected static final String VALID_MAP = """
            maps:
              - name: orders.eu
                time-to-live-seconds: 300
            """;

    @TempDir
    Path yamlDirectory;

    @Test
    protected void discoversAndAppliesYamlBeforeAllOrderedMemberCustomizers() throws IOException {
        var compactRegistrations = new AtomicInteger();
        var first = new FirstCustomizer(config -> {
            assertThat(compactRegistrations.get()).as("Compact registration before the first customizer").isPositive();
            assertThat(config.getMapConfigs()).containsOnlyKeys("orders.eu", "Orders.eu", "orders-current", "1_lookup");
            MapConfig orders = config.findMapConfig("orders.eu");
            assertThat(orders.getTimeToLiveSeconds()).isEqualTo(300);
            assertThat(orders.getMaxIdleSeconds()).isEqualTo(60);
            assertThat(config.findMapConfig("Orders.eu").getTimeToLiveSeconds()).isZero();
            assertThat(config.findMapConfig("Orders.eu").getMaxIdleSeconds()).isZero();
            assertEviction(orders, 10000, EvictionPolicy.LRU);
            assertEviction(config.findMapConfig("1_lookup"), 2000, EvictionPolicy.LFU);
            config.getMapConfigs().get("orders.eu").setTimeToLiveSeconds(42);
            config.addMapConfig(new MapConfig("orders-*").setTimeToLiveSeconds(99).setMaxIdleSeconds(20));
        });
        var last = new LastCustomizer(config -> {
            assertThat(config.findMapConfig("orders.eu").getTimeToLiveSeconds()).isEqualTo(42);
            assertThat(config.findMapConfig("orders-current").getTimeToLiveSeconds()).isEqualTo(9);
            config.addMapConfig(new MapConfig("orders-current").setMaxIdleSeconds(7));
        });
        member("""
                maps:
                  - name: orders.eu
                    time-to-live-seconds: 300
                    max-idle-seconds: 60
                    eviction:
                      size: 10000
                      policy: LRU
                  - name: Orders.eu
                    time-to-live-seconds: 0
                    max-idle-seconds: 0
                  - name: orders-current
                    time-to-live-seconds: 9
                  - name: 1_lookup
                    eviction:
                      size: 2000
                      policy: LFU
                unrelated-option: tolerated
                """)
                .withPropertyValues("hazelcast.toolkit.compact.base-package=" + InjectedSerializer.class.getPackageName())
                .withBean(InjectedSerializer.class, () -> new InjectedSerializer(compactRegistrations))
                .withBean(LastCustomizer.class, () -> last)
                .withBean(FirstCustomizer.class, () -> first)
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(HazelcastInstance.class).hasBean("jCacheManager");
                    Config config = context.getBean(HazelcastInstance.class).getConfig();
                    assertThat(config.findMapConfig("orders.eu").getTimeToLiveSeconds()).isEqualTo(42);
                    assertThat(config.findMapConfig("orders-current").getTimeToLiveSeconds()).isZero();
                    assertThat(config.findMapConfig("orders-current").getMaxIdleSeconds()).isEqualTo(7);
                    assertThat(config.findMapConfig("orders-other").getTimeToLiveSeconds()).isEqualTo(99);
                    assertThat(config.findMapConfig("orders-other").getMaxIdleSeconds()).isEqualTo(20);
                    assertThat(config.findMapConfig("unmatched").getTimeToLiveSeconds()).isZero();
                    assertThat(config.findMapConfig("unmatched").getMaxIdleSeconds()).isZero();
                });
    }

    @Test
    protected void discoversMemberMapsWithoutJCache() throws IOException {
        try (var loader = new FilteredClassLoader("javax.cache")) {
            member(VALID_MAP).withClassLoader(loader).run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(HazelcastInstance.class).doesNotHaveBean("jCacheManager");
                assertThat(context.getBean(HazelcastInstance.class).getConfig()
                        .findMapConfig("orders.eu").getTimeToLiveSeconds()).isEqualTo(300);
            });
            assertRejected(member(firstEntry("name: orders\n  time-to-live-seconds: -1")).withClassLoader(loader),
                    MAPS + "[0].time-to-live-seconds");
        }
    }

    @Test
    protected void omittedAndEmptyMapsKeepLegacyCustomization() throws IOException {
        for (String yaml : List.of("unrelated-option: tolerated", "maps: []")) {
            member(yaml).withBean(FirstCustomizer.class, () -> new FirstCustomizer(config -> {
                assertThat(config.getMapConfigs()).isEmpty();
                config.addMapConfig(new MapConfig("manual").setTimeToLiveSeconds(32));
            })).run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(HazelcastInstance.class);
                assertThat(context.getBean(HazelcastInstance.class).getConfig()
                        .findMapConfig("manual").getTimeToLiveSeconds()).isEqualTo(32);
            });
        }

        try (var loader = new FilteredClassLoader("javax.cache")) {
            application(memberYaml("maps: []"))
                    .withClassLoader(loader)
                    .withPropertyValues("hazelcast.toolkit.instance.mode=NONE")
                    .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(HazelcastInstance.class));
        }
    }

    @Test
    protected void activeProfileReplacesTheEntireListIncludingShadowedInvalidSettings() throws IOException {
        var base = """
                maps:
                  - name: orders.eu
                    time-to-live-seconds: 300
                    misspelled-setting: true
                  - name: old-map
                    max-idle-seconds: 60
                """;
        var override = """
                maps:
                  - name: orders.eu
                    max-idle-seconds: 2
                """;
        profiledMember(base, override).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(HazelcastInstance.class);
            Config config = context.getBean(HazelcastInstance.class).getConfig();
            assertThat(config.getMapConfigs()).containsKey("orders.eu").doesNotContainKey("old-map");
            assertThat(config.findMapConfig("orders.eu").getTimeToLiveSeconds()).isZero();
            assertThat(config.findMapConfig("orders.eu").getMaxIdleSeconds()).isEqualTo(2);
        });
    }

    @Test
    protected void emptyActiveProfileListClearsTheBaseList() throws IOException {
        profiledMember(VALID_MAP, "maps: []").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(HazelcastInstance.class);
            assertThat(context.getBean(HazelcastInstance.class).getConfig().getMapConfigs()).doesNotContainKey("orders.eu");
        });
    }

    @Test
    protected void emptyObjectsAreNotAValidWayToClearRetention() throws IOException {
        for (String override : List.of("maps: {}", "maps: [{}]")) {
            var runner = profiledMember(VALID_MAP, override);
            if (retainsEmptyYamlShapes()) {
                assertRejected(runner, MAPS);
            } else {
                // Boot 3/4 discard these keys before the toolkit sees the Environment.
                runner.run(context -> {
                    assertThat(context).hasNotFailed();
                    var member = context.getBean(HazelcastInstance.class);
                    assertThat(member.getConfig().findMapConfig("orders.eu").getTimeToLiveSeconds()).isEqualTo(300);
                });
            }
        }
    }

    @Test
    protected void rejectsSizeUnitAsEvictionPolicyInWinningProfile() throws IOException {
        assertRejected(profiledMember(VALID_MAP, """
                maps:
                  - name: orders.eu
                    eviction: {size: 1, policy: PER_NODE}
                """), MAPS + "[0].eviction.policy", "LRU or LFU");
    }

    @Test
    protected void rejectsMalformedWinningProfileInsteadOfFallingBackOrFillingFromBase() throws IOException {
        assertRejected(profiledMember(VALID_MAP, """
                maps:
                  - name: orders.eu
                    time-to-live-seconds: -1
                """), MAPS + "[0].time-to-live-seconds");
        assertRejected(profiledMember(VALID_MAP, """
                maps:
                  - name: orders.eu
                """), MAPS + "[0]");
        assertRejected(profiledMember(VALID_MAP, """
                maps:
                  orders.eu:
                    time-to-live-seconds: 7
                """), MAPS);
    }

    @TestFactory
    protected Stream<DynamicTest> rejectsBadNameValuesAndKeyedMapDeclarations() {
        var probeNames = List.of("ord/ers", "orders-*", "orders@eu", " orders ", "orders.eu");
        var keyed = Stream.concat(Stream.of("orders"), probeNames.stream()).map(name ->
                invalid("keyed object: '" + name + "'", "maps:\n  \"" + name + "\":\n    time-to-live-seconds: 2", ""));
        var names = Stream.concat(probeNames.stream().filter(name -> !name.equals("orders.eu")),
                        Stream.of("", " ", "default", "__internal", "-prefix", ".prefix", "with space", "all*"))
                .map(name -> invalid("literal name: '" + name + "'",
                        firstEntry("name: \"" + name + "\"\n  time-to-live-seconds: 2"), "[0].name"));
        return cases(Stream.concat(keyed, names));
    }

    @TestFactory
    protected Stream<DynamicTest> rejectsMalformedEntriesAndUnknownOrEmptySettings() {
        var visible = Stream.of(
                invalid("scalar rather than a list", "maps: orders", ""),
                invalid("scalar list element", "maps: [orders]", "[0]"),
                invalid("nested list element", "maps: [[orders]]", "[0]"),
                invalid("null list element", "maps: [null]", "[0]"),
                invalid("missing name", firstEntry("time-to-live-seconds: 2"), "[0].name"),
                invalid("numeric name scalar", firstEntry("name: 123\n  time-to-live-seconds: 2"), "[0].name"),
                invalid("boolean name scalar", firstEntry("name: true\n  time-to-live-seconds: 2"), "[0].name"),
                invalid("only a name", firstEntry("name: orders"), "[0]"),
                field("unknown field", "time-to-live-seconds: 2\n  time-to-life-seconds: 3", "time-to-life-seconds"),
                field("null TTL", "time-to-live-seconds: null", "time-to-live-seconds"),
                field("empty idle", "max-idle-seconds: ''", "max-idle-seconds"),
                field("non-scalar TTL", "time-to-live-seconds: [2]", "time-to-live-seconds"),
                field("non-integer TTL", "time-to-live-seconds: 2.5", "time-to-live-seconds"),
                field("boolean TTL", "time-to-live-seconds: true", "time-to-live-seconds"),
                field("negative TTL", "time-to-live-seconds: -1", "time-to-live-seconds"),
                field("TTL overflow", "time-to-live-seconds: 2147483648", "time-to-live-seconds"),
                field("negative idle", "max-idle-seconds: -1", "max-idle-seconds"),
                field("idle of one second", "max-idle-seconds: 1", "max-idle-seconds"),
                field("idle overflow", "max-idle-seconds: 2147483648", "max-idle-seconds"));
        // Boot 3 and 4 drop empty objects and expose an empty list as an empty string.
        var boot2Only = Stream.of(
                invalid("empty keyed object rather than a list", "maps: {}", ""),
                invalid("empty scalar rather than a list", "maps: ''", ""),
                invalid("empty record", "maps: [{}]", "[0]"),
                field("empty unknown field", "time-to-live-seconds: 2\n  unknown: {}", "unknown"));
        return cases(retainsEmptyYamlShapes() ? Stream.concat(visible, boot2Only) : visible);
    }

    @TestFactory
    protected Stream<DynamicTest> rejectsBadEvictionBlocks() {
        return cases(Stream.of(
                field("null eviction", "eviction: null", "eviction"),
                field("scalar eviction", "eviction: LRU", "eviction"),
                field("list eviction", "eviction: [LRU, 1]", "eviction"),
                field("missing size", "eviction: { policy: LRU }", "eviction.size"),
                field("missing policy", "eviction: { size: 1 }", "eviction.policy"),
                field("zero size", "eviction: { size: 0, policy: LRU }", "eviction.size"),
                field("negative size", "eviction: { size: -1, policy: LRU }", "eviction.size"),
                field("size overflow", "eviction: { size: 2147483648, policy: LRU }", "eviction.size"),
                field("bad size type", "eviction: { size: large, policy: LRU }", "eviction.size"),
                field("unknown policy", "eviction: { size: 1, policy: FIFO }", "eviction.policy"),
                field("unsupported policy", "eviction: { size: 1, policy: NONE }", "eviction.policy"),
                field("different size unit", "eviction: { size: 1, policy: LFU, max-size-policy: USED_HEAP_SIZE }",
                        "eviction.max-size-policy")));
    }

    @Test
    protected void rejectsEmptyEvictionBlock() throws IOException {
        var runner = member(firstEntry("name: orders\n  eviction: {}"));
        if (retainsEmptyYamlShapes()) {
            assertRejected(runner, MAPS + "[0].eviction");
        } else {
            assertRejected(runner, MAPS + "[0]", "at least one");
        }
    }

    @Test
    protected void reportsBothDuplicateIndicesAndDoesNotStartForAnInvalidLaterRecord() throws IOException {
        assertRejected(member("""
                maps:
                  - name: orders.eu
                    time-to-live-seconds: 300
                  - name: orders.eu
                    max-idle-seconds: 60
                """), MAPS + "[0]", MAPS + "[1].name");
        var customizerCalls = new AtomicInteger();
        assertRejected(member(VALID_MAP + """
                  - name: second
                    max-idle-seconds: 1
                """).withBean(FirstCustomizer.class, () -> new FirstCustomizer(config -> customizerCalls.incrementAndGet())),
                MAPS + "[1].max-idle-seconds");
        assertThat(customizerCalls.get()).as("customizers cannot observe a partly applied list").isZero();
    }

    @Test
    protected void rejectsClientNoneAndLiteMembers() throws IOException {
        assertRejected(application(memberYaml(VALID_MAP)), MAPS, "CLIENT");
        for (String mode : List.of("CLIENT", "NONE")) {
            assertRejected(application(memberYaml(VALID_MAP)).withPropertyValues("hazelcast.toolkit.instance.mode=" + mode),
                    MAPS, mode);
        }
        assertRejected(member(VALID_MAP).withPropertyValues("hazelcast.toolkit.member.lite-member=true"), MAPS, "lite");
        assertRejected(member(VALID_MAP)
                .withBean(LastCustomizer.class, () -> new LastCustomizer(config -> config.setLiteMember(true))),
                MAPS, "lite");
    }

    @Test
    protected void rejectsApplicationOwnedInstancesAndReplacementFactories() throws IOException {
        for (String beanName : List.of("externalMember", "hazelcastMemberInstance")) {
            assertRejected(member(VALID_MAP)
                            .withBean(beanName, HazelcastInstance.class, MemberMapBindingTestSupport::externalInstance,
                                    definition -> definition.setDestroyMethodName("")),
                    MAPS, "HazelcastInstance");
        }
        for (String beanName : List.of("externalFactory", "hazelcastMemberFactory")) {
            assertRejected(member(VALID_MAP).withBean(beanName, HazelcastMemberFactory.class,
                            () -> new HazelcastMemberFactory(new ReflectionsClassScanner())),
                    MAPS, "HazelcastMemberFactory");
        }
    }

    @Test
    protected void retainsFinalNetworkValidation() throws IOException {
        assertRejected(member(VALID_MAP).withBean(LastCustomizer.class,
                        () -> new LastCustomizer(config -> config.getNetworkConfig().setPublicAddress("localhost:no-port"))),
                "hazelcast.toolkit.member.network.public-address");
    }

    protected final ApplicationContextRunner application(String yaml) throws IOException {
        Path yamlFile = Files.writeString(Files.createTempFile(yamlDirectory, "member-map-", ".yml"), yaml);
        return new ApplicationContextRunner()
                .withUserConfiguration(Application.class)
                .withPropertyValues("spring.config.location=" + yamlFile.toUri(),
                        "management.metrics.use-global-registry=false")
                .withInitializer(context -> ConfigDataEnvironmentPostProcessor.applyTo(context.getEnvironment()));
    }

    protected final ApplicationContextRunner member(String memberSettings) throws IOException {
        return isolatedMember(application(memberYaml(memberSettings)));
    }

    protected static String memberYaml(String settings) {
        return "hazelcast:\n  toolkit:\n    member:\n" + settings.indent(6);
    }

    protected final void assertRejected(ApplicationContextRunner runner, String... diagnosticParts) {
        withoutHazelcastStartup(() -> runner.run(context -> {
            assertThat(context).hasFailed();
            List<String> messages = new ArrayList<>();
            for (Throwable cause = context.getStartupFailure(); cause != null; cause = cause.getCause()) {
                if (cause.getMessage() != null) {
                    messages.add(cause.getMessage().toLowerCase(Locale.ROOT));
                }
            }
            String[] parts = Stream.of(diagnosticParts).map(part -> part.toLowerCase(Locale.ROOT)).toArray(String[]::new);
            assertThat(messages).anySatisfy(message -> assertThat(message).contains(parts));
        }));
    }

    protected abstract void withoutHazelcastStartup(Runnable assertions);

    protected boolean retainsEmptyYamlShapes() {
        return false;
    }

    private Stream<DynamicTest> cases(Stream<InvalidCase> cases) {
        return cases.map(test -> dynamicTest(test.label(), () ->
                assertRejected(member(test.yaml()), MAPS + test.path())));
    }

    private ApplicationContextRunner profiledMember(String base, String override) throws IOException {
        return isolatedMember(application(memberYaml(base) + """
                ---
                spring:
                  config:
                    activate:
                      on-profile: map-override
                """ + memberYaml(override))).withPropertyValues("spring.profiles.active=map-override");
    }

    private static ApplicationContextRunner isolatedMember(ApplicationContextRunner runner) {
        String identity = "spring-member-maps-" + UUID.randomUUID();
        return runner.withPropertyValues(
                        "hazelcast.toolkit.instance.mode=MEMBER",
                        "hazelcast.toolkit.member.cluster-name=" + identity,
                        "hazelcast.toolkit.member.instance-name=" + identity,
                        "hazelcast.toolkit.member.network.port=0",
                        "hazelcast.toolkit.member.network.port-auto-increment=false",
                        "hazelcast.toolkit.member.network.join.auto-detection-enabled=false",
                        "hazelcast.toolkit.member.network.join.multicast-enabled=false")
                .withBean("loopbackMember", HazelcastMemberConfigCustomizer.class,
                        () -> config -> config.getNetworkConfig().getInterfaces().setEnabled(true).addInterface("127.0.0.1"));
    }

    private static String firstEntry(String fields) {
        return "maps:\n  - " + fields.replace("\n", "\n  ");
    }

    private static InvalidCase field(String label, String settings, String field) {
        return invalid(label, firstEntry("name: orders\n  " + settings), "[0]." + field);
    }

    private static InvalidCase invalid(String label, String yaml, String path) {
        return new InvalidCase(label, yaml, path);
    }

    private static HazelcastInstance externalInstance() {
        return (HazelcastInstance) Proxy.newProxyInstance(HazelcastInstance.class.getClassLoader(),
                new Class<?>[]{HazelcastInstance.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getName", "toString" -> "external-test-member";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    private static void assertEviction(MapConfig map, int size, EvictionPolicy policy) {
        assertThat(map.getEvictionConfig().getSize()).isEqualTo(size);
        assertThat(map.getEvictionConfig().getEvictionPolicy()).isEqualTo(policy);
        assertThat(map.getEvictionConfig().getMaxSizePolicy()).isEqualTo(MaxSizePolicy.PER_NODE);
    }

    private record InvalidCase(String label, String yaml, String path) {}

    private record FirstCustomizer(Consumer<Config> action) implements HazelcastMemberConfigCustomizer, PriorityOrdered {

        @Override
        public int getOrder() {
            return HIGHEST_PRECEDENCE;
        }

        @Override
        public void customize(Config config) {
            action.accept(config);
        }
    }

    private record LastCustomizer(Consumer<Config> action) implements HazelcastMemberConfigCustomizer, Ordered {

        @Override
        public int getOrder() {
            return LOWEST_PRECEDENCE;
        }

        @Override
        public void customize(Config config) {
            action.accept(config);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(excludeName = {
            "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "org.springframework.boot.autoconfigure.hazelcast.HazelcastAutoConfiguration",
            "org.springframework.boot.hazelcast.autoconfigure.HazelcastAutoConfiguration"
    })
    static class Application {}
}
