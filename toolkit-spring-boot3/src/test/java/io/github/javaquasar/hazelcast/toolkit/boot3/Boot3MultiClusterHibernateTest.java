package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.github.javaquasar.hazelcast.toolkit.spring.test.l2.SharedTestCachedEntity;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastHibernateL2AutoConfiguration;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.cache.CacheManager;
import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class Boot3MultiClusterHibernateTest {
    private static final String MANAGER = "hibernate.javax.cache.cache_manager";

    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = HazelcastToolkitAutoConfiguration.class)
    @EntityScan(basePackageClasses = SharedTestCachedEntity.class)
    static class OrdersApplication {
        @Bean
        DataSource dataSource() {
            // Never run create-drop against an environment-provided JDBC URL.
            return new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        }

        @Bean
        HibernatePropertiesCustomizer ordersL2(@Qualifier("orders") HazelcastInstance orders,
                                               @Qualifier("ordersJCache") ObjectProvider<CacheManager> selected) {
            var properties = new HzToolkitProperties();
            var l2 = properties.getHibernate().getL2();
            l2.setEnabled(true);
            l2.setExtendedConfig(true);
            l2.setUseStatistics(true);
            var customizer = new HazelcastHibernateL2AutoConfiguration()
                    .hazelcastHibernateL2PropertiesCustomizer(orders, selected, properties);
            return settings -> {
                if (settings.containsKey(MANAGER) && settings.get(MANAGER) != selected.getObject()) {
                    throw new IllegalArgumentException("Conflicting persistence unit manager");
                }
                customizer.customize(settings);
            };
        }
    }

    @Test
    @Timeout(120)
    void onlyOrdersBacksThePersistenceUnit() {
        try (var f = new MultiClusterFixture();
             var app = new SpringApplicationBuilder(OrdersApplication.class)
                     .web(WebApplicationType.NONE)
                     .initializers(context -> f.configure((GenericApplicationContext) context, "orders"))
                     .properties(Map.of("spring.datasource.url", "jdbc:invalid:must-not-be-used",
                             "spring.data.jpa.repositories.enabled", "false",
                             "spring.jpa.hibernate.ddl-auto", "create-drop"))
                     .run()) {
            assertThat(app.getBean(DriverManagerDataSource.class).getUrl()).isEqualTo(DATABASE.getJdbcUrl());
            assertThat(app.getBeansOfType(HazelcastInstance.class)).containsOnlyKeys("orders", "catalog");
            assertThat(app.getBeansOfType(HzListenersAutoRegistrar.class))
                    .containsOnlyKeys("ordersRegistrar", "catalogRegistrar");
            assertThat(app.getBeansOfType(CacheManager.class)).containsOnlyKeys("ordersJCache", "catalogJCache");
            assertThat(app.getBeansOfType(org.springframework.cache.CacheManager.class))
                    .containsOnlyKeys("ordersCache", "catalogCache");
            assertThatThrownBy(() -> app.getBeanProvider(CacheManager.class).getIfAvailable())
                    .isInstanceOf(NoUniqueBeanDefinitionException.class);
            var wrong = new HashMap<String, Object>();
            wrong.put(MANAGER, f.manager("catalog"));
            assertThatThrownBy(() -> app.getBean("ordersL2", HibernatePropertiesCustomizer.class).customize(wrong))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Conflicting");

            var emf = app.getBean(EntityManagerFactory.class);
            assertThat(emf.getProperties().get(MANAGER)).isSameAs(f.manager("orders"));
            var factory = emf.unwrap(SessionFactory.class);
            var stats = factory.getStatistics();
            assertThat(stats.isStatisticsEnabled()).isTrue();
            var order = new SharedTestCachedEntity("orders only");
            factory.inTransaction(session -> session.persist(order));
            factory.inTransaction(session -> session.find(SharedTestCachedEntity.class, order.getId()));
            long first = stats.getSecondLevelCacheHitCount();
            factory.inTransaction(session -> assertThat(session.find(SharedTestCachedEntity.class, order.getId())
                    .getName()).isEqualTo("orders only"));
            assertThat(stats.getSecondLevelCacheHitCount()).isGreaterThan(first);
            assertThat(f.manager("orders").getCacheNames()).contains(SharedTestCachedEntity.CACHE_REGION);
            assertThat(f.manager("catalog").getCacheNames()).doesNotContain(SharedTestCachedEntity.CACHE_REGION);
        }
    }
}
