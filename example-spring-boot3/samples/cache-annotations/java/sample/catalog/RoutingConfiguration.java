package sample.catalog;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Separate example with two user managers: primary "local" and named "catalog". */
@Configuration(proxyBeanMethods = false)
@EnableCaching(proxyTargetClass = true)
public class RoutingConfiguration {
    @Bean
    DefaultLookup defaultLookup() {
        return new DefaultLookup();
    }

    @Bean
    CatalogRoutes catalogRoutes() {
        return new CatalogRoutes();
    }
}
