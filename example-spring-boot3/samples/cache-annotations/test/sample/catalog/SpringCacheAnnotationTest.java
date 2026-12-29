package sample.catalog;

import com.hazelcast.cache.HazelcastCacheManager;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.cluster.Member;
import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastJCacheAutoConfiguration;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastNativeSpringCacheAutoConfiguration;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.cache.jcache.JCacheCacheManager;

import javax.cache.Cache;
import javax.cache.configuration.MutableConfiguration;
import java.util.UUID;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static sample.catalog.BookCatalog.SUMMARIES;
import static sample.catalog.BookCatalog.TITLES;

@Timeout(60)
class SpringCacheAnnotationTest {
    private static final String A = "book-a";
    private static final String B = "book-b";
    private static final String ORIGINAL_A = "Original A";
    private static final String ORIGINAL_B = "Original B";
    private static final String RENAMED_A = "Renamed A";
    private static final String RENAMED_B = "Renamed B";

    @Test
    void annotationsDoNothingWithoutCachingAdviceEvenWithAManager() {
        var store = new BookStore();
        store.seed(A, ORIGINAL_A);
        new ApplicationContextRunner()
                .withBean(SelfCallingCatalog.class, () -> new SelfCallingCatalog(store))
                .withBean(CacheManager.class, () -> new ConcurrentMapCacheManager(TITLES, SUMMARIES))
                .run(context -> {
                    var catalog = context.getBean(SelfCallingCatalog.class);
                    assertThat(AopUtils.isAopProxy(catalog)).isFalse();
                    assertBook(catalog, A, ORIGINAL_A);
                    assertBook(catalog, A, ORIGINAL_A);
                    assertThat(store.titleLoads()).isEqualTo(2);
                    assertThat(store.summaryLoads()).isEqualTo(2);
                    var manager = context.getBean(CacheManager.class);
                    assertThat(manager.getCache(TITLES).get(A)).isNull();
                    assertThat(manager.getCache(SUMMARIES).get(A)).isNull();
                });
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "jcache")
    void implicitAndExplicitJCacheUseTheStarterManager(String mode) {
        String[] properties = mode == null ? new String[0]
                : new String[]{"hazelcast.toolkit.spring-cache.mode=" + mode};
        withStarter((member, context) -> {
            var raw = assertStarterJCache(member, context);
            assertThat(raw.getCacheNames()).isEmpty();
            provision(raw, TITLES);
            provision(raw, SUMMARIES);
            var store = context.getBean(BookStore.class);
            var catalog = proxiedCatalog(context);

            assertThat(catalog.title(A)).isNull();
            assertThat(catalog.summary(A)).isNull();
            assertStoredBook(member, A, null, null);
            store.seed(A, ORIGINAL_A);
            assertBook(catalog, A, ORIGINAL_A);
            assertBook(catalog, A, ORIGINAL_A);
            assertThat(store.titleLoads()).isEqualTo(2);
            assertThat(store.summaryLoads()).isEqualTo(2);
            assertStoredBook(member, A, ORIGINAL_A, summary(ORIGINAL_A));
            assertThat(member.getDistributedObjects()).noneMatch(object -> object instanceof IMap<?, ?>
                    && (TITLES.equals(object.getName()) || SUMMARIES.equals(object.getName())));
        }, properties);
    }

    @Test
    void absentJCacheNamesRejectInvocationAndProvisioningAllowsRetry() {
        withStarter((member, context) -> {
            var raw = assertStarterJCache(member, context);
            var store = context.getBean(BookStore.class);
            var catalog = proxiedCatalog(context);
            var commands = context.getBean(CatalogCommands.class);
            store.seed(A, ORIGINAL_A);

            assertThat(raw.getCacheNames()).isEmpty();
            assertThatThrownBy(() -> catalog.title(A))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(TITLES);
            assertThat(store.titleLoads()).isZero();
            assertThat(raw.getCacheNames()).isEmpty();

            provision(raw, TITLES);
            assertThat(catalog.title(A)).isEqualTo(ORIGINAL_A);
            assertThat(store.titleLoads()).isEqualTo(1);
            assertThat(memberCache(member, TITLES).get(A)).isEqualTo(ORIGINAL_A);
            assertThatThrownBy(() -> commands.delete(A))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(SUMMARIES);
            assertThat(store.deletes()).isZero();
            assertThat(store.current(A)).isEqualTo(ORIGINAL_A);
            assertThat(memberCache(member, TITLES).get(A)).isEqualTo(ORIGINAL_A);
            assertThat(raw.getCacheNames()).containsExactly(TITLES);

            provision(raw, SUMMARIES);
            assertThat(catalog.summary(A)).isEqualTo(summary(ORIGINAL_A));
            assertStoredBook(member, A, ORIGINAL_A, summary(ORIGINAL_A));
            commands.delete(A);
            assertThat(store.deletes()).isEqualTo(1);
            assertThat(store.current(A)).isNull();
            assertStoredBook(member, A, null, null);
        });
    }

