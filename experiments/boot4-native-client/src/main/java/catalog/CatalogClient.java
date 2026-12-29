package catalog;

import catalog.model.Book;
import catalog.model.BookCodec;
import com.hazelcast.config.ClassFilter;
import com.hazelcast.config.JavaSerializationFilterConfig;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.springframework.aot.AotDetector;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

import java.util.UUID;

import static java.util.concurrent.TimeUnit.SECONDS;

@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
public class CatalogClient {
    @Bean
    BookCodec bookCodec() {
        return new BookCodec("catalog:");
    }

    @Bean
    CatalogReady catalogReady() {
        rejectBuildTimeInitialization();
        return new CatalogReady();
    }

    @Bean
    @ConditionalOnProperty(name = {"catalog.processing", "catalog.indexed"}, havingValue = "true")
    CatalogSelection.IndexedScanner catalogIndexedScanner() {
        rejectBuildTimeInitialization();
        return new CatalogSelection.IndexedScanner();
    }

    @Bean
    static BeanFactoryPostProcessor catalogSelectionGuard() {
        return beans -> {
            boolean generated = AotDetector.useGeneratedArtifacts();
            if (generated || !Boolean.getBoolean("catalog.processing")) {
                CatalogSelection.requireSelected(beans, generated);
            }
        };
    }

    @Bean
    HazelcastClientConfigCustomizer catalogClientRules() {
        return config -> {
            rejectBuildTimeInitialization();
            config.getSerializationConfig().getCompactSerializationConfig().setZeroConfigFilter(
                    new JavaSerializationFilterConfig().setBlacklist(new ClassFilter().addClasses(Book.class.getName())));
            config.getMetricsConfig().setEnabled(false);
            var strategy = config.getConnectionStrategyConfig();
            strategy.setAsyncStart(false);
            strategy.getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
            config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
        };
    }

    private static void rejectBuildTimeInitialization() {
        if (Boolean.getBoolean("catalog.processing")) {
            throw new IllegalStateException("CATALOG_BUILD_TIME_INITIALIZATION");
        }
    }

    public static void main(String[] args) throws Exception {
        if (Boolean.getBoolean("catalog.processing")) {
            SpringApplication.run(CatalogClient.class);
            throw new IllegalStateException("CATALOG_AOT_HOOK_MISSING");
        }
        check(args.length == 4, "CATALOG_ARGUMENTS_INVALID");
        String nonce = args[2];
        try {
            check(UUID.fromString(nonce).toString().equals(nonce), "CATALOG_ARGUMENTS_INVALID");
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("CATALOG_ARGUMENTS_INVALID");
        }
        String isbn = args[3];
        UUID clientId;
        CatalogReady listener;
        try (var context = SpringApplication.run(CatalogClient.class,
                "--hazelcast.toolkit.cluster-name=" + args[0],
                "--hazelcast.toolkit.network.seed-members[0]=" + args[1])) {
            var client = context.getBean(HazelcastInstance.class);
            var registrar = context.getBean(HzListenersAutoRegistrar.class);
            check(registrar.registrationCounts().getOrDefault("map", 0) == 1, "CATALOG_REGISTRATION_INVALID");
            var codec = context.getBean(BookCodec.class);
            listener = context.getBean(CatalogReady.class);
            int writes = codec.writes();
            int reads = codec.reads();
            listener.expect(nonce);
            clientId = client.getLocalEndpoint().getUuid();
            System.out.printf("CONNECTED %s %s %s%n", mode(), nonce, clientId);

            client.<String, Book>getMap("catalog-requests").setAsync(nonce, new Book(isbn, "lookup"))
                    .toCompletableFuture().get(10, SECONDS);
            Boolean ready = listener.poll(10);
            check(ready != null, "CATALOG_EVENT_MISSING");
            check(Boolean.TRUE.equals(ready), "CATALOG_EVENT_INVALID");
            Book reply = client.<String, Book>getMap("catalog-replies").getAsync(nonce)
                    .toCompletableFuture().get(10, SECONDS);
            check(new Book(isbn, "title:" + nonce).equals(reply), "CATALOG_REPLY_INVALID");
            check(codec.writes() > writes && codec.reads() > reads, "CATALOG_CODEC_BYPASSED");
            check(listener.poll(1) == null, "CATALOG_EVENT_DUPLICATE");
        }
        check(listener.callbacks() == 1, "CATALOG_EVENT_DUPLICATE");
        System.out.printf("CLIENT_OK %s %s callbacks=%d%n", nonce, clientId, listener.callbacks());
    }

    private static String mode() {
        if ("runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"))) return "native";
        return AotDetector.useGeneratedArtifacts() ? "aot" : "jvm";
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
