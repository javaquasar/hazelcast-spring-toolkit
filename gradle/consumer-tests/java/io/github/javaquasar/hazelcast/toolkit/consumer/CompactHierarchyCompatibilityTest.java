package io.github.javaquasar.hazelcast.toolkit.consumer;

import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.ResolvableType;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.ClassUtils;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompactHierarchyCompatibilityTest {
    private static final String SCAN_ROOT = "consumer.compacthierarchy";

    @BeforeAll
    static void reportRun() {
        System.out.println("COMPACT_HIERARCHY_RUN=" + System.getProperty("compact.hierarchy.run"));
    }

    @Test
    void clientSkipsUnrelatedParent() {
        verifyHierarchy(child -> child.getBean(HazelcastClientFactory.class).createClientConfig(
                "hierarchy-client", "compact-hierarchy", List.of(), true, null));
    }

    @Test
    void memberSkipsUnrelatedParent() {
        verifyHierarchy(child -> child.getBean(HazelcastMemberFactory.class).createMemberConfig(
                "hierarchy-member", "compact-hierarchy", 0, false, null, false, false, List.of(), null));
    }

    private static void verifyHierarchy(Consumer<AnnotationConfigApplicationContext> createConfig) {
        var parentCalls = new AtomicInteger();
        var managedCalls = new AtomicInteger();
        try (var parent = new AnnotationConfigApplicationContext();
             var child = new AnnotationConfigApplicationContext()) {
            var unrelated = new RootBeanDefinition(CompactSerializer.class, () -> {
                parentCalls.incrementAndGet();
                throw new IllegalStateException("Unrelated parent CompactSerializer<String> was instantiated");
            });
            unrelated.setLazyInit(true);
            unrelated.setTargetType(ResolvableType.forClassWithGenerics(CompactSerializer.class, String.class));
            parent.registerBeanDefinition("unrelatedParentSerializer", unrelated);
            parent.refresh();

            child.setParent(parent);
            child.getEnvironment().getPropertySources().addFirst(new MapPropertySource("compactHierarchy", Map.of(
                    "hazelcast.toolkit.instance.mode", "none",
                    "hazelcast.toolkit.compact.base-packages[0]", SCAN_ROOT)));
            child.registerBean(ClassScanner.class, FixtureScanner::new);
            child.registerBean(OrderSerializer.class, () -> new OrderSerializer(managedCalls));
            String starter = "io.github.javaquasar.hazelcast.toolkit.springboot" + System.getProperty("origin.boot")
                    + ".config.HazelcastToolkitAutoConfiguration";
            child.register(ConfigurationPropertiesAutoConfiguration.class,
                    ClassUtils.resolveClassName(starter, child.getClassLoader()));
            child.refresh();

            assertEquals(List.of(SCAN_ROOT), child.getBean(HzToolkitProperties.class).getCompact().getBasePackages());
            assertEquals(0, parentCalls.get(), "parent serializer calls before configuration");
            assertEquals(0, managedCalls.get(), "managed serializer calls before configuration");
            createConfig.accept(child);
            assertEquals(0, parentCalls.get(), "parent serializer calls after configuration");
            assertTrue(managedCalls.get() > 0, "configuration must use the child serializer bean");
        }
        assertEquals(0, parentCalls.get(), "parent serializer calls after closing both contexts");
    }

    // Keep neighboring consumer fixtures out of this lookup without replacing the starter's resolver.
    private static final class FixtureScanner implements ClassScanner {
        @Override
        public Set<Class<?>> findAnnotated(String basePackage, Class<? extends Annotation> annotation) {
            return SCAN_ROOT.equals(basePackage) && Order.class.isAnnotationPresent(annotation)
                    ? Set.of(Order.class) : Set.of();
        }

        @Override
        public <T> Set<Class<? extends T>> findSubTypes(String basePackage, Class<T> superType) {
            return Set.of();
        }
    }

    @HzCompact(serializer = OrderSerializer.class)
    record Order(long id) {}

    static final class OrderSerializer implements CompactSerializer<Order> {
        private final AtomicInteger calls;

        OrderSerializer(AtomicInteger calls) {
            this.calls = calls;
        }

        @Override
        public Class<Order> getCompactClass() {
            calls.incrementAndGet();
            return Order.class;
        }

        @Override
        public String getTypeName() {
            return "compact-hierarchy-order";
        }

        @Override
        public Order read(CompactReader reader) {
            return new Order(reader.readInt64("id"));
        }

        @Override
        public void write(CompactWriter writer, Order order) {
            writer.writeInt64("id", order.id());
        }
    }
}
