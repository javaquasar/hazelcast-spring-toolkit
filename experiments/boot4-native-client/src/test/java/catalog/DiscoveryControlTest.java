package catalog;

import catalog.model.Book;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import org.junit.jupiter.api.Test;
import org.springframework.aot.AotDetector;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.NestedExceptionUtils;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class DiscoveryControlTest {
    private static final String REFLECTIONS_SCANNER =
            "io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner";

    @Test
    void observesTheCompactDiscoveryUsedByTheGeneratedClientFactory() throws Exception {
        String selection = System.getProperty("catalog.expectIndexed", "");
        assertTrue(selection.equals("true") || selection.equals("false"), "Set catalog.expectIndexed explicitly");
        boolean indexed = Boolean.parseBoolean(selection);
        assertTrue(AotDetector.useGeneratedArtifacts(), "Run this control with spring.aot.enabled=true");
        assertEquals(1, Collections.list(CatalogClient.class.getClassLoader().getResources(
                "catalog/CatalogClient__ApplicationContextInitializer.class")).size(),
                "Load exactly one real generated context per control");

        var scans = new ArrayList<Scan>();
        var stop = new StopBeforeConnect();
        var app = new SpringApplication(CatalogClient.class);
        app.setMainApplicationClass(CatalogClient.class);
        app.setRegisterShutdownHook(false);
        app.addInitializers((ApplicationContextInitializer<GenericApplicationContext>) context ->
                context.addBeanFactoryPostProcessor(beans -> {
                    // Expose the starter's fallback only in the context generated without the processor.
                    if (!indexed) context.removeBeanDefinition("catalogSelectionGuard");
                    beans.addBeanPostProcessor(new ObserveDiscovery(scans, stop));
                }));

        var failure = assertThrows(RuntimeException.class, () -> {
            try (var unexpected = app.run("--hazelcast.toolkit.cluster-name=discovery-control",
                    "--hazelcast.toolkit.network.seed-members[0]=127.0.0.1:1")) {
                fail("Generated startup returned instead of stopping before client creation");
            }
        });
        if (NestedExceptionUtils.getMostSpecificCause(failure) != stop) {
            fail("Expected the test-only stop after Compact configuration and before connecting", failure);
        }

        assertEquals(List.of(new Scan(indexed ? "catalogIndexedScanner" : "classScanner", !indexed,
                "catalog.model", HzCompact.class, Set.of(Book.class))), scans);
    }

    private record Scan(String beanName, boolean reflections, String root,
                        Class<? extends Annotation> annotation, Set<Class<?>> result) {
    }

    private record ObserveDiscovery(List<Scan> scans, StopBeforeConnect stop) implements BeanPostProcessor {
        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (bean instanceof ClassScanner delegate) {
                // Preserve the concrete bean type checked by the generated wiring guard.
                return new CatalogSelection.IndexedScanner() {
                    @Override
                    public Set<Class<?>> findAnnotated(String root, Class<? extends Annotation> annotation) {
                        Set<Class<?>> result = delegate.findAnnotated(root, annotation);
                        scans.add(new Scan(beanName, REFLECTIONS_SCANNER.equals(delegate.getClass().getName()),
                                root, annotation, Set.copyOf(result)));
                        return result;
                    }

                    @Override
                    public <T> Set<Class<? extends T>> findSubTypes(String root, Class<T> superType) {
                        throw new AssertionError("Unexpected subtype discovery during client configuration");
                    }
                };
            }
            if (beanName.equals("catalogClientRules") && bean instanceof HazelcastClientConfigCustomizer customizer) {
                return (HazelcastClientConfigCustomizer) config -> {
                    customizer.customize(config);
                    throw stop;
                };
            }
            return bean;
        }
    }

    private static final class StopBeforeConnect extends RuntimeException {
        StopBeforeConnect() {
            super("CATALOG_DISCOVERY_CONTROL_STOP_BEFORE_CONNECT");
        }
    }
}
