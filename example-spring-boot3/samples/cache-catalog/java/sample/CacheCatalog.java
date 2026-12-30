package sample;

import sample.catalog.TenantCatalogScenario;
import sample.outage.BoundedTenantScenario;
import sample.outage.LocalExpiryScenario;
import sample.outage.NearCacheScenario;
import sample.outage.StrictReadScenario;

public final class CacheCatalog {
    private CacheCatalog() {}

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "native" -> TenantCatalogScenario.run(false);
            case "jcache" -> TenantCatalogScenario.run(true);
            case "outage" -> {
                BoundedTenantScenario.run();
                NearCacheScenario.run();
            }
            case "freshness" -> {
                System.out.println("strict " + StrictReadScenario.run());
                System.out.println("ttl " + LocalExpiryScenario.run());
            }
            default -> throw new IllegalArgumentException("Expected native, jcache, outage or freshness");
        }
    }
}
