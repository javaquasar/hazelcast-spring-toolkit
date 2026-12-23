package io.github.javaquasar.hazelcast.toolkit.spring.test.compact;

import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindingPostProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.ResolvableType;
import org.springframework.core.env.MapPropertySource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

public abstract class ManagedCompactTestSupport {
    private static final String ROOT = ManagedCompactTestSupport.class.getPackageName();
    private final Class<?> autoConfiguration;

    protected ManagedCompactTestSupport(Class<?> autoConfiguration) {
        this.autoConfiguration = autoConfiguration;
    }

    @Test
    protected void managedSerializerIsUsedForClientAndMemberWithOverlappingRoots() {
        try (var context = context(false)) {
            var calls = context.getBean(AtomicInteger.class);
            var compact = context.getBean(HzToolkitProperties.class).getCompact();
            assertEquals(List.of(ROOT, ROOT), compact.getBasePackages());
            context.getBean(HazelcastClientFactory.class).createClientConfig(
                    "client", "test", List.of(), true, compact.getBasePackage());
            assertTrue(calls.getAndSet(0) > 0);
            context.getBean(HazelcastMemberFactory.class).createMemberConfig(
                    "member", "test", 0, false, null, false, false, List.of(), null);
            assertTrue(calls.get() > 0);
        }
    }

    @Test
    protected void serializerLookupRetainsInterfaceProxyAndItsAdvice() {
        try (var context = new AnnotationConfigApplicationContext()) {
            var advised = new AtomicInteger();
            var unrelated = new RootBeanDefinition(CompactSerializer.class, () -> {
                throw new AssertionError("Unrelated serializer must stay lazy");
            });
            unrelated.setLazyInit(true);
            unrelated.setTargetType(ResolvableType.forClassWithGenerics(CompactSerializer.class, String.class));
            context.registerBeanDefinition("unrelated", unrelated);
            context.registerBean(CompactSerializer.class, () -> {
                var proxy = new ProxyFactory(new InjectedSerializer(new AtomicInteger()));
                proxy.addAdvice((MethodInterceptor) invocation -> {
                    if ("getCompactClass".equals(invocation.getMethod().getName())) {
                        advised.incrementAndGet();
                    }
                    return invocation.proceed();
                });
                return (CompactSerializer<?>) proxy.getProxy();
            }, definition -> definition.setLazyInit(true));
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                    "hazelcast.toolkit.instance.mode", "none")));
            ConfigurationPropertiesBindingPostProcessor.register(context);
            context.register(autoConfiguration);
            context.refresh();
            context.getBean(HazelcastClientFactory.class).createClientConfig(
                    "client", "test", List.of(), true, ROOT);
            assertTrue(advised.get() > 0);
        }
    }

    @Test
    protected void ambiguousBeansAreReportedEvenWithAPrimaryCandidate() {
        try (var context = context(true)) {
            var factory = context.getBean(HazelcastClientFactory.class);
            var error = assertThrows(IllegalStateException.class, () ->
                    factory.createClientConfig("client", "test", List.of(), true, null));
            assertTrue(error.getMessage().contains(InjectedSerializer.class.getName()));
            assertTrue(error.getMessage().contains("one"));
            assertTrue(error.getMessage().contains("two"));
        }
    }

    private AnnotationConfigApplicationContext context(boolean ambiguous) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                "hazelcast.toolkit.instance.mode", "none",
                "hazelcast.toolkit.compact.base-package", ROOT.substring(0, ROOT.lastIndexOf('.')),
                "hazelcast.toolkit.compact.base-packages[0]", ROOT,
                "hazelcast.toolkit.compact.base-packages[1]", ROOT)));
        ConfigurationPropertiesBindingPostProcessor.register(context);
        context.registerBean(AtomicInteger.class, () -> new AtomicInteger());
        context.registerBean("one", InjectedSerializer.class, definition -> definition.setPrimary(true));
        if (ambiguous) {
            context.registerBean("two", InjectedSerializer.class);
        }
        context.register(autoConfiguration);
        context.refresh();
        return context;
    }

    @HzCompact(serializer = InjectedSerializer.class)
    public record Value(String text) {}

    public static final class InjectedSerializer implements CompactSerializer<Value> {
        private final AtomicInteger calls;

        public InjectedSerializer(AtomicInteger calls) {
            this.calls = calls;
        }

        public Class<Value> getCompactClass() {
            calls.incrementAndGet();
            return Value.class;
        }

        public String getTypeName() { return "injected-value"; }
        public Value read(CompactReader reader) { return new Value(reader.readString("text")); }
        public void write(CompactWriter writer, Value value) { writer.writeString("text", value.text()); }
    }
}
