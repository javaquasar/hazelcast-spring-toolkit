package io.github.javaquasar.hazelcast.toolkit.consumer;

import com.hazelcast.client.Client;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.cluster.Member;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.spring.cache.HazelcastCacheManager;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import io.github.javaquasar.hazelcast.toolkit.spring.cache.HazelcastJCacheManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.cache.jcache.JCacheCacheManager;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import sample.catalog.BookStore;
import sample.catalog.CatalogCommands;
import sample.catalog.CatalogConfiguration;
import sample.catalog.CatalogRoutes;
import sample.catalog.DefaultLookup;
import sample.catalog.RoutingConfiguration;
import sample.catalog.SelfCallingCatalog;

import javax.cache.configuration.MutableConfiguration;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static sample.catalog.BookCatalog.SUMMARIES;
import static sample.catalog.BookCatalog.TITLES;

@Timeout(60)
class SpringCacheAnnotationCompatibilityTest {
    private static final String A = "book-a";
    private static final String B = "book-b";
    private static final String ORIGINAL = "Original";
    private static final String NEIGHBOR = "Neighbor";

    @Test
    void nativeBookLifecycle() {
        assertNoAdviceWithoutEnableCaching();
        withMember(member -> withClient(member, catalogRunner()
                .withPropertyValues("hazelcast.toolkit.spring-cache.mode=native"), context -> {
            var client = context.getBean(HazelcastInstance.class);
            var adapter = assertInstanceOf(HazelcastCacheManager.class, context.getBean(CacheManager.class));
            assertSame(client, adapter.getHazelcastInstance());
            assertRawBinding(client, context.getBean(javax.cache.CacheManager.class));

            try (var memberRaw = HazelcastJCacheManagerFactory.create(member, Mode.MEMBER)) {
                var store = context.getBean(BookStore.class);
                var catalog = proxiedCatalog(context);
                assertNoMaps(member);
                store.seed(B, NEIGHBOR);
                assertEquals(NEIGHBOR, catalog.title(B));
                assertTrue(hasMap(member, TITLES), "first annotated read must create the titles map");
                assertFalse(hasMap(member, SUMMARIES), "titles lookup must not create the summaries map");
                assertLifecycle(context, catalog, (name, id) -> {
                    // Do not let the diagnostic read create a map the advice failed to create.
                    assertTrue(hasMap(member, name), () -> "Expected member map " + name);
                    return member.<String, String>getMap(name).get(id);
                }, () -> assertNoJCaches(memberRaw));
            }
        }));
    }

    @Test
    void jcacheBookLifecycle() {
        withMember(member -> withClient(member, catalogRunner(), context -> {
            var client = context.getBean(HazelcastInstance.class);
            var raw = context.getBean(javax.cache.CacheManager.class);
            var adapter = assertInstanceOf(JCacheCacheManager.class, context.getBean(CacheManager.class));
            assertSame(raw, adapter.getCacheManager());
            assertRawBinding(client, raw);

            try (var memberRaw = HazelcastJCacheManagerFactory.create(member, Mode.MEMBER)) {
                assertNotSame(raw, memberRaw);
                assertRawBinding(member, memberRaw);
                var store = context.getBean(BookStore.class);
                var catalog = proxiedCatalog(context);
                store.seed(B, NEIGHBOR);
                assertNoJCaches(memberRaw);
                var missingTitle = assertThrows(IllegalArgumentException.class, () -> catalog.title(B));
                assertTrue(missingTitle.getMessage().contains(TITLES), missingTitle::getMessage);
                assertCounts(store, 0, 0, 0, 0);
                assertNoJCaches(memberRaw);

                createCache(raw, TITLES);
                assertEquals(NEIGHBOR, catalog.title(B));
                var titles = memberCache(memberRaw, TITLES);
                assertEquals(NEIGHBOR, titles.get(B));
                assertNull(memberRaw.getCache(SUMMARIES));
                var commands = context.getBean(CatalogCommands.class);
                var missingSummary = assertThrows(IllegalArgumentException.class, () -> commands.delete(B));
                assertTrue(missingSummary.getMessage().contains(SUMMARIES), missingSummary::getMessage);
                assertCounts(store, 1, 0, 0, 0);
                assertEquals(NEIGHBOR, store.current(B));
                assertEquals(NEIGHBOR, titles.get(B));
                assertNull(memberRaw.getCache(SUMMARIES));
                assertNoMaps(member);

                createCache(raw, SUMMARIES);
                var summaries = memberCache(memberRaw, SUMMARIES);
                assertLifecycle(context, catalog, (name, id) -> (TITLES.equals(name) ? titles : summaries).get(id),
                        () -> assertNoMaps(member));
            }
        }));
    }

