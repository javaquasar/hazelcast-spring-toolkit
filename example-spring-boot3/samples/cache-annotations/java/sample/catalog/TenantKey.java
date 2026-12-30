package sample.catalog;

public final class TenantKey {
    private TenantKey() {}

    public static String of(String tenant, String id) {
        if (tenant == null || tenant.isBlank() || id == null || id.isBlank()) {
            throw new IllegalArgumentException("Expected a tenant and book ID");
        }
        return "v2:" + tenant.length() + ":" + tenant + ":" + id.length() + ":" + id;
    }
}
