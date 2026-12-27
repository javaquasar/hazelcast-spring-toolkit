package io.github.javaquasar.hazelcast.toolkit.example.boot4;

import ch.qos.logback.classic.LoggerContext;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.spring.cache.HazelcastCacheManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.cache.jcache.JCacheCacheManager;
import org.springframework.context.ApplicationContext;

import javax.cache.CacheManager;
import javax.cache.configuration.MutableConfiguration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ExampleSpringBoot4SmokeTest {

    @Test
    void memberAndClientShareCachesOnBoot4() {
        assertThat(SpringBootVersion.getVersion()).startsWith("4.");
        String cluster = "--hazelcast.toolkit.cluster-name=example-" + UUID.randomUUID();
        try (var member = SpringApplication.run(ExampleSpringBoot4Application.class, cluster)) {
            assertThat(LoggerFactory.getILoggerFactory()).isExactlyInstanceOf(LoggerContext.class);
            assertHealthy(member, "member");
            var instance = member.getBean(HazelcastInstance.class);
            var jcache = member.getBean(CacheManager.class);
            var spring = member.getBean(JCacheCacheManager.class);
            assertThat(spring.getCacheManager()).isSameAs(jcache);
            assertSecondLevelCache(member.getBean(EntityManagerFactory.class), jcache);

            var titles = jcache.createCache("titles", new MutableConfiguration<Long, String>()
                    .setTypes(Long.class, String.class));
            titles.put(1L, "Dune");

            int port = instance.getCluster().getLocalMember().getAddress().getPort();
            try (var client = SpringApplication.run(ExampleSpringBoot4Application.class, cluster,
                    "--hazelcast.toolkit.instance.mode=client",
                    "--hazelcast.toolkit.network.seed-members[0]=127.0.0.1:" + port,
                    "--hazelcast.toolkit.spring-cache.mode=native")) {
                assertHealthy(client, "client");
                var remote = client.getBean(CacheManager.class).getCache("titles", Long.class, String.class);
                assertThat(remote.get(1L)).isEqualTo("Dune");

                var nativeCache = client.getBean(HazelcastCacheManager.class).getCache("authors");
                nativeCache.put(1L, "Frank Herbert");
                assertThat(instance.getMap("authors").get(1L)).isEqualTo("Frank Herbert");
            }
        }
    }

    private static void assertHealthy(ApplicationContext context, String mode) {
        var indicator = context.getBean("hazelcastToolkitHealthIndicator", HealthIndicator.class);
        var registry = context.getBean(HealthContributorRegistry.class);
        assertThat(registry.getContributor("hazelcastToolkit")).isSameAs(indicator);
        var health = indicator.health();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("mode", mode).containsEntry("dataMemberCount", 1);
    }

    private static void assertSecondLevelCache(EntityManagerFactory emf, CacheManager jcache) {
        var statistics = emf.unwrap(SessionFactory.class).getStatistics();
        assertThat(statistics.isStatisticsEnabled()).isTrue();
        assertThat(emf.getProperties().get("hibernate.javax.cache.cache_manager")).isSameAs(jcache);
        emf.runInTransaction(em -> em.persist(new Book(1L, "Dune")));
        emf.getCache().evict(Book.class, 1L);
        emf.runInTransaction(em -> em.find(Book.class, 1L));
        assertThat(jcache.getCache(Book.REGION)).isNotNull();

        long hits = statistics.getSecondLevelCacheHitCount();
        String title = emf.callInTransaction(em -> em.find(Book.class, 1L).getTitle());
        assertThat(title).isEqualTo("Dune");
        assertThat(statistics.getSecondLevelCacheHitCount()).isGreaterThan(hits);
    }
}
