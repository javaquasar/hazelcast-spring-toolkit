package probe;

import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.EntryAddedListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.github.javaquasar.hazelcast.toolkit.springboot4.config.HazelcastToolkitAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.generate.ClassNameGenerator;
import org.springframework.aot.generate.DefaultGenerationContext;
import org.springframework.aot.generate.FileSystemGeneratedFiles;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.javapoet.ClassName;

import javax.tools.ToolProvider;
import java.io.File;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

public class ListenerIndexTest {
    @Test
    void generatedDefinitionSelectsItsOwnIndexBeforeInstantiation(@TempDir Path temp) throws Exception {
        var first = generate(temp.resolve("first"), "original", Map.of("probe.indexed", true));
        var second = generate(temp.resolve("second"), "renamed", Map.of("probe.indexed", true));
        var unselected = generate(temp.resolve("unselected"), "original", Map.of());
        assertEquals("client\n" + row("original"), Files.readString(first.index()));
        assertEquals("client\n" + row("renamed"), Files.readString(second.index()));
        assertFalse(Files.exists(unselected.index()));

        try (var a = first.start(); var b = second.start(); var c = unselected.start()) {
            assertEquals(sha256(first.index()), selection(a));
            assertEquals(sha256(second.index()), selection(b));
            assertNotEquals(selection(a), selection(b));
            assertNull(selection(c));
        }
    }

    @Test
    void generatesAlternateDescriptorWithoutRemovingEventsDefinition(@TempDir Path temp) throws Exception {
        var omitted = generate(temp, "events", Map.of("probe.indexed", true, "probe.omitListener", true),
                ClientApp.OtherEvents.class);
        assertEquals("client\notherEvents\t" + ClientApp.OtherEvents.class.getName()
                + "\tother-events\ttrue\tfalse\n", Files.readString(omitted.index()));
        try (var runtime = omitted.start()) {
            assertNotNull(runtime.getBean("events", Events.class));
            assertNotNull(runtime.getBean("otherEvents", ClientApp.OtherEvents.class));
            assertEquals(sha256(omitted.index()), selection(runtime));
        }
    }

    @Test
    void rejectsConcreteFactoryThatCanHideAnAnnotatedSubclass() {
        assertRejected(OpaqueConfiguration.class, "Indeterminate listener bean: opaque");
        assertEquals(0, OpaqueConfiguration.invocations.get());
    }

    @Test
    void rejectsInheritedAnnotationAndNonSingletonListener() {
        assertRejected(InheritedConfiguration.class, "Indeterminate listener bean: inherited");
        assertRejected(ScopedConfiguration.class, "Indeterminate listener bean: scoped");
    }

    @Test
    void rejectsAmbiguousClientsEvenIfOneIsNotSingleton() {
        assertRejected(AmbiguousConfiguration.class, "Expected one indexed singleton HazelcastInstance bean");
    }

    @Test
    void neverAcceptsWrongPayloadAsMissingDelivery() {
        assertEquals("Wrong listener event", assertThrows(IllegalStateException.class,
                () -> ClientApp.checkEvent("token", "stale:event")).getMessage());
    }

    @HzTopicListener(topic = "manual")
    static final class ManualTopic {}

    @Test
    void rejectsListenersRegisteredOutsideBeanDefinitions() {
        for (var listener : List.of(new Events(), new ManualTopic())) {
            try (var app = fixture("events", Map.of("probe.indexed", true))) {
                app.getBeanFactory().registerSingleton("manual", listener);
                app.refreshForAotProcessing(new RuntimeHints());
                assertEquals("Listener without a bean definition: manual", assertThrows(IllegalStateException.class,
                        () -> new ListenerIndex().processAheadOfTime(app.getBeanFactory())).getMessage());
            }
        }
    }

    @Test
    void rejectsUnrelatedDefinitionUnderRegistrarName() {
        try (var app = new GenericApplicationContext()) {
            app.registerBean(ListenerIndex.REGISTRAR, Object.class);
            assertThrows(IllegalStateException.class, () -> ListenerIndex.select(app.getBeanFactory(), "digest"));
            assertFalse(app.getBeanDefinition(ListenerIndex.REGISTRAR).hasAttribute(ListenerIndex.ATTRIBUTE));
        }
    }

    private static void assertRejected(Class<?> configuration, String message) {
        try (var app = fixture("events", Map.of("probe.indexed", true))) {
            app.register(configuration);
            app.refreshForAotProcessing(new RuntimeHints());
            var failure = assertThrows(IllegalStateException.class,
                    () -> new ListenerIndex().processAheadOfTime(app.getBeanFactory()));
            assertEquals(message, failure.getMessage());
        }
    }

