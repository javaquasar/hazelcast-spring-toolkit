package sample.catalog;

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
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.CacheManager;
import org.springframework.cache.jcache.JCacheCacheManager;

import javax.cache.Cache;
import javax.cache.configuration.Configuration;
import javax.cache.configuration.MutableConfiguration;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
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
import static sample.catalog.TenantCatalog.SUMMARIES;
import static sample.catalog.TenantCatalog.TITLES;

/** Shared executable proof for the local and staged Spring Cache examples. */
public final class TenantCatalogScenario {
    private static final Book TARGET = new Book("acme", "42", "Original");
    private static final List<Book> NEIGHBORS = List.of(
            new Book("beta", "42", "Other tenant"),
            new Book("acme", "43", "Other ID"),
            new Book("a:b", "c", "Colon in tenant"),
            new Book("a", "b:c", "Colon in ID"),
            new Book("\uD83D\uDE80", "\u00E9", "Unicode book"));
    private static final String LEGACY = "Legacy title";
    private static final String WRONG_KEY = "tenant-catalog-wrong-key";

    private TenantCatalogScenario() {
    }

    public static void run(boolean jcache) throws Exception {
        String cluster = "tenant-catalog-" + UUID.randomUUID();
        String memberName = cluster + "-member";
        try {
            toolkitRunner().withPropertyValues(
                            "hazelcast.toolkit.instance.mode=member",
                            "hazelcast.toolkit.member.cluster-name=" + cluster,
                            "hazelcast.toolkit.member.instance-name=" + memberName,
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
                        withClient(member, jcache);
                    });
            assertNull(Hazelcast.getHazelcastInstanceByName(memberName), "member leaked from context");
        } finally {
            var leaked = Hazelcast.getHazelcastInstanceByName(memberName);
            if (leaked != null) leaked.shutdown();
        }
    }

    private static void withClient(HazelcastInstance member, boolean jcache) {
        String clientName = member.getName() + "-client";
        String mode = jcache ? "jcache" : "native";
        var serverMember = member.getCluster().getLocalMember();
        try {
            toolkitRunner().withUserConfiguration(TenantCatalogConfiguration.class)
                    .withConfiguration(AutoConfigurations.of(starterClass("HazelcastJCacheAutoConfiguration"),
                            starterClass("HazelcastNativeSpringCacheAutoConfiguration")))
                    .withPropertyValues(
                            "hazelcast.toolkit.instance.mode=client",
                            "hazelcast.toolkit.spring-cache.mode=" + mode,
                            "hazelcast.toolkit.near-cache.enabled=false",
                            "hazelcast.toolkit.client.retry.cluster-connect-timeout-millis=10000",
                            "hazelcast.client.cluster-name=" + member.getConfig().getClusterName(),
                            "hazelcast.client.instance-name=" + clientName,
                            "hazelcast.client.network.cluster-members[0]=127.0.0.1:" + serverMember.getAddress().getPort())
                    .withBean(HazelcastClientConfigCustomizer.class, () -> config -> {
                        config.getNetworkConfig().getAutoDetectionConfig().setEnabled(false);
                        config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
                    })
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        var client = context.getBean(HazelcastInstance.class);
                        assertInstanceOf(Client.class, client.getLocalEndpoint());
                        assertNotSame(member, client);
                        assertEquals(clientName, client.getName());
                        assertEquals(List.of(serverMember.getUuid()),
                                client.getCluster().getMembers().stream().map(Member::getUuid).toList());
                        assertTrue(AopUtils.isCglibProxy(context.getBean(TenantCatalog.class)));
                        assertFalse(AopUtils.isAopProxy(context.getBean(TenantCatalogRequests.class)));
                        checkBackend(member, client, context, jcache);
                    });
            assertNull(HazelcastClient.getHazelcastClientByName(clientName), "client leaked from context");
            assertTrue(member.getLifecycleService().isRunning(), "client context shut down the member");
            System.out.printf("catalog route=%s tenant=%s id=%s neighborTenant=beta: cold miss -> %s -> Revised -> miss; "
                            + "expected and verified: neighbors warm, legacy unchanged, wrong keys isolated or rejected%n",
                    mode, TARGET.tenant(), TARGET.id(), TARGET.title());
        } finally {
            var leaked = HazelcastClient.getHazelcastClientByName(clientName);
            if (leaked != null) leaked.shutdown();
        }
    }

    private static void checkBackend(HazelcastInstance member, HazelcastInstance client,
                                     AssertableApplicationContext context, boolean jcache) {
        var raw = context.getBean(javax.cache.CacheManager.class);
        assertRawBinding(client, raw);
        var manager = context.getBean(CacheManager.class);
        try (var memberRaw = HazelcastJCacheManagerFactory.create(member, Mode.MEMBER)) {
            assertRawBinding(member, memberRaw);
            assertNotSame(raw, memberRaw);
            var store = context.getBean(BookStore.class);
            var requests = context.getBean(TenantCatalogRequests.class);
            if (jcache) {
                assertSame(raw, assertInstanceOf(JCacheCacheManager.class, manager).getCacheManager());
                createCache(raw, TITLES);
                createCache(raw, SUMMARIES);
                var legacy = createCache(raw, BookCatalog.TITLES);
                legacy.put(TARGET.id(), LEGACY);
                legacy.put(TARGET.key(), LEGACY);
                var titles = typedCache(memberRaw, TITLES);
                var summaries = typedCache(memberRaw, SUMMARIES);
                var legacyTitles = typedCache(memberRaw, BookCatalog.TITLES);
                lifecycle(store, requests, (name, key) -> (TITLES.equals(name) ? titles : summaries).get(key),
                        legacyTitles::get);
                for (String name : List.of(TITLES, SUMMARIES, BookCatalog.TITLES)) {
                    assertFalse(hasMap(member, name), "unexpected native map: " + name);
                }
                wrongJCacheKey(raw, memberRaw);
            } else {
                assertSame(client, assertInstanceOf(HazelcastCacheManager.class, manager).getHazelcastInstance());
                assertFalse(hasMap(member, TITLES));
                assertFalse(hasMap(member, SUMMARIES));
                var legacy = member.<String, String>getMap(BookCatalog.TITLES);
                legacy.put(TARGET.id(), LEGACY);
                legacy.put(TARGET.key(), LEGACY);
                lifecycle(store, requests, (name, key) -> {
                    assertTrue(hasMap(member, name), () -> "expected member map " + name);
                    return member.<String, String>getMap(name).get(key);
                }, legacy::get);
                for (String name : List.of(TITLES, SUMMARIES, BookCatalog.TITLES)) {
                    assertNull(memberRaw.getCache(name), "unexpected JCache: " + name);
                }
                wrongNativeKey(client, member);
            }
        }
    }

    private static void lifecycle(BookStore store, TenantCatalogRequests requests,
                                  BiFunction<String, String, String> entry,
                                  Function<String, String> legacy) {
        assertLegacy(legacy);
        assertThrows(IllegalArgumentException.class, () -> requests.title(" ", TARGET.id()));
        assertThrows(IllegalArgumentException.class, () -> requests.summary(TARGET.tenant(), " "));
        assertThrows(IllegalArgumentException.class, () -> requests.rename(" ", TARGET.id(), "Invalid"));
        assertThrows(IllegalArgumentException.class, () -> requests.delete(TARGET.tenant(), " "));
        counts(store, 0, 0, 0, 0);

        assertReads(requests, TARGET, null);
        assertEntries(entry, TARGET, null, null);
        counts(store, 1, 1, 0, 0);
        store.seed(TARGET.key(), TARGET.title());
        assertReads(requests, TARGET, TARGET.title());
        assertEntries(entry, TARGET, TARGET.title(), summary(TARGET.title()));
        counts(store, 2, 2, 0, 0);
        assertReads(requests, TARGET, TARGET.title());
        counts(store, 2, 2, 0, 0);

        int loads = 2;
        for (var neighbor : NEIGHBORS) {
            store.seed(neighbor.key(), neighbor.title());
            assertReads(requests, neighbor, neighbor.title());
            assertEntries(entry, neighbor, neighbor.title(), summary(neighbor.title()));
            loads++;
            counts(store, loads, loads, 0, 0);
        }

        String revised = "Revised";
        assertEquals(revised, requests.rename(TARGET.tenant(), TARGET.id(), revised));
        assertEquals(revised, store.current(TARGET.key()));
        assertEntries(entry, TARGET, revised, null);
        assertNeighbors(store, requests, entry);
        counts(store, loads, loads, 1, 0);
        assertReads(requests, TARGET, revised);
        assertReads(requests, TARGET, revised);
        assertEntries(entry, TARGET, revised, summary(revised));
        counts(store, loads, loads + 1, 1, 0);

        store.failNextDelete();
        var failure = assertThrows(IllegalStateException.class, () -> requests.delete(TARGET.tenant(), TARGET.id()));
        assertEquals("Delete failed before mutation", failure.getMessage());
        assertEquals(revised, store.current(TARGET.key()));
        assertEntries(entry, TARGET, revised, summary(revised));
        assertReads(requests, TARGET, revised);
        assertNeighbors(store, requests, entry);
        counts(store, loads, loads + 1, 1, 1);

        requests.delete(TARGET.tenant(), TARGET.id());
        assertNull(store.current(TARGET.key()));
        assertEntries(entry, TARGET, null, null);
        assertNeighbors(store, requests, entry);
        counts(store, loads, loads + 1, 1, 2);
        assertReads(requests, TARGET, null);
        assertEntries(entry, TARGET, null, null);
        counts(store, loads + 1, loads + 2, 1, 2);
        assertLegacy(legacy);
    }

    private static void assertLegacy(Function<String, String> legacy) {
        assertEquals(LEGACY, legacy.apply(TARGET.id()), "legacy scalar entry");
        assertEquals(LEGACY, legacy.apply(TARGET.key()), "legacy entry matching the v2 key");
    }

    private static void assertNeighbors(BookStore store, TenantCatalogRequests requests,
                                        BiFunction<String, String, String> entry) {
        for (var book : NEIGHBORS) {
            assertEquals(book.title(), store.current(book.key()), book::key);
            assertEntries(entry, book, book.title(), summary(book.title()));
            assertReads(requests, book, book.title());
        }
    }

    private static void assertReads(TenantCatalogRequests requests, Book book, String title) {
        assertEquals(title, requests.title(book.tenant(), book.id()), book::key);
        assertEquals(summary(title), requests.summary(book.tenant(), book.id()), book::key);
    }

    private static void assertEntries(BiFunction<String, String, String> entry, Book book, String title, String summary) {
        assertEquals(title, entry.apply(TITLES, book.key()), () -> "physical title for " + book.key());
        assertEquals(summary, entry.apply(SUMMARIES, book.key()), () -> "physical summary for " + book.key());
    }

    private static String summary(String title) {
        return title == null ? null : "Summary: " + title;
    }

    private static void counts(BookStore store, int titles, int summaries, int renames, int deletes) {
        assertEquals(titles, store.titleLoads(), "title loads");
        assertEquals(summaries, store.summaryLoads(), "summary loads");
        assertEquals(renames, store.renames(), "rename calls");
        assertEquals(deletes, store.deletes(), "delete calls");
    }

    private static void wrongNativeKey(HazelcastInstance client, HazelcastInstance member) {
        var map = client.<Object, String>getMap(WRONG_KEY);
        map.put("42", "String key");
        assertNull(map.get(42));
        map.put(42, "Integer key");
        var physical = member.<Object, String>getMap(WRONG_KEY);
        assertEquals("String key", physical.get("42"));
        assertEquals("Integer key", physical.get(42));
        assertEquals(2, physical.size());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void wrongJCacheKey(javax.cache.CacheManager raw, javax.cache.CacheManager memberRaw) {
        var cache = createCache(raw, WRONG_KEY);
        cache.put("42", "String key");
        Cache erased = cache;
        assertThrows(ClassCastException.class, () -> erased.put(42, "Wrong key"));
        assertEquals("String key", typedCache(memberRaw, WRONG_KEY).get("42"));
    }

    private static Cache<String, String> createCache(javax.cache.CacheManager raw, String name) {
        return raw.createCache(name, new MutableConfiguration<String, String>().setTypes(String.class, String.class));
    }

    private static Cache<String, String> typedCache(javax.cache.CacheManager raw, String name) {
        var cache = raw.getCache(name, String.class, String.class);
        assertNotNull(cache, () -> "expected member JCache " + name);
        var config = cache.getConfiguration(Configuration.class);
        assertEquals(String.class, config.getKeyType());
        assertEquals(String.class, config.getValueType());
        return cache;
    }

    private static boolean hasMap(HazelcastInstance member, String name) {
        return member.getDistributedObjects().stream()
                .anyMatch(object -> object instanceof IMap<?, ?> && name.equals(object.getName()));
    }

    private static void assertRawBinding(HazelcastInstance instance, javax.cache.CacheManager raw) {
        assertSame(instance, assertInstanceOf(com.hazelcast.cache.HazelcastCacheManager.class, raw)
                .getHazelcastInstance());
    }

    private static ApplicationContextRunner toolkitRunner() {
        return new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(
                ConfigurationPropertiesAutoConfiguration.class, starterClass("HazelcastToolkitAutoConfiguration")));
    }

    private static Class<?> starterClass(String name) {
        String boot = System.getProperty("origin.boot", "3");
        assertTrue(List.of("2", "3", "4").contains(boot), "expected Boot 2, 3 or 4 origin");
        try {
            return Class.forName("io.github.javaquasar.hazelcast.toolkit.springboot" + boot + ".config." + name);
        } catch (ClassNotFoundException failure) {
            throw new AssertionError("Missing Boot " + boot + " starter configuration: " + name, failure);
        }
    }

    private record Book(String tenant, String id, String title) {
        String key() {
            return TenantKey.of(tenant, id);
        }
    }
}
