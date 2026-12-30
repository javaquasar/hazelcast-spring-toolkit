package sample.catalog;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableCaching(proxyTargetClass = true)
public class TenantCatalogConfiguration {
    @Bean
    BookStore tenantBookStore() {
        return new BookStore();
    }

    @Bean
    TenantCatalog tenantCatalog(BookStore store) {
        return new TenantCatalog(store);
    }

    @Bean
    TenantCatalogRequests tenantCatalogRequests(TenantCatalog catalog) {
        return new TenantCatalogRequests(catalog);
    }
}
