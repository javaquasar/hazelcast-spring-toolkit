# Spring Cache: rename a book without serving a stale summary

A book has two cached views: its title and a summary derived from it.
Updating the title should not invalidate every book in the catalog.
This Java 17 example uses Spring's cache annotations with either
Hazelcast's native Spring adapter (IMap) or Spring's JCache adapter.
It is test-only application code. It does not configure the starter
for you, replace Hibernate's second-level cache or ship in a toolkit JAR.

## Run the example

From the repository root, with Java 17:

```bash
./gradlew :toolkit-spring-boot3:test --tests 'sample.catalog.SpringCacheAnnotationTest' --rerun
```

On Windows use `./gradlew.bat`. The [tests](test/sample/catalog/SpringCacheAnnotationTest.java)
start isolated loopback members and close their own contexts and members.
No external cluster is needed. The staged [consumer suite](../../../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/SpringCacheAnnotationCompatibilityTest.java)
runs the same service with each Boot line and both Hazelcast adapters.

## One manager, two caches

Import [CatalogConfiguration](java/sample/catalog/CatalogConfiguration.java)
explicitly in a client application that includes the example sources.
Keep [RoutingConfiguration](java/sample/catalog/RoutingConfiguration.java)
out of this context. Let the starter supply the single Spring manager.
The sample enables caching with class proxies; the presence of a manager
alone does not intercept calls.

- **JCache (default):** include the JCache API and Spring JCache adapter.
  Provision `titles` and `summaries` in the intended raw
  `javax.cache.CacheManager` before invoking the service. In an empty
  test cluster, create each with
  `raw.createCache(name, new MutableConfiguration<String, String>().setTypes(String.class, String.class))`.
  Do not blindly create caches already managed by your deployment.
  If only `titles` exists, Spring can reject the grouped delete before
  it reaches the store.
- **Native:** set `hazelcast.toolkit.spring-cache.mode=native` and add a
  matching `com.hazelcast:hazelcast-spring`. Named maps resolve lazily.
  This setting does not configure Hibernate or mean GraalVM Native Image.

Use [BookCatalog](java/sample/catalog/BookCatalog.java) for reads and
[CatalogCommands](java/sample/catalog/CatalogCommands.java) for changes.
With an empty pair of caches and the single-threaded [test store](java/sample/catalog/BookStore.java):

```java
store.seed("A", "First");
catalog.title("A");            // First, one source load
catalog.title("A");            // hit
catalog.summary("A");          // Summary: First
commands.rename("A", "Next");  // put title, evict summary
catalog.title("A");            // Next, still one title load
catalog.summary("A");          // Summary: Next, second summary load
commands.delete("A");          // evict both entries for A only
```

The key is the first argument (`#p0`), not the new title. Reads use
`unless = "#result == null"` so a miss does not hide a later insertion.
A thrown store error before mutation leaves warm entries intact. The
default after-success eviction is **not** a transaction: a later cache
failure cannot roll back a successful write or an earlier eviction.
This example does not address concurrent writers or stale in-flight loads.

[SelfCallingCatalog](java/sample/catalog/SelfCallingCatalog.java) adds
one deliberately incorrect method. Calling `renameInternally` executes
the write on the target without crossing its proxy. The source changes
but both warm values stay stale. In an application use `BookCatalog`
directly as the bean implementation and invoke it from another bean.

## Two application-owned managers

Import only the routing configuration for this separate exercise. Provide
a primary Spring manager named `local` and a Hazelcast-backed Spring
manager named `catalog`. Make `titles` available in both and seed the
same ID with different values. The toolkit backs off when you supply
a Spring manager; it does not add the second one.

| Call | Selected store |
|---|---|
| [DefaultLookup](java/sample/catalog/DefaultLookup.java) `read` | Primary `local` |
| [CatalogRoutes](java/sample/catalog/CatalogRoutes.java) `read` or `evict` | Class default `catalog` |
| `CatalogRoutes.evictLocal` | Method override `local` |

Evicting one entry must preserve the other. The calling application owns
the managers and clients. See the [cache mode guide](../../../docs/cache-modes-maturity.md#dynamic-cache-names).
