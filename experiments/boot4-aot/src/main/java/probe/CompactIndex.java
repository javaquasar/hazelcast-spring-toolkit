package probe;

import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import org.springframework.aot.hint.ExecutableMode;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.util.ClassUtils;

import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.annotation.Annotation;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class CompactIndex implements BeanFactoryInitializationAotProcessor {
    interface IndexedScanner extends ClassScanner {}
    private static final String RESOURCE = "META-INF/probe/compact-index.properties";
    private static final String PREFIX = "hazelcast.toolkit.compact.";

    @Override
    public BeanFactoryInitializationAotContribution processAheadOfTime(ConfigurableListableBeanFactory factory) {
        var env = (Environment) factory.getSingleton(ConfigurableApplicationContext.ENVIRONMENT_BEAN_NAME);
        if (!env.getProperty("probe.indexed", Boolean.class, false)) {
            return null;
        }
        var loader = factory.getBeanClassLoader();
        var resources = new PathMatchingResourcePatternResolver(loader);
        var readers = MetadataReaderFactory.create(resources);
        var index = new StringBuilder("@profiles=").append(profiles(env)).append('\n');
        var roots = roots(env);
        index.append("@roots=").append(String.join(",", roots)).append('\n');
        var hinted = new LinkedHashSet<Class<?>>();
        for (String root : roots) {
            var names = new TreeSet<String>();
            try {
                for (var resource : resources.getResources("classpath*:" + root.replace('.', '/') + "/**/*.class")) {
                    var metadata = readers.getMetadataReader(resource).getAnnotationMetadata();
                    if (metadata.getClassName().startsWith(root + ".")
                            && metadata.hasAnnotation(HzCompact.class.getName())) {
                        names.add(metadata.getClassName());
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("Cannot discover Compact types under " + root, e);
            }
            index.append(root).append('=').append(String.join(",", names)).append('\n');
            for (String name : names) {
                var type = ClassUtils.resolveClassName(name, loader);
                hinted.add(type);
                hinted.add(type.getDeclaredAnnotation(HzCompact.class).serializer());
            }
        }
        return (generationContext, code) -> {
            generationContext.getGeneratedFiles().addResourceFile(RESOURCE, index.toString());
            var hints = generationContext.getRuntimeHints();
            hints.resources().registerPattern(RESOURCE);
            hints.reflection().registerType(HzCompact.class,
                    type -> type.withMethod("serializer", List.of(), ExecutableMode.INVOKE));
            hinted.forEach(type -> hints.reflection().registerType(type));
        };
    }

    public static ClassScanner scanner(Environment env) {
        var index = new Properties();
        try (var stream = CompactIndex.class.getResourceAsStream("/" + RESOURCE)) {
            if (stream == null) {
                throw new IllegalStateException("Missing Compact index: " + RESOURCE);
            }
            index.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalStateException("Cannot read Compact index: " + RESOURCE, e);
        }
        var roots = roots(env);
        if (!String.join(",", roots).equals(index.getProperty("@roots"))
                || !profiles(env).equals(index.getProperty("@profiles"))) {
            throw new IllegalStateException("Compact index does not match configured roots or profiles");
        }
        var candidates = new LinkedHashMap<String, Set<Class<?>>>();
        for (String root : roots) {
            String names = index.getProperty(root);
            if (names == null) {
                throw new IllegalStateException("Missing Compact index entry for " + root);
            }
            var types = new LinkedHashSet<Class<?>>();
            if (!names.isEmpty()) {
                for (String name : names.split(",", -1)) {
                    if (Boolean.getBoolean("probe.omitCompact") && name.equals("probe.model.Letter")) continue;
                    if (!name.startsWith(root + ".")) {
                        throw new IllegalStateException("Out-of-scope Compact index entry: " + name);
                    }
                    types.add(ClassUtils.resolveClassName(name, CompactIndex.class.getClassLoader()));
                }
            }
            candidates.put(root, Collections.unmodifiableSet(types));
        }
        return new IndexedScanner() {
            @Override
            public Set<Class<?>> findAnnotated(String root, Class<? extends Annotation> annotation) {
                if (annotation != HzCompact.class || !candidates.containsKey(root)) {
                    throw new IllegalArgumentException("Unsupported Compact scan: " + root + " / " + annotation);
                }
                return candidates.get(root);
            }

            @Override
            public <T> Set<Class<? extends T>> findSubTypes(String root, Class<T> superType) {
                throw new IllegalArgumentException("Unsupported Compact subtype scan: " + root + " / " + superType);
            }
        };
    }

    private static Set<String> roots(Environment env) {
        var binder = Binder.get(env);
        return Stream.concat(
                        Stream.ofNullable(binder.bind(PREFIX + "base-package", String.class).orElse(null)),
                        binder.bind(PREFIX + "base-packages", Bindable.listOf(String.class)).orElse(List.of()).stream())
                .map(String::strip).filter(root -> !root.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static String profiles(Environment env) {
        return profileList(env.getActiveProfiles()) + ":" + profileList(env.getDefaultProfiles());
    }

    private static String profileList(String[] profiles) {
        return Arrays.stream(profiles).map(profile -> Base64.getEncoder()
                .encodeToString(profile.getBytes(StandardCharsets.UTF_8))).collect(Collectors.joining(","));
    }
}
