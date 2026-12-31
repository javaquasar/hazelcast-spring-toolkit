package direct;

import com.hazelcast.cache.impl.HazelcastServerCachingProvider;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HibernateL2MetricsBinder;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.Cacheable;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import org.hibernate.annotations.Cache;
import org.hibernate.annotations.CacheConcurrencyStrategy;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;

import java.util.Map;
import java.util.Set;

import static direct.Evidence.require;

public final class HibernateProbe {
    private static final String PREFIX = "hazelcast.toolkit.hibernate.";

    public static void main(String[] args) throws Exception {
        Evidence.origins(HibernateL2MetricsBinder.class, args, true, true);
        String hits;
        var member = NearCacheSupport.member("direct-hibernate-" + args[0]);
        try (var provider = new HazelcastServerCachingProvider(member);
             var cacheManager = provider.getCacheManager()) {
            var services = new StandardServiceRegistryBuilder().applySettings(Map.of(
                    "hibernate.connection.driver_class", "org.h2.Driver",
                    "hibernate.connection.url", "jdbc:h2:mem:direct_binder",
                    "hibernate.hbm2ddl.auto", "create-drop",
                    "hibernate.generate_statistics", "true",
                    "hibernate.cache.use_second_level_cache", "true",
                    "hibernate.cache.region.factory_class", "jcache",
                    "hibernate.javax.cache.cache_manager", cacheManager)).build();
            var registry = new SimpleMeterRegistry();
            try (AutoCloseable closeRegistry = registry::close;
                 var factory = new MetadataSources(services).addAnnotatedClass(Book.class).buildMetadata().buildSessionFactory()) {
                var statistics = factory.getStatistics();
                require(statistics.isStatisticsEnabled(), "Hibernate statistics disabled");
                var properties = new HzToolkitProperties();
                new HibernateL2MetricsBinder(factory, properties).bindTo(registry);
                var tags = Tags.of("regionFactory", "JCACHE");
                require(registry.getMeters().size() == 7, "Unexpected Hibernate meter inventory");
                Evidence.meters(registry, PREFIX, tags, Set.of("statistics.enabled"), Set.of(
                        "l2.hit.count", "l2.miss.count", "l2.put.count", "query.cache.hit.count",
                        "query.cache.miss.count", "query.cache.put.count"));
                require(registry.get(PREFIX + "statistics.enabled").tags(tags).gauge().value() == 1,
                        "Statistics gauge did not match the provider");

                factory.inTransaction(session -> session.persist(new Book(1L, "Standalone")));
                factory.getCache().evictEntityData(Book.class, 1L);
                factory.inTransaction(session -> require("Standalone".equals(session.find(Book.class, 1L).title), "Cache seed failed"));
                hits = Evidence.hits(registry.get(PREFIX + "l2.hit.count").tags(tags).functionCounter(),
                        statistics::getSecondLevelCacheHitCount, () -> factory.inTransaction(session ->
                                require("Standalone".equals(session.find(Book.class, 1L).title), "Unexpected cached book")));
            } finally {
                StandardServiceRegistryBuilder.destroy(services);
            }
        } finally {
            member.shutdown();
        }
        System.out.println("DIRECT_BINDER_OK " + args[0] + " HibernateProbe " + hits);
    }

    @Entity(name = "DirectBinderBook")
    @Cacheable
    @Cache(usage = CacheConcurrencyStrategy.READ_WRITE, region = "direct-books")
    public static class Book {
        @Id
        private Long id;
        private String title;

        protected Book() { }

        Book(Long id, String title) {
            this.id = id;
            this.title = title;
        }
    }
}
