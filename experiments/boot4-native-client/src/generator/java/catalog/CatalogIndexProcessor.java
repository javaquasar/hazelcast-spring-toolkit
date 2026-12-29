package catalog;

import catalog.model.Book;
import catalog.model.BookCodec;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzReliableTopicListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import org.springframework.aot.hint.ExecutableMode;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.javapoet.CodeBlock;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.validation.beanvalidation.MethodValidationExcludeFilter;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;

import javax.lang.model.element.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static catalog.CatalogSelection.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Build-only processor for the closed catalog application manifest. */
public final class CatalogIndexProcessor implements BeanFactoryInitializationAotProcessor {
    private static final String APP = CatalogClient.class.getName();
    private static final String TOOLKIT = "io.github.javaquasar.hazelcast.toolkit.springboot4.config.";
    private static final String VALIDATION_FILTER =
            "org.springframework.boot.context.properties.EnableConfigurationPropertiesRegistrar.methodValidationExcludeFilter";
    // Spring 7.0.1 and Boot 4.0.0 use these to prepare, but do not emit, the catalog bean factory.
    private static final Set<String> PREPARATION_ONLY = Set.of(
            "org.springframework.boot.autoconfigure.internalCachingMetadataReaderFactory",
            "org.springframework.context.annotation.internalAutowiredAnnotationProcessor",
            "org.springframework.context.annotation.internalCommonAnnotationProcessor",
            "org.springframework.context.annotation.internalConfigurationAnnotationProcessor");
    private static final Map<String, String> APP_METHODS = Map.of(
            CODEC, "bookCodec", LISTENER, "catalogReady", SCANNER, "catalogIndexedScanner",
            "catalogSelectionGuard", "catalogSelectionGuard", "catalogClientRules", "catalogClientRules");
    private static final Map<String, String> TOOLKIT_METHODS = Map.of(
            CLIENT, "hazelcastInstance", FACTORY, "managedClientFactory", REGISTRAR, "hzListenersAutoRegistrar");

    @Override
    public BeanFactoryInitializationAotContribution processAheadOfTime(ConfigurableListableBeanFactory beans) {
        if (!Boolean.getBoolean("catalog.indexed")) return null;
        if (!Boolean.getBoolean("catalog.processing")) throw invalid("processing flag is required");
        var env = (Environment) beans.getSingleton(ConfigurableApplicationContext.ENVIRONMENT_BEAN_NAME);
        String compact = compactDescriptor(env);
        requireWiring(beans);
        requireManifest(beans);

        var listener = CatalogReady.class.getDeclaredAnnotation(HzIMapListener.class);
        var serializer = Book.class.getDeclaredAnnotation(HzCompact.class);
        if (listener == null || !CatalogReady.MAP.equals(listener.map()) || !listener.includeValue()
                || listener.localOnly() || CatalogReady.class.isAnnotationPresent(HzTopicListener.class)
                || CatalogReady.class.isAnnotationPresent(HzReliableTopicListener.class)
                || serializer == null || serializer.serializer() != BookCodec.class) {
            throw invalid("application annotations differ from the manifest");
        }
        String listeners = listenerDescriptor();
        String compactDigest = digest(compact.getBytes(UTF_8));
        String listenersDigest = digest(listeners.getBytes(UTF_8));
        var selectedNames = CodeBlock.join(Arrays.stream(beans.getBeanDefinitionNames())
                .filter(name -> !PREPARATION_ONLY.contains(name)).sorted()
                .map(name -> CodeBlock.of("$S", name)).toList(), ",\n");
        return (generation, code) -> {
            generation.getGeneratedFiles().addResourceFile(COMPACT_INDEX, compact);
            generation.getGeneratedFiles().addResourceFile(LISTENER_INDEX, listeners);
            var hints = generation.getRuntimeHints();
            hints.resources().registerPattern(COMPACT_INDEX).registerPattern(LISTENER_INDEX);
            hints.reflection().registerType(HzCompact.class,
                    type -> type.withMethod("serializer", List.of(), ExecutableMode.INVOKE));
            hints.reflection().registerType(HzIMapListener.class, MemberCategory.INVOKE_DECLARED_METHODS);
            hints.reflection().registerType(Book.class).registerType(BookCodec.class).registerType(CatalogReady.class);
            var initializer = code.getMethods().add("installCatalogIndex", method -> method
                    .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                    .addParameter(ResourceLoader.class, "context")
                    .addStatement("$T.install(($T) context, $S, $S,\n$L)", CatalogSelection.class,
                            GenericApplicationContext.class, compactDigest, listenersDigest, selectedNames));
            code.addInitializer(initializer.toMethodReference());
        };
    }

