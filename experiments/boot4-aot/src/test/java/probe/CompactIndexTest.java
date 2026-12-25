package probe;

import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.junit.jupiter.api.Test;
import org.springframework.aot.generate.ClassNameGenerator;
import org.springframework.aot.generate.DefaultGenerationContext;
import org.springframework.aot.generate.GeneratedFiles;
import org.springframework.aot.generate.InMemoryGeneratedFiles;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.javapoet.ClassName;

import java.lang.annotation.Annotation;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CompactIndexTest {
    @Test
    void deterministicOverlappingRootsExcludeUnrelatedTypes() throws Exception {
        String both = generate("probe.model");
        assertEquals(both, generate("probe.model"));
        assertTrue(both.contains("probe.model=probe.model.Letter,probe.model.extra.CompactMarker\n"));
        assertTrue(both.contains("probe.model.extra=probe.model.extra.CompactMarker\n"));
        assertFalse(both.contains("OutsideMarker"));
        assertFalse(generate("probe.model.extra").contains("probe.model.Letter"));
    }

    private static String generate(String root) throws Exception {
        var beans = new DefaultListableBeanFactory();
        var env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                "probe.indexed", true,
                "hazelcast.toolkit.compact.base-package", root,
                "hazelcast.toolkit.compact.base-packages[0]", "probe.model.extra")));
        beans.registerSingleton("environment", env);
        var files = new InMemoryGeneratedFiles();
        var context = new DefaultGenerationContext(new ClassNameGenerator(ClassName.get(CompactIndexTest.class)), files);
        new CompactIndex().processAheadOfTime(beans).applyTo(context, null);
        return files.getGeneratedFileContent(GeneratedFiles.Kind.RESOURCE, "META-INF/probe/compact-index.properties");
    }

    @Test
    void ordinaryJvmRespectsUserScanner() {
        var custom = new ClassScanner() {
            public Set<Class<?>> findAnnotated(String root, Class<? extends Annotation> type) {
                throw new AssertionError("Unexpected scan");
            }
            public <T> Set<Class<? extends T>> findSubTypes(String root, Class<T> type) {
                throw new AssertionError("Unexpected subtype lookup");
            }
        };
        var app = new SpringApplication(ClientApp.class);
        app.addInitializers(context -> context.getBeanFactory().registerSingleton("customScanner", custom));
        try (var context = app.run("--hazelcast.toolkit.instance.mode=none")) {
            assertSame(custom, context.getBean(ClassScanner.class));
            assertTrue(context.getBeansOfType(HzListenersAutoRegistrar.class).isEmpty());
        }
    }
}
