package sample.catalog;

import java.util.Objects;

/** The caller supplies an already authorized tenant. Encoding is not authorization. */
public final class TenantCatalogRequests {
    private final TenantCatalog catalog;

    TenantCatalogRequests(TenantCatalog catalog) {
        this.catalog = catalog;
    }

    public String title(String authorizedTenant, String id) {
        return catalog.title(TenantKey.of(authorizedTenant, id));
    }

    public String summary(String authorizedTenant, String id) {
        return catalog.summary(TenantKey.of(authorizedTenant, id));
    }

    public String rename(String authorizedTenant, String id, String title) {
        return catalog.rename(TenantKey.of(authorizedTenant, id), Objects.requireNonNull(title, "title"));
    }

    public void delete(String authorizedTenant, String id) {
        catalog.delete(TenantKey.of(authorizedTenant, id));
    }
}