    @Test
    void nativeManagerPrecedence() {
        withMember(member -> withClient(member, toolkitRunner(), context -> {
            var client = context.getBean(HazelcastInstance.class);
            var adapter = new HazelcastCacheManager(client);
            var titles = member.<String, String>getMap(TITLES);
            titles.put(A, "Catalog");
            titles.put(B, "Catalog neighbor");
            try (var memberRaw = HazelcastJCacheManagerFactory.create(member, Mode.MEMBER)) {
                assertManagerPrecedence(adapter, titles::get, () -> assertNoJCaches(memberRaw));
            }
        }));
    }

    @Test
    void jcacheManagerPrecedence() {
        withMember(member -> withClient(member, toolkitRunner(), context -> {
            var client = context.getBean(HazelcastInstance.class);
            try (var raw = HazelcastJCacheManagerFactory.create(client, Mode.CLIENT);
                 var memberRaw = HazelcastJCacheManagerFactory.create(member, Mode.MEMBER)) {
                assertRawBinding(client, raw);
                assertRawBinding(member, memberRaw);
                createCache(raw, TITLES);
                var titles = memberCache(memberRaw, TITLES);
                titles.put(A, "Catalog");
                titles.put(B, "Catalog neighbor");
                var adapter = new JCacheCacheManager(raw);
                assertManagerPrecedence(adapter, titles::get, () -> assertNoMaps(member));
                assertSame(raw, adapter.getCacheManager());
            }
        }));
    }

