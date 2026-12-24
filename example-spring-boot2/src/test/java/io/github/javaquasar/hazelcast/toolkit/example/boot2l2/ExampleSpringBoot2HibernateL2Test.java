package io.github.javaquasar.hazelcast.toolkit.example.boot2l2;

import com.hazelcast.cache.ICache;
import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.CacheConcurrencyStrategy;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.cache.Cache;
import javax.cache.CacheManager;
import javax.persistence.Entity;
import javax.persistence.EntityManagerFactory;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Table;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Isolated
@Timeout(90)
class ExampleSpringBoot2HibernateL2Test {

    private static final String REGION = "boot2-cached-book";

    @Test
    void freshSessionMissesWithSecondLevelCacheDisabled() {
        verifyFreshSessionRead(false);
    }

    @Test
    void freshSessionHitsHazelcastSecondLevelCache() {
        verifyFreshSessionRead(true);
    }

    private void verifyFreshSessionRead(boolean enabled) {
        String cluster = "boot2-l2-" + UUID.randomUUID();
        Config config = new Config().setClusterName(cluster);
        config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        JoinConfig join = config.getNetworkConfig().getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);

        HazelcastInstance member = Hazelcast.newHazelcastInstance(config);
        try {
            int port = member.getCluster().getLocalMember().getAddress().getPort();
            ApplicationContextRunner runner = new ApplicationContextRunner()
                    .withUserConfiguration(L2Application.class)
                    .withPropertyValues(
                            "spring.datasource.url=jdbc:h2:mem:" + cluster,
                            "spring.jpa.hibernate.ddl-auto=create-drop",
                            "hazelcast.toolkit.cluster-name=" + cluster,
                            "hazelcast.toolkit.network.seed-members[0]=127.0.0.1:" + port,
                            "hazelcast.toolkit.client.retry.cluster-connect-timeout-millis=10000",
                            "hazelcast.client.instance-name=client-" + cluster,
                            "hazelcast.toolkit.hibernate.l2.enabled=" + enabled,
                            "hazelcast.toolkit.hibernate.l2.extended-config=true",
                            "hazelcast.toolkit.hibernate.l2.use-statistics=true");
            if (!enabled) {
                // Keep the counter live even without the starter's L2 customizer.
                runner = runner.withPropertyValues(
                        "spring.jpa.properties.hibernate.generate_statistics=true",
                        "spring.jpa.properties.hibernate.cache.use_second_level_cache=false");
            }
            runner.run(context -> {
                assertThat(context).hasNotFailed();
                SessionFactory factory = context.getBean(EntityManagerFactory.class).unwrap(SessionFactory.class);
                Statistics statistics = factory.getStatistics();
                assertThat(statistics.isStatisticsEnabled()).isTrue();
                statistics.clear();

                CachedBook book = new CachedBook();
                book.title = "Alpha";
                try (Session session = factory.openSession()) {
                    session.beginTransaction();
                    session.persist(book);
                    session.getTransaction().commit();
                }
                assertThat(context.getBean(JdbcTemplate.class).queryForObject(
                        "select title from cached_books where id = ?", String.class, book.id)).isEqualTo("Alpha");

                readInNewSession(factory, book.id);
                long hits = statistics.getSecondLevelCacheHitCount();
                readInNewSession(factory, book.id);

                if (enabled) {
                    assertThat(statistics.getSecondLevelCacheHitCount()).isGreaterThan(hits);
                    assertThat(statistics.getSecondLevelCachePutCount()).isPositive();
                    Cache<Object, Object> region = context.getBean(CacheManager.class).getCache(REGION);
                    assertThat(region).isNotNull();
                    assertThat(region.unwrap(ICache.class).size()).isPositive();
                } else {
                    assertThat(statistics.getSecondLevelCacheHitCount()).isZero();
                    assertThat(statistics.getSecondLevelCachePutCount()).isZero();
                    assertThat(statistics.getEntityLoadCount()).isEqualTo(2);
                }
            });
        } finally {
            member.shutdown();
        }
    }

    private static void readInNewSession(SessionFactory factory, Long id) {
        try (Session session = factory.openSession()) {
            session.beginTransaction();
            assertThat(session.find(CachedBook.class, id).title).isEqualTo("Alpha");
            session.getTransaction().commit();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class L2Application {
    }

    @Entity
    @Table(name = "cached_books")
    @org.hibernate.annotations.Cache(usage = CacheConcurrencyStrategy.READ_WRITE, region = REGION)
    public static class CachedBook {
        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String title;
    }
}
