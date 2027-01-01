package upgrade;

import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.listener.EntryAddedListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.example.boot4.Book;
import io.github.javaquasar.hazelcast.toolkit.example.boot4.ExampleSpringBoot4Application;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.cache.jcache.JCacheCacheManager;

import javax.cache.CacheManager;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static upgrade.ProbeSupport.assertCacheOwner;
import static upgrade.ProbeSupport.wins;

public final class Probe {
    private static final String LISTENER_MAP = "upgrade-listener";

    private Probe() {
    }

    public static Map<String, String> run() throws Exception {
        return run(null);
    }

    static Map<String, String> run(ProbeSupport.Direct direct) throws Exception {
        var app = ProbeSupport.application(ExampleSpringBoot4Application.class, WebApplicationType.NONE);
        HazelcastMemberConfigCustomizer socketIsolation = config -> {
            config.getNetworkConfig().getInterfaces().setEnabled(true).addInterface("127.0.0.1");
            if (direct != null) config.getNetworkConfig().setPortAutoIncrement(false);
            config.setProperty("hazelcast.socket.server.bind.any", "false");
            config.setProperty("hazelcast.shutdownhook.enabled", "false");
        };
        app.addInitializers(context -> context.getBeanFactory().registerSingleton("upgradeSocketIsolation", socketIsolation));
        try (var shutdown = new ProbeSupport.ShutdownChecks(); var context = app.run()) {
            shutdown.ownedInstance = context.getBean(HazelcastInstance.class);
            shutdown.cache = context.getBean(CacheManager.class);
            assertThat(shutdown.ownedInstance.getCluster().getLocalMember().getAddress().getHost())
                    .isEqualTo("127.0.0.1");
            var environment = context.getEnvironment();
            assertThat(environment.getActiveProfiles()).isEmpty();
            assertThat(wins(environment, ExampleSpringBoot4Application.class, "hazelcast.toolkit.health.require-data-member",
                    "true", "application.properties")).as("strict health comes from the packaged properties").isTrue();
            assertThat(wins(environment, ExampleSpringBoot4Application.class, "hazelcast.toolkit.instance.mode",
                    "member", "application.properties")).as("member mode comes from the packaged properties").isTrue();
            assertThat(context.getBean(HzToolkitProperties.class).getHealth().isRequireDataMember()).isTrue();
            var health = context.getBean("hazelcastToolkitHealthIndicator", HealthIndicator.class).health();
            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails()).containsEntry("mode", "member").containsEntry("dataMemberCount", 1);

            assertCacheOwner(shutdown.cache, shutdown.ownedInstance);
            assertThat(context.getBean(JCacheCacheManager.class).getCacheManager()).isSameAs(shutdown.cache);
            assertSecondLevelCache(context.getBean(EntityManagerFactory.class), shutdown.cache);
            if (direct != null) {
                var member = shutdown.ownedInstance;
                assertThat(member.getConfig().getClusterName())
                        .as("packaged member cluster name has a per-launch UUID")
                        .matches("example-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
                direct.exercise(member, member);
            }
        }
        assertListenerRemoval();
        return Map.of("profile", "none", "healthPolicy", "strict", "health", "UP", "jcacheOwner", "member",
                "hibernateL2", "hit", "listener", "delivered-then-removed", "shutdown", "verified");
    }

    private static void assertSecondLevelCache(EntityManagerFactory emf, CacheManager cache) {
        assertThat(emf.getProperties().get("hibernate.javax.cache.cache_manager")).isSameAs(cache);
        var statistics = emf.unwrap(SessionFactory.class).getStatistics();
        assertThat(statistics.isStatisticsEnabled()).isTrue();
        emf.runInTransaction(em -> em.persist(new Book(1L, "Upgrade book")));
        emf.getCache().evict(Book.class, 1L);
        emf.runInTransaction(em -> em.find(Book.class, 1L));
        assertThat(cache.getCache("example-books")).isNotNull();

        long hitsBefore = statistics.getSecondLevelCacheHitCount();
        String title = emf.callInTransaction(em -> em.find(Book.class, 1L).getTitle());
        assertThat(title).isEqualTo("Upgrade book");
        assertThat(statistics.getSecondLevelCacheHitCount()).isGreaterThan(hitsBefore);
    }

    private static void assertListenerRemoval() throws InterruptedException {
        var listener = new ProbeListener();
        var observed = new LinkedBlockingQueue<Added>();
        try (var fixture = new ProbeSupport.Fixture()) {
            var map = fixture.member.<String, String>getMap(LISTENER_MAP);
            EntryAddedListener<String, String> observer = event -> observed.add(Added.from(event));
            var observerId = map.addEntryListener(observer, true);
            var app = ProbeSupport.application(ExampleSpringBoot4Application.class, WebApplicationType.NONE);
            app.addInitializers(context -> {
                var beans = context.getBeanFactory();
                beans.registerSingleton("upgradeBorrowedMember", fixture.member);
                beans.registerSingleton("upgradeProbeListener", listener);
            });
            AutoCloseableObserver removeObserver = () -> {
                if (fixture.member.getLifecycleService().isRunning()) {
                    map.removeEntryListener(observerId);
                }
            };
            try (removeObserver) {
                HzListenersAutoRegistrar registrar;
                try (var shutdown = new ProbeSupport.ShutdownChecks(); var context = app.run()) {
                    shutdown.cache = context.getBean(CacheManager.class);
                    registrar = context.getBean(HzListenersAutoRegistrar.class);
                    assertThat(registrar.registrationCounts()).containsEntry("map", 1);
                    assertThat(context.getBean(HazelcastInstance.class)).isSameAs(fixture.member);
                    assertCacheOwner(shutdown.cache, fixture.member);
                    var before = new Added(UUID.randomUUID().toString(), "before-close");
                    map.put(before.key(), before.value());
                    assertThat(listener.events.poll(10, SECONDS)).isEqualTo(before);
                    assertThat(observed.poll(10, SECONDS)).isEqualTo(before);
                }

                assertThat(registrar.registrationCounts()).containsEntry("map", 0);
                assertThat(fixture.member.getLifecycleService().isRunning()).as("borrowed member survives context close").isTrue();
                var after = new Added(UUID.randomUUID().toString(), "after-close");
                map.put(after.key(), after.value());
                assertThat(map.get(after.key())).isEqualTo(after.value());
                assertThat(observed.poll(10, SECONDS)).isEqualTo(after);
                assertThat(listener.events.poll(1, SECONDS)).as("closed context receives no further events").isNull();
            }
        }
    }

    @FunctionalInterface
    private interface AutoCloseableObserver extends AutoCloseable {
        @Override
        void close();
    }

    private record Added(String key, String value) {
        static Added from(EntryEvent<String, String> event) {
            return new Added(event.getKey(), event.getValue());
        }
    }

    @HzIMapListener(map = LISTENER_MAP)
    static final class ProbeListener implements EntryAddedListener<String, String> {
        private final LinkedBlockingQueue<Added> events = new LinkedBlockingQueue<>();

        @Override
        public void entryAdded(EntryEvent<String, String> event) {
            events.add(Added.from(event));
        }
    }
}