    private static void assertNoAdviceWithoutEnableCaching() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(BookStore.class);
            context.registerBean(SelfCallingCatalog.class,
                    () -> new SelfCallingCatalog(context.getBean(BookStore.class)));
            context.refresh();
            var store = context.getBean(BookStore.class);
            var catalog = context.getBean(SelfCallingCatalog.class);
            assertFalse(AopUtils.isAopProxy(catalog));
            store.seed(A, ORIGINAL);
            assertEquals(ORIGINAL, catalog.title(A));
            assertEquals(ORIGINAL, catalog.title(A));
            assertCounts(store, 2, 0, 0, 0);
        }
    }

    private static SelfCallingCatalog proxiedCatalog(AssertableApplicationContext context) {
        var catalog = context.getBean(SelfCallingCatalog.class);
        assertTrue(AopUtils.isAopProxy(catalog));
        assertTrue(AopUtils.isCglibProxy(catalog));
        return catalog;
    }

    private static void assertLifecycle(AssertableApplicationContext context, SelfCallingCatalog catalog,
                                        BiFunction<String, String, String> physicalEntry, Runnable checkOtherBackend) {
        var store = context.getBean(BookStore.class);
        var commands = context.getBean(CatalogCommands.class);
        assertFalse(AopUtils.isAopProxy(commands));

        assertEquals(NEIGHBOR, catalog.title(B));
        assertCounts(store, 1, 0, 0, 0);
        assertNull(catalog.title(A));
        assertNull(catalog.summary(A));
        assertNull(physicalEntry.apply(TITLES, A));
        assertNull(physicalEntry.apply(SUMMARIES, A));
        assertCounts(store, 2, 1, 0, 0);

        store.seed(A, ORIGINAL);
        assertBookReads(catalog, A, ORIGINAL);
        assertBookReads(catalog, A, ORIGINAL);
        assertBookReads(catalog, B, NEIGHBOR);
        assertBookReads(catalog, B, NEIGHBOR);
        assertCounts(store, 3, 3, 0, 0);
        assertCatalogEntries(physicalEntry, ORIGINAL, summary(ORIGINAL));
        checkOtherBackend.run();

        catalog.renameInternally(A, "Internal");
        assertEquals("Internal", store.current(A));
        assertBookReads(catalog, A, ORIGINAL);
        assertCounts(store, 3, 3, 1, 0);
        assertCatalogEntries(physicalEntry, ORIGINAL, summary(ORIGINAL));

        String renamed = "Revised";
        assertEquals(renamed, commands.rename(A, renamed));
        assertEquals(renamed, store.current(A));
        assertCatalogEntries(physicalEntry, renamed, null);
        assertCounts(store, 3, 3, 2, 0);
        assertBookReads(catalog, A, renamed);
        assertBookReads(catalog, A, renamed);
        assertCounts(store, 3, 4, 2, 0);
        assertCatalogEntries(physicalEntry, renamed, summary(renamed));

        store.failNextDelete();
        assertThrows(IllegalStateException.class, () -> commands.delete(A));
        assertEquals(renamed, store.current(A));
        assertCatalogEntries(physicalEntry, renamed, summary(renamed));
        assertBookReads(catalog, A, renamed);
        assertCounts(store, 3, 4, 2, 1);

        commands.delete(A);
        assertNull(store.current(A));
        assertEquals(NEIGHBOR, store.current(B));
        assertCatalogEntries(physicalEntry, null, null);
        assertCounts(store, 3, 4, 2, 2);
        assertNull(catalog.title(A));
        assertNull(catalog.summary(A));
        assertBookReads(catalog, B, NEIGHBOR);
        assertCounts(store, 4, 5, 2, 2);
        assertCatalogEntries(physicalEntry, null, null);
        checkOtherBackend.run();
    }

    private static void assertBookReads(SelfCallingCatalog catalog, String id, String title) {
        assertEquals(title, catalog.title(id), () -> "title for " + id);
        assertEquals(summary(title), catalog.summary(id), () -> "summary for " + id);
    }

    private static void assertCatalogEntries(BiFunction<String, String, String> entry, String title, String summary) {
        assertEquals(title, entry.apply(TITLES, A), "physical title for book A");
        assertEquals(summary, entry.apply(SUMMARIES, A), "physical summary for book A");
        assertEquals(NEIGHBOR, entry.apply(TITLES, B), "physical title for book B");
        assertEquals(summary(NEIGHBOR), entry.apply(SUMMARIES, B), "physical summary for book B");
    }

    private static String summary(String title) {
        return "Summary: " + title;
    }

    private static void assertCounts(BookStore store, int titles, int summaries, int renames, int deletes) {
        assertEquals(titles, store.titleLoads(), "title loads");
        assertEquals(summaries, store.summaryLoads(), "summary loads");
        assertEquals(renames, store.renames(), "rename calls");
        assertEquals(deletes, store.deletes(), "delete calls");
    }

    private static void assertManagerPrecedence(CacheManager adapter, Function<String, String> catalogEntry,
                                                Runnable checkOtherBackend) {
        var local = new ConcurrentMapCacheManager(TITLES);
        var localTitles = local.getCache(TITLES);
        assertNotNull(localTitles);
        localTitles.put(A, "Local");
        localTitles.put(B, "Local neighbor");
        new ApplicationContextRunner().withUserConfiguration(RoutingConfiguration.class)
                .withBean("local", CacheManager.class, () -> local, definition -> definition.setPrimary(true))
                .withBean("catalog", CacheManager.class, () -> adapter)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertSame(local, context.getBean(CacheManager.class));
                    assertSame(adapter, context.getBean("catalog", CacheManager.class));
                    var unqualified = context.getBean(DefaultLookup.class);
                    var named = context.getBean(CatalogRoutes.class);
                    assertTrue(AopUtils.isCglibProxy(unqualified));
                    assertTrue(AopUtils.isCglibProxy(named));
                    assertRoutingEntries(localTitles, catalogEntry, "Local", "Catalog");

                    assertEquals("Local", unqualified.read(A, "Must not load"));
                    assertRoutingEntries(localTitles, catalogEntry, "Local", "Catalog");
                    assertEquals("Catalog", named.read(A, "Must not load"));
                    assertRoutingEntries(localTitles, catalogEntry, "Local", "Catalog");

                    named.evictLocal(A);
                    assertRoutingEntries(localTitles, catalogEntry, null, "Catalog");
                    assertEquals("Local reloaded", unqualified.read(A, "Local reloaded"));
                    assertRoutingEntries(localTitles, catalogEntry, "Local reloaded", "Catalog");
                    named.evict(A);
                    assertRoutingEntries(localTitles, catalogEntry, "Local reloaded", null);
                    assertEquals("Catalog reloaded", named.read(A, "Catalog reloaded"));
                    assertRoutingEntries(localTitles, catalogEntry, "Local reloaded", "Catalog reloaded");
                    checkOtherBackend.run();
                });
    }

    private static void assertRoutingEntries(Cache local, Function<String, String> catalogEntry,
                                             String expectedLocal, String expectedCatalog) {
        assertEquals(expectedLocal, local.get(A, String.class), "local book A");
        assertEquals(expectedCatalog, catalogEntry.apply(A), "catalog book A");
        assertEquals("Local neighbor", local.get(B, String.class), "local book B");
        assertEquals("Catalog neighbor", catalogEntry.apply(B), "catalog book B");
    }

    private static boolean hasMap(HazelcastInstance member, String name) {
        return member.getDistributedObjects().stream()
                .anyMatch(object -> object instanceof IMap<?, ?> && name.equals(object.getName()));
    }

    private static void assertNoMaps(HazelcastInstance member) {
        assertFalse(hasMap(member, TITLES), "unexpected titles map");
        assertFalse(hasMap(member, SUMMARIES), "unexpected summaries map");
    }

    private static void assertNoJCaches(javax.cache.CacheManager raw) {
        assertNull(raw.getCache(TITLES), "unexpected titles JCache");
        assertNull(raw.getCache(SUMMARIES), "unexpected summaries JCache");
    }

    private static void createCache(javax.cache.CacheManager raw, String name) {
        raw.createCache(name, new MutableConfiguration<String, String>().setTypes(String.class, String.class));
    }

    private static javax.cache.Cache<String, String> memberCache(javax.cache.CacheManager raw, String name) {
        var cache = raw.getCache(name, String.class, String.class);
        assertNotNull(cache, () -> "Expected member JCache " + name);
        return cache;
    }

    private static void assertRawBinding(HazelcastInstance instance, javax.cache.CacheManager raw) {
        assertSame(instance, assertInstanceOf(com.hazelcast.cache.HazelcastCacheManager.class, raw)
                .getHazelcastInstance());
    }

    private static ApplicationContextRunner toolkitRunner() {
        return new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(
                ConfigurationPropertiesAutoConfiguration.class, starterClass("HazelcastToolkitAutoConfiguration")));
    }

    private static ApplicationContextRunner catalogRunner() {
        return toolkitRunner().withUserConfiguration(CatalogConfiguration.class)
                .withConfiguration(AutoConfigurations.of(starterClass("HazelcastJCacheAutoConfiguration"),
                        starterClass("HazelcastNativeSpringCacheAutoConfiguration")));
    }

    private static Class<?> starterClass(String name) {
        String boot = System.getProperty("origin.boot", "");
        assertTrue(List.of("2", "3", "4").contains(boot), "expected staged consumer origin.boot");
        try {
            return Class.forName("io.github.javaquasar.hazelcast.toolkit.springboot" + boot + ".config." + name);
        } catch (ClassNotFoundException e) {
            throw new AssertionError("Missing Boot " + boot + " starter configuration: " + name, e);
        }
    }

    private static void withMember(Consumer<HazelcastInstance> test) {
        String cluster = "consumer-cache-" + UUID.randomUUID();
        String name = cluster + "-member";
        try {
            toolkitRunner().withPropertyValues(
                            "hazelcast.toolkit.instance.mode=member",
                            "hazelcast.toolkit.member.cluster-name=" + cluster,
                            "hazelcast.toolkit.member.instance-name=" + name,
                            "hazelcast.toolkit.member.network.port=0",
                            "hazelcast.toolkit.member.network.port-auto-increment=false",
                            "hazelcast.toolkit.member.network.join.auto-detection-enabled=false",
                            "hazelcast.toolkit.member.network.join.multicast-enabled=false")
                    .withBean(HazelcastMemberConfigCustomizer.class, () -> config -> {
                        config.setProperty("hazelcast.socket.server.bind.any", "false");
                        config.setProperty("hazelcast.operation.call.timeout.millis", "10000");
                        config.getNetworkConfig().getInterfaces().setEnabled(true).addInterface("127.0.0.1");
                    })
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        var member = context.getBean(HazelcastInstance.class);
                        assertInstanceOf(Member.class, member.getLocalEndpoint());
                        assertEquals(cluster, member.getConfig().getClusterName());
                        assertEquals(1, member.getCluster().getMembers().size());
                        test.accept(member);
                    });
            assertNull(Hazelcast.getHazelcastInstanceByName(name), "member leaked from its context");
        } finally {
            var leaked = Hazelcast.getHazelcastInstanceByName(name);
            if (leaked != null) leaked.shutdown();
        }
    }

    private static void withClient(HazelcastInstance member, ApplicationContextRunner runner,
                                   Consumer<AssertableApplicationContext> test) {
        String name = member.getName() + "-client";
        var serverMember = member.getCluster().getLocalMember();
        int port = serverMember.getAddress().getPort();
        try {
            runner.withPropertyValues(
                            "hazelcast.toolkit.instance.mode=client",
                            "hazelcast.toolkit.near-cache.enabled=false",
                            "hazelcast.toolkit.client.retry.cluster-connect-timeout-millis=10000",
                            "hazelcast.client.cluster-name=" + member.getConfig().getClusterName(),
                            "hazelcast.client.instance-name=" + name,
                            "hazelcast.client.network.cluster-members[0]=127.0.0.1:" + port)
                    .withBean(HazelcastClientConfigCustomizer.class, () -> config -> {
                        config.getNetworkConfig().getAutoDetectionConfig().setEnabled(false);
                        config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
                    })
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        var client = context.getBean(HazelcastInstance.class);
                        assertInstanceOf(Client.class, client.getLocalEndpoint());
                        assertNotSame(member, client);
                        assertEquals(name, client.getName());
                        assertEquals(List.of(serverMember.getUuid()),
                                client.getCluster().getMembers().stream().map(Member::getUuid).toList());
                        test.accept(context);
                    });
            assertNull(HazelcastClient.getHazelcastClientByName(name), "client leaked from its context");
            assertTrue(member.getLifecycleService().isRunning(), "client context shut down the independent member");
        } finally {
            var leaked = HazelcastClient.getHazelcastClientByName(name);
            if (leaked != null) leaked.shutdown();
        }
    }
}