    private static Generated generate(Path root, String name, Map<String, Object> properties,
                                      Class<?>... extraListeners) throws Exception {
        Path classes = Files.createDirectories(root.resolve("classes"));
        Path resources = Files.createDirectories(root.resolve("resources"));
        Path sources = Files.createDirectories(root.resolve("sources"));
        var files = new FileSystemGeneratedFiles(kind -> switch (kind) {
            case SOURCE -> sources;
            case RESOURCE -> resources;
            case CLASS -> classes;
        });
        var generation = new DefaultGenerationContext(new ClassNameGenerator(ClassName.get(ListenerIndexTest.class)),
                files);
        ClassName initializer;
        try (var app = fixture(name, properties)) {
            for (var listener : extraListeners) app.registerBean("otherEvents", listener);
            initializer = new ApplicationContextAotGenerator().processAheadOfTime(app, generation);
            generation.writeGeneratedContent();
            assertFalse(app.getBeanFactory().containsSingleton("client"), "Client created during AOT");
            assertFalse(app.getBeanFactory().containsSingleton(name), "Listener created during AOT");
            assertFalse(app.getBeanFactory().containsSingleton(ListenerIndex.REGISTRAR), "Registrar created during AOT");
        }

        var args = new ArrayList<>(List.of("--release", "17", "-classpath", compilerClasspath(classes),
                "-d", classes.toString()));
        try (var paths = Files.walk(sources)) {
            paths.filter(path -> path.toString().endsWith(".java")).map(Path::toString).forEach(args::add);
        }
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "Generated initializer test requires a JDK");
        assertEquals(0, compiler.run(null, null, null, args.toArray(String[]::new)), "Generated Java did not compile");
        return new Generated(initializer.reflectionName(), classes, resources);
    }

    private static AnnotationConfigApplicationContext fixture(String name, Map<String, Object> properties) {
        var app = new AnnotationConfigApplicationContext();
        app.getEnvironment().getPropertySources().addFirst(new MapPropertySource("generation", properties));
        app.register(Fixture.class, HazelcastToolkitAutoConfiguration.class);
        // Generated classes use a child loader here. The borrowed client needs neither of
        // the unrelated package-private factory methods (the smoke app uses one loader).
        app.addBeanFactoryPostProcessor(beans -> {
            beans.getBeanDefinition("hazelcastClientFactory").setLazyInit(true);
            beans.getBeanDefinition("hazelcastMemberFactory").setLazyInit(true);
        });
        app.registerBean(name, Events.class);
        app.registerAlias(name, "listenerAlias");
        return app;
    }

    private static String compilerClasspath(Path classes) throws Exception {
        var paths = new LinkedHashSet<String>();
        paths.add(classes.toString());
        for (var loader = ListenerIndexTest.class.getClassLoader(); loader != null; loader = loader.getParent()) {
            if (loader instanceof URLClassLoader urls) {
                for (var url : urls.getURLs()) {
                    if (url.getProtocol().equals("file")) paths.add(Path.of(url.toURI()).toString());
                }
            }
        }
        paths.addAll(Arrays.asList(System.getProperty("java.class.path").split(File.pathSeparator)));
        return String.join(File.pathSeparator, paths);
    }

    private record Generated(String initializer, Path classes, Path resources) {
        Path index() {
            return resources.resolve(ListenerIndex.RESOURCE);
        }

        GenericApplicationContext start() throws Exception {
            var loader = new URLClassLoader(new URL[]{classes.toUri().toURL(), resources.toUri().toURL()},
                    ListenerIndexTest.class.getClassLoader());
            var app = new GenericApplicationContext() {
                @Override
                protected void doClose() {
                    try {
                        super.doClose();
                    } finally {
                        try {
                            loader.close();
                        } catch (java.io.IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    }
                }
            };
            app.setClassLoader(loader);
            try {
                @SuppressWarnings("unchecked")
                var generated = (ApplicationContextInitializer<GenericApplicationContext>)
                        loader.loadClass(initializer).getConstructor().newInstance();
                generated.initialize(app);
                app.refresh();
                return app;
            } catch (Exception | Error failure) {
                app.close();
                throw failure;
            }
        }
    }

    private static String sha256(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    private static String row(String name) {
        return name + "\t" + Events.class.getName() + "\tevents\ttrue\tfalse\n";
    }

    private static Object selection(GenericApplicationContext app) {
        var registrar = app.getBean(ListenerIndex.REGISTRAR, HzListenersAutoRegistrar.class);
        assertEquals(1, registrar.registrationCounts().get("map"));
        return app.getBeanDefinition(ListenerIndex.REGISTRAR).getAttribute(ListenerIndex.ATTRIBUTE);
    }

    @Configuration(proxyBeanMethods = false)
    public static class Fixture {
        @Bean(destroyMethod = "")
        public static HazelcastInstance client() {
            var loader = Fixture.class.getClassLoader();
            var map = Proxy.newProxyInstance(loader, new Class<?>[]{IMap.class}, (proxy, method, args) ->
                    switch (method.getName()) {
                        case "addEntryListener" -> UUID.randomUUID();
                        case "removeEntryListener" -> true;
                        default -> throw new AssertionError(method);
                    });
            return (HazelcastInstance) Proxy.newProxyInstance(loader, new Class<?>[]{HazelcastInstance.class},
                    (proxy, method, args) -> {
                        if ("getMap".equals(method.getName())) return map;
                        throw new AssertionError(method);
                    });
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OpaqueConfiguration {
        private static final AtomicInteger invocations = new AtomicInteger();

        @Bean
        Base opaque() {
            invocations.incrementAndGet();
            return new Hidden();
        }
    }

    static class Base {}

    @HzIMapListener(map = "hidden")
    static class Hidden extends Base implements EntryAddedListener<String, String> {
        @Override
        public void entryAdded(EntryEvent<String, String> event) {}
    }

    @Configuration(proxyBeanMethods = false)
    static class InheritedConfiguration {
        @Bean
        Inherited inherited() { throw new AssertionError("AOT instantiated the inherited listener"); }
    }

    static final class Inherited extends Hidden {}

    @Configuration(proxyBeanMethods = false)
    static class ScopedConfiguration {
        @Bean
        @Scope("prototype")
        Events scoped() { throw new AssertionError("AOT instantiated the scoped listener"); }
    }

    @Configuration(proxyBeanMethods = false)
    static class AmbiguousConfiguration {
        @Bean
        @Scope("prototype")
        HazelcastInstance anotherClient() { throw new AssertionError("AOT instantiated the second client"); }
    }
}