    static void requireManifest(ConfigurableListableBeanFactory beans) {
        if (beans.getParentBeanFactory() != null) throw invalid("parent bean factory");
        for (String name : beans.getBeanDefinitionNames()) {
            var definition = beans.getBeanDefinition(name);
            if (!definition.isSingleton() || definition.isAbstract()) throw invalid(name);
            if (isBootValidationFilter(name, definition)) continue;
            if (definition instanceof AnnotatedBeanDefinition annotated && annotated.getFactoryMethodMetadata() != null) {
                var method = annotated.getFactoryMethodMetadata();
                String owner = method.getDeclaringClassName();
                String expected = APP_METHODS.get(name);
                if (expected != null) {
                    if (APP.equals(owner) && expected.equals(method.getMethodName())) continue;
                } else if (trusted(owner) && (!TOOLKIT_METHODS.containsKey(name)
                        || TOOLKIT_METHODS.get(name).equals(method.getMethodName()))) {
                    continue;
                }
            } else if (definition.getFactoryMethodName() == null) {
                String type = definition.getBeanClassName();
                if ("catalogClient".equals(name) && APP.equals(type)) continue;
                if (type != null && trusted(type)) continue;
                // Spring's programmatic infrastructure definitions can have only a target type.
                Class<?> resolved = beans.getType(name, false);
                if (name.startsWith("org.springframework.") && resolved != null && trusted(resolved.getName())) continue;
            }
            throw invalid("unsupported bean definition " + name + " [class=" + definition.getBeanClassName()
                    + ", factoryBean=" + definition.getFactoryBeanName() + ", factoryMethod="
                    + definition.getFactoryMethodName() + ", role=" + definition.getRole() + "]");
        }
        for (String name : beans.getSingletonNames()) {
            if (beans.containsBeanDefinition(name) || name.startsWith("org.springframework.")
                    || Set.of("environment", "systemProperties", "systemEnvironment", "applicationStartup",
                            "springApplicationArguments", "springBootBanner", "autoConfigurationReport",
                            "springBootLoggerGroups", "springBootLoggingSystem", "springBootLoggingLifecycle",
                            "springBootLoggingSystemProperties").contains(name)) {
                continue;
            }
            throw invalid("unsupported singleton " + name);
        }
    }

    static boolean isBootValidationFilter(String name, BeanDefinition definition) {
        // Boot 4.0.0 registers this static factory directly, without @Bean metadata.
        if (!VALIDATION_FILTER.equals(name) || definition.getRole() != BeanDefinition.ROLE_INFRASTRUCTURE
                || !MethodValidationExcludeFilter.class.getName().equals(definition.getBeanClassName())
                || !"byAnnotation".equals(definition.getFactoryMethodName()) || definition.getFactoryBeanName() != null) {
            return false;
        }
        var args = definition.getConstructorArgumentValues();
        var annotation = args.getIndexedArgumentValues().get(0);
        return args.getArgumentCount() == 1 && annotation != null
                && annotation.getValue() == ConfigurationProperties.class;
    }

    private static boolean trusted(String type) {
        return type.startsWith("org.springframework.") || type.startsWith(TOOLKIT);
    }
}
