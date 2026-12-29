package catalog;

import catalog.model.Book;
import catalog.model.BookCodec;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.github.javaquasar.hazelcast.toolkit.springboot4.config.HazelcastToolkitAutoConfiguration;
import org.springframework.beans.factory.aot.BeanInstanceSupplier;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.InstantiationAwareBeanPostProcessor;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.logging.LogFile;
import org.springframework.boot.logging.LoggerGroups;
import org.springframework.boot.logging.logback.LogbackLoggingSystem;
import org.springframework.boot.logging.logback.LogbackLoggingSystemProperties;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.context.support.DelegatingMessageSource;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.Environment;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Private adapter between the recipe's generated initializer and the 0.42 starter. */
public final class CatalogSelection {
    static final String COMPACT_INDEX = "META-INF/catalog/compact-v1.tsv";
    static final String LISTENER_INDEX = "META-INF/hazelcast-toolkit/listeners-v1.tsv";
    static final String CLIENT = "hazelcastInstance";
    static final String FACTORY = "hazelcastClientFactory";
    static final String REGISTRAR = "hzListenersAutoRegistrar";
    static final String SCANNER = "catalogIndexedScanner";
    static final String CODEC = "bookCodec";
    static final String LISTENER = "catalogReady";
    private static final String ROOT = "catalog.model";
    private static final String SELECTION = "io.github.javaquasar.hazelcast.toolkit.listenerIndex.v1";
    private static final String VERIFIED = "catalog.indexVerified";

    private CatalogSelection() {
    }

    public static void install(GenericApplicationContext context, String compactDigest, String listenerDigest,
                               String... selectedNames) {
        Set<String> selected = Set.of(selectedNames);
        // Generated initializers can contribute this before the generated definitions exist.
        context.addBeanFactoryPostProcessor(beans -> {
            String compact = compactDescriptor(context.getEnvironment());
            requireWiring(beans, true);
            var definitions = new HashMap<String, BeanDefinition>();
            if (beans.getParentBeanFactory() != null) throw invalid("parent bean factory");
            for (String name : beans.getBeanDefinitionNames()) {
                if (!selected.contains(name)) throw invalid("unsupported bean definition " + name);
                var definition = beans.getBeanDefinition(name);
                if (!definition.isSingleton() || definition.isAbstract()) throw invalid(name);
                definitions.put(name, definition);
            }
            if (definitions.size() != selected.size()) throw invalid("missing generated bean definition");
            requireSingletons(context, beans, Map.of());
            var registrar = beans.getBeanDefinition(REGISTRAR);
            var scanner = beans.getBeanDefinition(SCANNER);
            if (registrar.hasAttribute(SELECTION) || scanner.hasAttribute(VERIFIED)) {
                throw invalid("duplicate selection");
            }
            var loader = beans.getBeanClassLoader();
            if (loader == null) throw invalid("no application class loader");
            verifyResource(loader, COMPACT_INDEX, compact, compactDigest);
            verifyResource(loader, LISTENER_INDEX, listenerDescriptor(), listenerDigest);
            registrar.setAttribute(SELECTION, listenerDigest);
            scanner.setAttribute(VERIFIED, Boolean.TRUE);
            // A later factory post-processor can still add beans after the index is selected.
            beans.addBeanPostProcessor(new InstantiationAwareBeanPostProcessor() {
                @Override
                public Object postProcessBeforeInstantiation(Class<?> type, String name) {
                    if (CLIENT.equals(name) || REGISTRAR.equals(name)) {
                        for (String current : beans.getBeanDefinitionNames()) {
                            var definition = beans.getBeanDefinition(current);
                            if (definitions.get(current) != definition || !definition.isSingleton()
                                    || definition.isAbstract()) {
                                throw invalid("unsupported bean definition " + current);
                            }
                        }
                        if (definitions.size() != beans.getBeanDefinitionCount()) {
                            throw invalid("removed bean definition after selection");
                        }
                        requireSingletons(context, beans, definitions);
                    }
                    return null;
                }
            });
        });
    }

    private static void requireSingletons(GenericApplicationContext context, ConfigurableListableBeanFactory beans,
                                          Map<String, BeanDefinition> definitions) {
        for (String name : beans.getSingletonNames()) {
            var definition = definitions.get(name);
            if (definition != null && beans.isCurrentlyInCreation(name)) continue;
            Object singleton = beans.getSingleton(name);
            if (definition != null) {
                Class<?> type = definition.getResolvableType().resolve();
                if (type != null && type.isInstance(singleton)) continue;
            } else if (singleton != null && infrastructureSingleton(context, name, singleton)) {
                continue;
            }
            throw invalid("unsupported singleton " + name);
        }
    }