    @Test
    void provisionedNamesAllowDeleteButSourceFailureLeavesBothEntriesWarm() {
        withStarter((member, context) -> {
            var raw = assertStarterJCache(member, context);
            assertThat(raw.getCacheNames()).isEmpty();
            provision(raw, TITLES);
            provision(raw, SUMMARIES);
            var store = context.getBean(BookStore.class);
            store.seed(A, ORIGINAL_A);
            store.seed(B, ORIGINAL_B);
            var catalog = proxiedCatalog(context);
            var commands = context.getBean(CatalogCommands.class);
            assertBook(catalog, A, ORIGINAL_A);
            assertBook(catalog, B, ORIGINAL_B);
            assertStoredBook(member, A, ORIGINAL_A, summary(ORIGINAL_A));
            assertStoredBook(member, B, ORIGINAL_B, summary(ORIGINAL_B));

            store.failNextDelete();
            assertThatThrownBy(() -> commands.delete(A)).isInstanceOf(IllegalStateException.class);
            assertThat(store.deletes()).isEqualTo(1);
            assertThat(store.current(A)).isEqualTo(ORIGINAL_A);
            assertStoredBook(member, A, ORIGINAL_A, summary(ORIGINAL_A));
            assertStoredBook(member, B, ORIGINAL_B, summary(ORIGINAL_B));

            commands.delete(A);
            assertThat(store.deletes()).isEqualTo(2);
            assertThat(store.current(A)).isNull();
            assertStoredBook(member, A, null, null);
            assertStoredBook(member, B, ORIGINAL_B, summary(ORIGINAL_B));
            assertBook(catalog, B, ORIGINAL_B);
            assertThat(store.titleLoads()).isEqualTo(2);
            assertThat(store.summaryLoads()).isEqualTo(2);
        });
    }

    @Test
    void selfInvocationLeavesStaleEntriesButCollaboratorRenameCrossesProxy() {
        withStarter((member, context) -> {
            var raw = assertStarterJCache(member, context);
            provision(raw, TITLES);
            provision(raw, SUMMARIES);
            var store = context.getBean(BookStore.class);
            store.seed(A, ORIGINAL_A);
            store.seed(B, ORIGINAL_B);
            var catalog = proxiedCatalog(context);
            assertBook(catalog, A, ORIGINAL_A);
            assertStoredBook(member, A, ORIGINAL_A, summary(ORIGINAL_A));

            catalog.renameInternally(A, RENAMED_A);
            assertThat(store.current(A)).isEqualTo(RENAMED_A);
            assertThat(store.renames()).isEqualTo(1);
            assertBook(catalog, A, ORIGINAL_A);
            assertStoredBook(member, A, ORIGINAL_A, summary(ORIGINAL_A));
            assertThat(store.titleLoads()).isEqualTo(1);
            assertThat(store.summaryLoads()).isEqualTo(1);

            assertBook(catalog, B, ORIGINAL_B);
            assertStoredBook(member, B, ORIGINAL_B, summary(ORIGINAL_B));
            var commands = context.getBean(CatalogCommands.class);
            assertThat(commands.rename(B, RENAMED_B)).isEqualTo(RENAMED_B);
            assertThat(store.current(B)).isEqualTo(RENAMED_B);
            assertThat(store.renames()).isEqualTo(2);
            assertStoredBook(member, B, RENAMED_B, null);
            assertStoredBook(member, A, ORIGINAL_A, summary(ORIGINAL_A));
            assertBook(catalog, B, RENAMED_B);
            assertBook(catalog, B, RENAMED_B);
            assertThat(store.titleLoads()).isEqualTo(2);
            assertThat(store.summaryLoads()).isEqualTo(3);
            assertStoredBook(member, B, RENAMED_B, summary(RENAMED_B));
        });
    }

