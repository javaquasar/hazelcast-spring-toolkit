package sample.catalog;

import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;

public class BookCatalog {
    public static final String TITLES = "titles";
    public static final String SUMMARIES = "summaries";
    private final BookStore store;

    public BookCatalog(BookStore store) {
        this.store = store;
    }

    @Cacheable(cacheNames = TITLES, key = "#p0", unless = "#result == null")
    public String title(String id) {
        return store.loadTitle(id);
    }

    @Cacheable(cacheNames = SUMMARIES, key = "#p0", unless = "#result == null")
    public String summary(String id) {
        return store.loadSummary(id);
    }

    @Caching(
            put = @CachePut(cacheNames = TITLES, key = "#p0"),
            evict = @CacheEvict(cacheNames = SUMMARIES, key = "#p0"))
    public String rename(String id, String title) {
        return store.rename(id, title);
    }

    @Caching(evict = {
            @CacheEvict(cacheNames = TITLES, key = "#p0"),
            @CacheEvict(cacheNames = SUMMARIES, key = "#p0")
    })
    public void delete(String id) {
        store.delete(id);
    }
}