    private static boolean infrastructureSingleton(GenericApplicationContext context, String name, Object singleton) {
        // Boot 4.0.0 and Spring 7.0.1 register these directly, not through generated definitions.
        return switch (name) {
            case "environment" -> singleton == context.getEnvironment();
            case "applicationStartup" -> singleton == context.getApplicationStartup();
            case "systemProperties" -> singleton == context.getEnvironment().getSystemProperties();
            case "systemEnvironment" -> singleton == context.getEnvironment().getSystemEnvironment();
            case "springApplicationArguments" -> singleton.getClass() == DefaultApplicationArguments.class;
            case "springBootBanner" -> singleton.getClass().getName()
                    .equals("org.springframework.boot.SpringApplicationBannerPrinter$PrintedBanner");
            case "autoConfigurationReport" -> singleton.getClass() == ConditionEvaluationReport.class;
            case "springBootLoggerGroups" -> singleton.getClass() == LoggerGroups.class;
            case "springBootLogFile" -> singleton.getClass() == LogFile.class;
            case "springBootLoggingSystem" -> singleton.getClass() == LogbackLoggingSystem.class;
            case "springBootLoggingSystemProperties" -> singleton.getClass() == LogbackLoggingSystemProperties.class;
            case "springBootLoggingLifecycle" -> singleton.getClass().getName()
                    .equals("org.springframework.boot.context.logging.LoggingApplicationListener$Lifecycle");
            case "org.springframework.boot.context.ContextIdApplicationContextInitializer$ContextId" ->
                    singleton.getClass().getName().equals(name);
            case "messageSource" -> singleton.getClass() == DelegatingMessageSource.class;
            case "applicationEventMulticaster" -> singleton.getClass() == SimpleApplicationEventMulticaster.class;
            default -> false;
        };
    }

    static void requireSelected(ConfigurableListableBeanFactory beans, boolean generated) {
        if (generated) {
            if (!beans.containsBeanDefinition(SCANNER) || !beans.containsBeanDefinition(REGISTRAR)
                    || !Boolean.TRUE.equals(beans.getBeanDefinition(SCANNER).getAttribute(VERIFIED))
                    || !beans.getBeanDefinition(REGISTRAR).hasAttribute(SELECTION)) {
                throw new IllegalStateException("CATALOG_INDEX_MISSING");
            }
        } else if (beans.containsBeanDefinition(SCANNER)) {
            throw invalid("indexed scanner outside generated startup");
        }
    }

    static void requireWiring(ConfigurableListableBeanFactory beans) {
        requireWiring(beans, false);
    }

    private static void requireWiring(ConfigurableListableBeanFactory beans, boolean generated) {
        requireBookCodec(beans, generated);
        requireOnly(beans, HazelcastInstance.class, CLIENT);
        requireOnly(beans, HazelcastClientFactory.class, FACTORY);
        requireOnly(beans, ClassScanner.class, SCANNER);
        requireOnly(beans, HzListenersAutoRegistrar.class, REGISTRAR);
        requireOnly(beans, HazelcastClientConfigCustomizer.class,
                "catalogClientRules", "hazelcastEnterpriseLicenseKeyCustomizer");
        requireDefinition(beans, CLIENT, HazelcastInstance.class, HazelcastToolkitAutoConfiguration.class, generated);
        requireDefinition(beans, FACTORY, HazelcastClientFactory.class, HazelcastToolkitAutoConfiguration.class, generated);
        requireDefinition(beans, REGISTRAR, HzListenersAutoRegistrar.class, HazelcastToolkitAutoConfiguration.class, generated);
        requireDefinition(beans, "hazelcastEnterpriseLicenseKeyCustomizer", HazelcastClientConfigCustomizer.class,
                HazelcastToolkitAutoConfiguration.class, generated);
        requireDefinition(beans, "catalogClientRules", HazelcastClientConfigCustomizer.class, CatalogClient.class, generated);
        requireDefinition(beans, SCANNER, IndexedScanner.class, CatalogClient.class, generated);
        requireDefinition(beans, LISTENER, CatalogReady.class, CatalogClient.class, generated);
    }

    private static void requireBookCodec(ConfigurableListableBeanFactory beans, boolean generated) {
        var candidates = beans.getBeanNamesForType(BookCodec.class, true, false);
        String types = ": " + Book.class.getName() + " requires " + BookCodec.class.getName();
        if (candidates.length > 1) throw new IllegalStateException("CATALOG_BOOK_CODEC_AMBIGUOUS" + types);
        if (candidates.length == 0 && !beans.containsLocalBean(CODEC)
                && beans.getBeanNamesForType(CompactSerializer.class, true, false).length == 0) {
            throw new IllegalStateException("CATALOG_BOOK_CODEC_MISSING" + types);
        }
        if (candidates.length == 0 || !CODEC.equals(candidates[0])
                || !matchesDefinition(beans, CODEC, BookCodec.class, CatalogClient.class, generated)) {
            throw new IllegalStateException("CATALOG_BOOK_CODEC_MISMATCH" + types);
        }
        requireOnly(beans, CompactSerializer.class, CODEC);
    }

