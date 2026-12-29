package catalog;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.github.javaquasar.hazelcast.toolkit.springboot4.config.HazelcastToolkitAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertSame;

class JvmOverridesTest {
    @Test
    void ordinaryContextPreservesAllThreeSuppliedObjects() {
        ClassScanner scanner = new CatalogSelection.IndexedScanner();
        var factory = new HazelcastClientFactory(scanner);
        var supplied = (HazelcastInstance) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{HazelcastInstance.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "borrowed";
                    default -> throw new AssertionError("Unexpected call: " + method.getName());
                });
        try (var context = new AnnotationConfigApplicationContext()) {
            var beans = context.getBeanFactory();
            beans.registerSingleton("customScanner", scanner);
            beans.registerSingleton("customFactory", factory);
            beans.registerSingleton("suppliedClient", supplied);
            context.register(HazelcastToolkitAutoConfiguration.class);
            context.refresh();
            assertSame(scanner, context.getBean(ClassScanner.class));
            assertSame(factory, context.getBean(HazelcastClientFactory.class));
            assertSame(supplied, context.getBean(HazelcastInstance.class));
        }
    }
}
