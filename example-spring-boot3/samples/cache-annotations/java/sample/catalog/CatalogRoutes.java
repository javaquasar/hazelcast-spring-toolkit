package sample.catalog;

import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;

@CacheConfig(cacheNames = BookCatalog.TITLES, cacheManager = "catalog")
public class CatalogRoutes {
    @Cacheable(key = "#p0")
    public String read(String id, String fallback) {
        return fallback;
    }

    @CacheEvict(key = "#p0")
    public void evict(String id) {
        // Evict only the catalog entry.
    }

    @CacheEvict(key = "#p0", cacheManager = "local")
    public void evictLocal(String id) {
        // Override the class default for this operation.
    }
}
