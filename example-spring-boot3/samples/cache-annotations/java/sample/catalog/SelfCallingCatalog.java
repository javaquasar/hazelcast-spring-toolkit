package sample.catalog;

/** Negative control only: a call on this target bypasses Spring's cache interceptor. */
public class SelfCallingCatalog extends BookCatalog {
    public SelfCallingCatalog(BookStore store) {
        super(store);
    }

    public void renameInternally(String id, String title) {
        rename(id, title);
    }
}