    private static void requireOnly(ConfigurableListableBeanFactory beans, Class<?> type, String... names) {
        if (!Set.copyOf(Arrays.asList(beans.getBeanNamesForType(type, true, false))).equals(Set.of(names))) {
            throw invalid(type.getName());
        }
    }

    private static void requireDefinition(ConfigurableListableBeanFactory beans, String name, Class<?> type,
                                          Class<?> owner, boolean generated) {
        if (!matchesDefinition(beans, name, type, owner, generated)) throw invalid(name);
    }

    private static boolean matchesDefinition(ConfigurableListableBeanFactory beans, String name, Class<?> type,
                                             Class<?> owner, boolean generated) {
        if (!beans.containsBeanDefinition(name) || beans.containsSingleton(name) || beans.isFactoryBean(name)
                || beans.getType(name, false) != type) {
            return false;
        }
        var definition = beans.getMergedBeanDefinition(name);
        String factory = definition.getFactoryBeanName();
        return definition.isSingleton() && !definition.isAbstract() && factory != null
                && beans.containsBeanDefinition(factory) && beans.getType(factory, false) == owner
                && (!generated || definition instanceof AbstractBeanDefinition abstractDefinition
                && abstractDefinition.getInstanceSupplier() instanceof BeanInstanceSupplier<?>);
    }

    static String compactDescriptor(Environment environment) {
        var binder = Binder.get(environment);
        String prefix = "hazelcast.toolkit.compact.";
        var roots = new TreeSet<String>();
        binder.bind(prefix + "base-package", String.class).ifBound(value -> addRoot(roots, value));
        binder.bind(prefix + "base-packages", Bindable.listOf(String.class)).orElse(List.of())
                .forEach(value -> addRoot(roots, value));
        if (!roots.equals(Set.of(ROOT))
                || !"client".equalsIgnoreCase(binder.bind("hazelcast.toolkit.instance.mode", String.class).orElse("client"))
                || binder.bind("spring.main.lazy-initialization", Boolean.class).orElse(false)) {
            throw drift();
        }
        return "client\t" + CLIENT + "\n"
                + "codec\t" + CODEC + "\t" + BookCodec.class.getName() + "\n"
                + "compact\t" + Book.class.getName() + "\n"
                + "default-profiles\t" + profiles(environment.getDefaultProfiles()) + "\n"
                + "listener\t" + LISTENER + "\t" + CatalogReady.class.getName() + "\n"
                + "profiles\t" + profiles(environment.getActiveProfiles()) + "\n"
                + "roots\t" + ROOT + "\n";
    }

    static String listenerDescriptor() {
        return CLIENT + "\n" + LISTENER + "\t" + CatalogReady.class.getName() + "\t" + CatalogReady.MAP
                + "\ttrue\tfalse\n";
    }

    private static void addRoot(Set<String> roots, String root) {
        if (!root.isBlank()) roots.add(root.strip());
    }

    private static String profiles(String[] profiles) {
        return Arrays.stream(profiles).map(profile -> Base64.getEncoder().encodeToString(profile.getBytes(UTF_8)))
                .collect(Collectors.joining(","));
    }

    static void verifyResource(ClassLoader loader, String path, String content, String digest) {
        byte[] expected = content.getBytes(UTF_8);
        try {
            var resources = loader.getResources(path);
            if (!resources.hasMoreElements()) throw invalid("missing resource " + path);
            var resource = resources.nextElement();
            if (resources.hasMoreElements()) throw invalid("duplicate resource " + path);
            // Profile names can vary in length between generation and runtime.
            try (var stream = resource.openStream()) {
                byte[] bytes = stream.readAllBytes();
                if (!digest(bytes).equals(digest)) throw invalid("digest mismatch " + path);
                if (!Arrays.equals(bytes, expected)) {
                    if (path.equals(COMPACT_INDEX)) throw drift();
                    throw invalid("descriptor mismatch " + path);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("CATALOG_INDEX_INVALID: cannot read " + path, e);
        }
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static IllegalStateException invalid(String reason) {
        return new IllegalStateException("CATALOG_INDEX_INVALID: " + reason);
    }

    private static IllegalStateException drift() {
        return new IllegalStateException("CATALOG_INDEX_DRIFT");
    }

    static class IndexedScanner implements ClassScanner {
        @Override
        public Set<Class<?>> findAnnotated(String root, Class<? extends Annotation> annotation) {
            if (!ROOT.equals(root) || annotation != HzCompact.class) throw invalid("unsupported Compact scan");
            return Set.of(Book.class);
        }

        @Override
        public <T> Set<Class<? extends T>> findSubTypes(String root, Class<T> superType) {
            throw invalid("unsupported Compact subtype scan");
        }
    }
}
