package sample.catalog;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableCaching(proxyTargetClass = true)
public class CatalogConfiguration {
    @Bean
    BookStore bookStore() {
        return new BookStore();
    }

    @Bean
    SelfCallingCatalog bookCatalog(BookStore store) {
        return new SelfCallingCatalog(store);
    }

    @Bean
    CatalogCommands catalogCommands(BookCatalog catalog) {
        return new CatalogCommands(catalog);
    }
}
