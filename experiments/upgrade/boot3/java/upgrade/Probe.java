package upgrade;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.RoutingMode;
import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.listener.EntryAddedListener;
import com.hazelcast.nio.serialization.genericrecord.GenericRecord;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.example.boot3.ExampleSpringBoot3Application;
import io.github.javaquasar.hazelcast.toolkit.example.boot3.model.ExampleBookCacheEntry;
import io.github.javaquasar.hazelcast.toolkit.example.boot3.service.ExampleBookService;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.cache.jcache.JCacheCacheManager;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.support.GenericWebApplicationContext;

import javax.cache.CacheManager;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static upgrade.ProbeSupport.assertCacheOwner;
import static upgrade.ProbeSupport.wins;

public final class Probe {
    private static final String REGION_FACTORY = "hazelcast.toolkit.hibernate.l2.region-factory";

    private Probe() {
    }

    public static Map<String, String> run() throws Exception {
        return run(null);
    }

    static Map<String, String> run(ProbeSupport.Direct direct) throws Exception {
        var app = ProbeSupport.application(ExampleSpringBoot3Application.class, WebApplicationType.SERVLET);
        app.setApplicationContextFactory(type -> new GenericWebApplicationContext(new MockServletContext()));
        if (!Boolean.getBoolean("upgrade.omitProfile")) {
            app.setAdditionalProfiles("jcache");
        }
        String token = UUID.randomUUID().toString();
        var listener = new BookListener(token);
        app.addInitializers(context -> context.getBeanFactory().registerSingleton("upgradeBookListener", listener));

        String database = "--spring.datasource.url=jdbc:h2:mem:upgrade-" + token
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
        try (var fixture = new ProbeSupport.Fixture(); var shutdown = new ProbeSupport.ShutdownChecks();
             var context = app.run(fixture.clientArguments(database))) {
            shutdown.ownedInstance = context.getBean(HazelcastInstance.class);
            shutdown.cache = context.getBean(CacheManager.class);
            var environment = context.getEnvironment();
            var l2 = context.getBean(HzToolkitProperties.class).getHibernate().getL2();
            assertThat(l2.getRegionFactory().name()).isEqualTo("JCACHE");
            if (!wins(environment, ExampleSpringBoot3Application.class, REGION_FACTORY, "JCACHE", "application-jcache.yml")) {
                throw new AssertionError("JCACHE_PROFILE_REQUIRED");
            }
            assertThat(environment.getActiveProfiles()).containsExactly("jcache");

            assertThat(wins(environment, ExampleSpringBoot3Application.class, "hazelcast.client.network.smart-routing",
                    "false", "application.yml")).as("legacy routing comes from the packaged base YAML").isTrue();
            var client = shutdown.ownedInstance;
            var config = (ClientConfig) client.getClass().getMethod("getClientConfig").invoke(client);
            assertThat(config.getNetworkConfig().getClusterRoutingConfig().getRoutingMode())
                    .isEqualTo(RoutingMode.SINGLE_MEMBER);
            assertCacheOwner(shutdown.cache, client);
            assertThat(context.getBean(JCacheCacheManager.class).getCacheManager()).isSameAs(shutdown.cache);
            assertThat(context.getBean(EntityManagerFactory.class).getProperties().get("hibernate.javax.cache.cache_manager"))
                    .isSameAs(shutdown.cache);

            var books = context.getBean(ExampleBookService.class);
            Long id = books.createBook("Upgrade book", "Example author", token, "Distributed Systems").getId();
            assertThat(listener.added.get(10, SECONDS)).isEqualTo(id.toString());
            Object stored = fixture.member.getMap(ExampleBookService.BOOKS_MAP).get(id.toString());
            assertThat(stored).isInstanceOf(GenericRecord.class);
            assertThat(((GenericRecord) stored).getString("publisherCity")).isEqualTo("Valletta");
            var roundTrip = books.getCacheEntry(id);
            assertThat(roundTrip.getIsbn()).isEqualTo(token);
            assertThat(roundTrip.getPublisher().getCity()).isEqualTo("Valletta");
            assertThat(roundTrip.getInventory().getTags()).containsExactly("hazelcast", "spring", "distributed-systems");
            if (direct != null) fixture.exercise(direct, client);
        }
        return Map.of("profile", "jcache", "routing", "SINGLE_MEMBER", "jcacheOwner", "client",
                "cacheSharing", "spring-hibernate", "compact", "round-trip", "listener", "delivered", "shutdown", "verified");
    }

    @HzIMapListener(map = ExampleBookService.BOOKS_MAP)
    static final class BookListener implements EntryAddedListener<String, ExampleBookCacheEntry> {
        private final String isbn;
        private final CompletableFuture<String> added = new CompletableFuture<>();

        BookListener(String isbn) {
            this.isbn = isbn;
        }

        @Override
        public void entryAdded(EntryEvent<String, ExampleBookCacheEntry> event) {
            if (isbn.equals(event.getValue().getIsbn())) {
                added.complete(event.getKey());
            }
        }
    }
}
