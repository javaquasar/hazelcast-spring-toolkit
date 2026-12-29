package sample.catalog;

/** The injected catalog is the proxy. Both commands cross the advice boundary. */
public record CatalogCommands(BookCatalog catalog) {
    public String rename(String id, String title) {
        return catalog.rename(id, title);
    }

    public void delete(String id) {
        catalog.delete(id);
    }
}
