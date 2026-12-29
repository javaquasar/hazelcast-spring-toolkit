package catalog;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.SpringApplication;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.DefaultResourceLoader;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CatalogSelectionTest {
    private static final String VALIDATION_FILTER =
            "org.springframework.boot.context.properties.EnableConfigurationPropertiesRegistrar.methodValidationExcludeFilter";

    @TempDir
    Path directory;

    @Test
    void missingProcessorFailsBeforeAnyClientIsCreated() {
        var clientCreated = new AtomicBoolean();
        try (var context = new GenericApplicationContext()) {
            var client = new RootBeanDefinition(HazelcastInstance.class);
            client.setInstanceSupplier(() -> {
                clientCreated.set(true);
                throw new AssertionError("A client must not be created without an AOT selection");
            });
            context.registerBeanDefinition("hazelcastInstance", client);
            context.addBeanFactoryPostProcessor(beans -> CatalogSelection.requireSelected(beans, true));

            var failure = assertThrows(IllegalStateException.class, context::refresh);
            assertTrue(failure.getMessage().contains("CATALOG_INDEX_MISSING"));
            assertFalse(clientCreated.get());
        }
    }

    @Test
    void ordinaryBootIgnoresStrayIndexesAndBootsWithTheDefaultScanner() throws IOException {
        write(directory, CatalogSelection.COMPACT_INDEX, "stray");
        write(directory, CatalogSelection.LISTENER_INDEX, "stray");
        try (var loader = new URLClassLoader(new URL[]{directory.toUri().toURL()}, getClass().getClassLoader());
             var context = new SpringApplication(new DefaultResourceLoader(loader), CatalogClient.class)
                     .run("--hazelcast.toolkit.instance.mode=none")) {
            assertEquals("io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner",
                    context.getBean(ClassScanner.class).getClass().getName());
            assertFalse(context.containsBean(CatalogSelection.SCANNER));

            var definition = context.getBeanFactory().getBeanDefinition(VALIDATION_FILTER);
            assertTrue(CatalogIndexProcessor.isBootValidationFilter(VALIDATION_FILTER, definition));
            assertFalse(CatalogIndexProcessor.isBootValidationFilter("other", definition));
        }
    }

    @Test
    void opaqueSupplierCannotBorrowTheBootInfrastructureName() {
        var beans = new DefaultListableBeanFactory();
        var opaque = new RootBeanDefinition(Object.class);
        opaque.setRole(RootBeanDefinition.ROLE_INFRASTRUCTURE);
        opaque.setInstanceSupplier(() -> {
            throw new AssertionError("Selection must not invoke opaque suppliers");
        });
        beans.registerBeanDefinition(VALIDATION_FILTER, opaque);

        var failure = assertThrows(IllegalStateException.class, () -> CatalogIndexProcessor.requireManifest(beans));
        assertTrue(failure.getMessage().contains("unsupported bean definition " + VALIDATION_FILTER));
    }

    @Test
    void selectedListenerResourceMustBeUniqueIntactAndCanonical() throws IOException {
        String path = CatalogSelection.LISTENER_INDEX;
        String index = CatalogSelection.listenerDescriptor();
        String digest = CatalogSelection.digest(index.getBytes(UTF_8));
        Path first = Files.createDirectory(directory.resolve("first"));
        Path second = Files.createDirectory(directory.resolve("second"));
        try (var loader = resources(first, second)) {
            var missing = assertThrows(IllegalStateException.class,
                    () -> CatalogSelection.verifyResource(loader, path, index, digest));
            assertTrue(missing.getMessage().contains("missing resource"));
        }
        write(first, path, index);
        try (var loader = resources(first)) {
            CatalogSelection.verifyResource(loader, path, index, digest);
        }
        write(second, path, index);
        try (var loader = resources(first, second)) {
            var duplicate = assertThrows(IllegalStateException.class,
                    () -> CatalogSelection.verifyResource(loader, path, index, digest));
            assertTrue(duplicate.getMessage().contains("duplicate resource"));
        }
        String truncated = index.stripTrailing();
        write(first, path, truncated);
        try (var loader = resources(first)) {
            var corrupt = assertThrows(IllegalStateException.class,
                    () -> CatalogSelection.verifyResource(loader, path, index, digest));
            assertTrue(corrupt.getMessage().contains("digest mismatch"));
            var noncanonical = assertThrows(IllegalStateException.class, () -> CatalogSelection.verifyResource(
                    loader, path, index, CatalogSelection.digest(truncated.getBytes(UTF_8))));
            assertTrue(noncanonical.getMessage().contains("descriptor mismatch"));
        }
    }

    @Test
    void changedCompactRootOrProfileFailsClosed() throws IOException {
        var env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("recipe", Map.of(
                "hazelcast.toolkit.compact.base-package", "catalog.model")));
        String path = CatalogSelection.COMPACT_INDEX;
        String generated = CatalogSelection.compactDescriptor(env);
        write(directory, path, generated);
        env.addActiveProfile("changed");
        try (var loader = resources(directory)) {
            var drift = assertThrows(IllegalStateException.class, () -> CatalogSelection.verifyResource(
                    loader, path, CatalogSelection.compactDescriptor(env),
                    CatalogSelection.digest(generated.getBytes(UTF_8))));
            assertTrue(drift.getMessage().contains("CATALOG_INDEX_DRIFT"));
        }
        env.getPropertySources().replace("recipe", new MapPropertySource("recipe", Map.of(
                "hazelcast.toolkit.compact.base-package", "other")));
        var drift = assertThrows(IllegalStateException.class, () -> CatalogSelection.compactDescriptor(env));
        assertTrue(drift.getMessage().contains("CATALOG_INDEX_DRIFT"));
    }

    private static URLClassLoader resources(Path... directories) throws IOException {
        var urls = new URL[directories.length];
        for (int i = 0; i < directories.length; i++) urls[i] = directories[i].toUri().toURL();
        return new URLClassLoader(urls, null);
    }

    private static void write(Path directory, String resource, String content) throws IOException {
        Path output = directory.resolve(resource);
        Files.createDirectories(output.getParent());
        Files.writeString(output, content, UTF_8);
    }
}
