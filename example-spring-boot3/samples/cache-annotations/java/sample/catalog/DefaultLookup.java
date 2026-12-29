package sample.catalog;

import org.springframework.cache.annotation.Cacheable;

public class DefaultLookup {
    @Cacheable(cacheNames = BookCatalog.TITLES, key = "#p0")
    public String read(String id, String fallback) {
        return fallback;
    }
}
