package sample.catalog;

import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;

/** Internal cache target; all operations receive the same validated store key. */
public class TenantCatalog {
    public static final String TITLES = "titles-v2";
    public static final String SUMMARIES = "summaries-v2";

    private final BookStore store;

    TenantCatalog(BookStore store) {
        this.store = store;
    }

    @Cacheable(cacheNames = TITLES, key = "#p0", unless = "#result == null")
    public String title(String key) {
        return store.loadTitle(key);
    }

    @Cacheable(cacheNames = SUMMARIES, key = "#p0", unless = "#result == null")
    public String summary(String key) {
        return store.loadSummary(key);
    }

    @Caching(
            put = @CachePut(cacheNames = TITLES, key = "#p0"),
            evict = @CacheEvict(cacheNames = SUMMARIES, key = "#p0"))
    public String rename(String key, String title) {
        return store.rename(key, title);
    }

    @Caching(evict = {
            @CacheEvict(cacheNames = TITLES, key = "#p0"),
            @CacheEvict(cacheNames = SUMMARIES, key = "#p0")
    })
    public void delete(String key) {
        store.delete(key);
    }
}