    @Test
    void routesByPrimaryClassDefaultAndMethodOverrideInSeparateFixture() {
        var member = startMember();
        try {
            new ApplicationContextRunner().withUserConfiguration(RoutingConfiguration.class)
                    .withBean("local", CacheManager.class, () -> new ConcurrentMapCacheManager(TITLES),
                            definition -> definition.setPrimary(true))
                    .withBean("catalog", CacheManager.class,
                            () -> new com.hazelcast.spring.cache.HazelcastCacheManager(member))
                    .run(context -> {
                        var lookup = context.getBean(DefaultLookup.class);
                        var routes = context.getBean(CatalogRoutes.class);
                        assertThat(AopUtils.isCglibProxy(lookup)).isTrue();
                        assertThat(AopUtils.isCglibProxy(routes)).isTrue();
                        var local = context.getBean("local", CacheManager.class).getCache(TITLES);
                        var distributed = member.<String, String>getMap(TITLES);
                        local.put(A, "local value");
                        distributed.put(A, "catalog value");

                        assertThat(lookup.read(A, "unexpected miss")).isEqualTo("local value");
                        assertThat(local.get(A, String.class)).isEqualTo("local value");
                        assertThat(distributed.get(A)).isEqualTo("catalog value");
                        assertThat(routes.read(A, "unexpected miss")).isEqualTo("catalog value");
                        assertThat(local.get(A, String.class)).isEqualTo("local value");
                        assertThat(distributed.get(A)).isEqualTo("catalog value");

                        routes.evictLocal(A);
                        assertThat(local.get(A)).isNull();
                        assertThat(distributed.get(A)).isEqualTo("catalog value");
                        local.put(A, "local sentinel");
                        routes.evict(A);
                        assertThat(local.get(A, String.class)).isEqualTo("local sentinel");
                        assertThat(distributed.get(A)).isNull();
                    });
        } finally {
            member.shutdown();
        }
    }

    private static void withStarter(BiConsumer<HazelcastInstance, AssertableApplicationContext> test,
                                    String... properties) {
        var member = startMember();
        try {
            int port = member.getCluster().getLocalMember().getAddress().getPort();
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class,
                            HazelcastToolkitAutoConfiguration.class, HazelcastJCacheAutoConfiguration.class,
                            HazelcastNativeSpringCacheAutoConfiguration.class))
                    .withUserConfiguration(CatalogConfiguration.class)
                    .withBean(HazelcastClientConfigCustomizer.class, () -> config -> {
                        config.getConnectionStrategyConfig().getConnectionRetryConfig()
                                .setClusterConnectTimeoutMillis(10_000);
                        config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
                    })
                    .withPropertyValues("hazelcast.client.cluster-name=" + member.getConfig().getClusterName(),
                            "hazelcast.client.network.cluster-members[0]=127.0.0.1:" + port,
                            "hazelcast.toolkit.near-cache.enabled=false")
                    .withPropertyValues(properties)
                    .run(context -> test.accept(member, context));
        } finally {
            member.shutdown();
        }
    }

    private static HazelcastInstance startMember() {
        var config = new Config().setClusterName("cache-annotations-" + UUID.randomUUID());
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        return Hazelcast.newHazelcastInstance(config);
    }

    private static javax.cache.CacheManager assertStarterJCache(HazelcastInstance member,
                                                               AssertableApplicationContext context) {
        assertThat(context).hasSingleBean(HazelcastInstance.class)
                .hasSingleBean(CacheManager.class).hasSingleBean(javax.cache.CacheManager.class);
        var client = context.getBean(HazelcastInstance.class);
        assertThat(HazelcastClient.getAllHazelcastClients()).contains(client);
        assertThat(client.getCluster().getMembers()).extracting(Member::getUuid)
                .containsExactly(member.getCluster().getLocalMember().getUuid());
        var raw = context.getBean(javax.cache.CacheManager.class);
        assertThat(raw).isInstanceOf(HazelcastCacheManager.class);
        assertThat(((HazelcastCacheManager) raw).getHazelcastInstance()).isSameAs(client);
        var spring = context.getBean(CacheManager.class);
        assertThat(spring).isInstanceOf(JCacheCacheManager.class);
        assertThat(((JCacheCacheManager) spring).getCacheManager()).isSameAs(raw);
        return raw;
    }

    private static SelfCallingCatalog proxiedCatalog(AssertableApplicationContext context) {
        var catalog = context.getBean(BookCatalog.class);
        assertThat(AopUtils.isAopProxy(catalog)).isTrue();
        assertThat(AopUtils.isCglibProxy(catalog)).isTrue();
        return (SelfCallingCatalog) catalog;
    }

    private static void provision(javax.cache.CacheManager raw, String name) {
        raw.createCache(name, new MutableConfiguration<String, String>().setTypes(String.class, String.class));
    }

    private static Cache<String, String> memberCache(HazelcastInstance member, String name) {
        var cache = member.getCacheManager().<String, String>getCache(name);
        assertThat(cache).as("member-side cache %s", name).isNotNull();
        return cache;
    }

    private static void assertStoredBook(HazelcastInstance member, String id, String title, String summary) {
        assertThat(memberCache(member, TITLES).get(id)).as("stored title for %s", id).isEqualTo(title);
        assertThat(memberCache(member, SUMMARIES).get(id)).as("stored summary for %s", id).isEqualTo(summary);
    }

    private static void assertBook(BookCatalog catalog, String id, String title) {
        assertThat(catalog.title(id)).isEqualTo(title);
        assertThat(catalog.summary(id)).isEqualTo(summary(title));
    }

    private static String summary(String title) {
        return "Summary: " + title;
    }
}
