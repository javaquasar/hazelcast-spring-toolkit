package io.github.javaquasar.hazelcast.toolkit.spring.test.compact;

import com.hazelcast.config.CompactSerializationConfig;
import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindingPostProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.ResolvableType;
import org.springframework.core.env.MapPropertySource;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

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

    @Test
    protected void clientSkipsUnrelatedParent() {
        skipsUnrelatedAncestor(false, false);
    }

    @Test
    protected void memberSkipsUnrelatedParent() {
        skipsUnrelatedAncestor(true, false);
    }

    @Test
    protected void clientSkipsUnrelatedGrandparentThroughEmptyParent() {
        skipsUnrelatedAncestor(false, true);
    }

    private void skipsUnrelatedAncestor(boolean member, boolean grandparent) {
        var calls = new AtomicInteger();
        var failure = new IllegalStateException("Unrelated ancestor serializer must stay lazy");
        try (var ancestor = new AnnotationConfigApplicationContext()) {
            registerLazy(ancestor, "unrelatedAncestor", String.class, failing(calls, failure));
            ancestor.refresh();
            if (grandparent) {
                try (var parent = new AnnotationConfigApplicationContext()) {
                    parent.setParent(ancestor);
                    parent.refresh();
                    assertManagedLookup(parent, member, calls);
                }
            } else {
                assertManagedLookup(ancestor, member, calls);
            }
        }
        assertEquals(0, calls.get(), "unrelated supplier calls after closing the contexts");
    }

    private void assertManagedLookup(AnnotationConfigApplicationContext parent, boolean member,
                                     AtomicInteger unrelatedCalls) {
        var managedCalls = new AtomicInteger();
        var serializer = new InjectedSerializer(managedCalls);
        try (var child = configuredChild(parent)) {
            child.registerBean("managedValue", InjectedSerializer.class, () -> serializer);
            child.refresh();
            assertEquals(0, unrelatedCalls.get(), "unrelated supplier calls before configuration");
            var actual = member ? memberCompact(child) : clientCompact(child);
            assertEquals(0, unrelatedCalls.get(), "unrelated supplier calls after configuration");
            assertTrue(managedCalls.get() > 0, "configuration must validate the managed serializer");
            assertRegistered(serializer, actual);
        }
    }

    @Test
    protected void childSingletonDoesNotBorrowHiddenParentDefinition() {
        var hiddenCalls = new AtomicInteger();
        try (var parent = new AnnotationConfigApplicationContext()) {
            registerLazy(parent, "shadowed", String.class,
                    failing(hiddenCalls, new IllegalStateException("Hidden parent definition was used")));
            parent.refresh();
            try (var child = configuredChild(parent)) {
                var serializer = new InjectedSerializer(new AtomicInteger());
                child.getBeanFactory().registerSingleton("shadowed", serializer);
                child.refresh();
                assertRegistered(serializer, clientCompact(child));
            }
        }
        assertEquals(0, hiddenCalls.get());
    }

    @Test
    protected void childDefinitionHidesMatchingParentAndUsesItsOwnMetadata() {
        var parentCalls = new AtomicInteger();
        var childCalls = new AtomicInteger();
        try (var parent = new AnnotationConfigApplicationContext()) {
            registerLazy(parent, "shadowed", Value.class,
                    failing(parentCalls, new IllegalStateException("Hidden matching parent was used")));
            parent.refresh();
            try (var child = configuredChild(parent)) {
                registerLazy(child, "shadowed", String.class,
                        failing(childCalls, new IllegalStateException("Incompatible child was used")));
                var serializer = new InjectedSerializer(new AtomicInteger());
                child.registerBean("localMatch", InjectedSerializer.class, () -> serializer);
                child.refresh();
                assertRegistered(serializer, clientCompact(child));
            }
        }
        assertEquals(0, parentCalls.get());
        assertEquals(0, childCalls.get());
    }

    @Test
    protected void matchingParentInterfaceProxyIsRegisteredAndAdvised() {
        assertParentProxy(ResolvableType.forClassWithGenerics(CompactSerializer.class, Value.class));
    }

    @Test
    protected void boundedWildcardParentRetainsMatchingProxy() {
        assertParentProxy(ResolvableType.forType(new ParameterizedTypeReference<CompactSerializer<? extends Record>>() {}));
    }

    @Test
    protected void inheritedWildcardParentRetainsMatchingProxy() {
        assertParentProxy(ResolvableType.forType(new ParameterizedTypeReference<GenericBase<? extends Record>>() {}));
    }

    private void assertParentProxy(ResolvableType declaredType) {
        var advised = new AtomicInteger();
        var proxyFactory = new ProxyFactory(new InjectedSerializer(new AtomicInteger()));
        proxyFactory.addAdvice((MethodInterceptor) invocation -> {
            if ("getCompactClass".equals(invocation.getMethod().getName())) {
                advised.incrementAndGet();
            }
            return invocation.proceed();
        });
        var proxy = (CompactSerializer<?>) proxyFactory.getProxy();
        try (var parent = new AnnotationConfigApplicationContext()) {
            var definition = new RootBeanDefinition(CompactSerializer.class, () -> proxy);
            definition.setLazyInit(true);
            definition.setTargetType(declaredType);
            parent.registerBeanDefinition("parentProxy", definition);
            parent.refresh();
            try (var child = configuredChild(parent)) {
                child.refresh();
                assertEquals(0, advised.get());
                var actual = clientCompact(child);
                assertTrue(advised.get() > 0, "configuration must call through the managed proxy");
                assertRegistered(proxy, actual);
            }
        }
    }

    @Test
    protected void rawParentCandidateIsInspectedAndRegistered() {
        var calls = new AtomicInteger();
        var serializer = new InjectedSerializer(new AtomicInteger());
        try (var parent = new AnnotationConfigApplicationContext()) {
            registerLazy(parent, "rawParent", null, () -> {
                calls.incrementAndGet();
                return serializer;
            });
            parent.refresh();
            try (var child = configuredChild(parent)) {
                child.refresh();
                assertEquals(0, calls.get());
                assertRegistered(serializer, clientCompact(child));
            }
        }
        assertEquals(1, calls.get());
    }

    @Test
    protected void ambiguityAcrossLevelsReportsBothNamesEvenWithPrimary() {
        try (var parent = new AnnotationConfigApplicationContext()) {
            parent.registerBean("parentMatch", InjectedSerializer.class,
                    () -> new InjectedSerializer(new AtomicInteger()));
            parent.refresh();
            try (var child = configuredChild(parent)) {
                child.registerBean("childMatch", InjectedSerializer.class,
                        () -> new InjectedSerializer(new AtomicInteger()), definition -> definition.setPrimary(true));
                child.refresh();
                var error = assertThrows(IllegalStateException.class, () -> clientCompact(child));
                assertTrue(error.getMessage().contains(InjectedSerializer.class.getName()));
                assertTrue(error.getMessage().contains("parentMatch"));
                assertTrue(error.getMessage().contains("childMatch"));
            }
        }
    }

    @Test
    protected void matchingParentSupplierFailureIsPropagated() {
        var calls = new AtomicInteger();
        var failure = new IllegalStateException("Matching parent supplier failed");
        try (var parent = new AnnotationConfigApplicationContext()) {
            registerLazy(parent, "failingMatch", Value.class, failing(calls, failure));
            parent.refresh();
            try (var child = configuredChild(parent)) {
                child.refresh();
                assertEquals(0, calls.get());
                var error = assertThrows(BeanCreationException.class, () -> clientCompact(child));
                assertEquals("failingMatch", error.getBeanName());
                assertSame(failure, error.getMostSpecificCause());
            }
        }
        assertEquals(1, calls.get());
    }

    @Test
    protected void onlyIncompatibleCandidatesAllowConstructorFallback() {
        var calls = new AtomicInteger();
        try (var parent = new AnnotationConfigApplicationContext()) {
            registerLazy(parent, "incompatible", String.class,
                    failing(calls, new IllegalStateException("Incompatible serializer was used")));
            parent.refresh();
            try (var child = configuredChild(parent)) {
                child.registerBean(ClassScanner.class, () -> new ReflectionsClassScanner() {
                    @Override
                    public Set<Class<?>> findAnnotated(String root, Class<? extends Annotation> annotation) {
                        return Set.of(WithFallback.class);
                    }
                });
                child.refresh();
                assertEquals(new CompactSerializationConfig().addSerializer(new FallbackSerializer()),
                        clientCompact(child));
            }
        }
        assertEquals(0, calls.get());
    }

    private AnnotationConfigApplicationContext configuredChild(AnnotationConfigApplicationContext parent) {
        var child = new AnnotationConfigApplicationContext();
        child.setParent(parent);
        child.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                "hazelcast.toolkit.instance.mode", "none",
                "hazelcast.toolkit.compact.base-packages[0]", ROOT)));
        ConfigurationPropertiesBindingPostProcessor.register(child);
        child.register(autoConfiguration);
        return child;
    }

    private static void registerLazy(AnnotationConfigApplicationContext context, String name, Class<?> valueType,
                                     Supplier<CompactSerializer<?>> supplier) {
        var bean = new RootBeanDefinition(CompactSerializer.class, supplier::get);
        bean.setLazyInit(true);
        if (valueType != null) {
            bean.setTargetType(ResolvableType.forClassWithGenerics(CompactSerializer.class, valueType));
        }
        context.registerBeanDefinition(name, bean);
    }

    private static Supplier<CompactSerializer<?>> failing(AtomicInteger calls, IllegalStateException failure) {
        return () -> {
            calls.incrementAndGet();
            throw failure;
        };
    }

    private static CompactSerializationConfig clientCompact(AnnotationConfigApplicationContext child) {
        return child.getBean(HazelcastClientFactory.class)
                .createClientConfig("client", "test", List.of(), true, null)
                .getSerializationConfig().getCompactSerializationConfig();
    }

    private static CompactSerializationConfig memberCompact(AnnotationConfigApplicationContext child) {
        return child.getBean(HazelcastMemberFactory.class)
                .createMemberConfig("member", "test", 0, false, null, false, false, List.of(), null)
                .getSerializationConfig().getCompactSerializationConfig();
    }

    private static void assertRegistered(CompactSerializer<?> serializer, CompactSerializationConfig actual) {
        assertEquals(new CompactSerializationConfig().addSerializer(serializer).addSerializer(new FallbackSerializer()),
                actual);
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

    @HzCompact(serializer = FallbackSerializer.class)
    public record WithFallback(String text) {}

    public record FallbackSerializer() implements CompactSerializer<WithFallback> {
        public Class<WithFallback> getCompactClass() { return WithFallback.class; }
        public String getTypeName() { return "fallback-value"; }
        public WithFallback read(CompactReader reader) { return new WithFallback(reader.readString("text")); }
        public void write(CompactWriter writer, WithFallback value) { writer.writeString("text", value.text()); }
    }

    public abstract static class GenericBase<T> implements CompactSerializer<T> {}

    public static final class InjectedSerializer extends GenericBase<Value> {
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
