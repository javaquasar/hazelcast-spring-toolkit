package io.github.javaquasar.hazelcast.toolkit.example.boot4;

import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberConfigCustomizer;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class ExampleSpringBoot4Application {

    public static void main(String[] args) {
        try (var context = SpringApplication.run(ExampleSpringBoot4Application.class, args)) {
            var emf = context.getBean(EntityManagerFactory.class);
            emf.runInTransaction(em -> em.persist(new Book(1L, "Dune")));
            String title = emf.callInTransaction(em -> em.find(Book.class, 1L).getTitle());
            var statistics = emf.unwrap(SessionFactory.class).getStatistics();
            System.out.printf("Spring Boot %s: %s, Hibernate L2 hits: %d%n",
                    SpringBootVersion.getVersion(), title, statistics.getSecondLevelCacheHitCount());
        }
    }

    @Bean
    HazelcastMemberConfigCustomizer loopbackOnly() {
        return config -> config.getNetworkConfig().getInterfaces().setEnabled(true).addInterface("127.0.0.1");
    }

    @Bean
    HazelcastClientConfigCustomizer clientConnectTimeout() {
        return config -> config.getConnectionStrategyConfig().getConnectionRetryConfig()
                .setClusterConnectTimeoutMillis(10_000);
    }
}
