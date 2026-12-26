package probe;

import com.hazelcast.core.EntryListener;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.listener.MapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzReliableTopicListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.github.javaquasar.hazelcast.toolkit.springboot4.config.HazelcastToolkitAutoConfiguration;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;

import java.lang.reflect.Modifier;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;

public class ListenerIndex implements BeanFactoryInitializationAotProcessor {
    static final String REGISTRAR = "hzListenersAutoRegistrar";
    static final String ATTRIBUTE = "io.github.javaquasar.hazelcast.toolkit.listenerIndex.v1";
    static final String RESOURCE = "META-INF/hazelcast-toolkit/listeners-v1.tsv";

    @Override
    public BeanFactoryInitializationAotContribution processAheadOfTime(ConfigurableListableBeanFactory beans) {
        var env = (Environment) beans.getSingleton(ConfigurableApplicationContext.ENVIRONMENT_BEAN_NAME);
        if (env == null || !env.getProperty("probe.indexed", Boolean.class, false)) return null;

        String[] clients = beans.getBeanNamesForType(HazelcastInstance.class, true, false);
        if (clients.length != 1 || !beans.containsBeanDefinition(clients[0])
                || !beans.getMergedBeanDefinition(clients[0]).isSingleton() || beans.isFactoryBean(clients[0])) {
            throw new IllegalStateException("Expected one indexed singleton HazelcastInstance bean");
        }
        requireRegistrar(beans);
        for (String name : beans.getSingletonNames()) {
            if (beans.containsBeanDefinition(name)) continue;
            Object singleton = beans.getSingleton(name);
            if (singleton == null) continue;
            Class<?> type = AopProxyUtils.ultimateTargetClass(singleton);
            if (AnnotationUtils.findAnnotation(type, HzIMapListener.class) != null || hasTopic(type)) {
                throw new IllegalStateException("Listener without a bean definition: " + name);
            }
        }
        boolean omitEvents = env.getProperty("probe.omitListener", Boolean.class, false);
        var targetTypes = new ArrayList<Class<?>>();
        var descriptor = new StringBuilder(field(clients[0])).append('\n');
        for (String name : Arrays.stream(beans.getBeanDefinitionNames()).sorted().toList()) {
            Class<?> type = beans.getType(name, false);
            HzIMapListener annotation = type == null ? null : AnnotationUtils.findAnnotation(type, HzIMapListener.class);
            if (type != null && hasTopic(type)) {
                throw new IllegalStateException("Topic listener is outside the probe: " + name);
            }
            if (annotation == null) {
                if (!name.equals(clients[0]) && (opaqueFactory(beans, name, type)
                        || (listenerType(type) && !Modifier.isFinal(type.getModifiers())))) {
                    throw indeterminate(name);
                }
                continue;
            }
            var definition = beans.getMergedBeanDefinition(name);
            if (!definition.isSingleton() || definition.isAbstract() || type.isInterface()
                    || Modifier.isAbstract(type.getModifiers()) || type.getDeclaredAnnotation(HzIMapListener.class) == null
                    || !listenerType(type) || beans.isFactoryBean(name)) {
                throw indeterminate(name);
            }
            if (omitEvents && name.equals("events") && type == Events.class) continue;
            targetTypes.add(type);
            descriptor.append(field(name)).append('\t').append(type.getName()).append('\t')
                    .append(field(annotation.map())).append('\t').append(annotation.includeValue())
                    .append('\t').append(annotation.localOnly()).append('\n');
        }
        if (targetTypes.isEmpty()) throw new IllegalStateException("No indexed map listeners");
        String content = descriptor.toString();
        String digest = digest(content.getBytes(UTF_8));
        return (context, code) -> {
            context.getGeneratedFiles().addResourceFile(RESOURCE, content);
            var hints = context.getRuntimeHints();
            hints.resources().registerPattern(RESOURCE);
            hints.reflection().registerType(HzIMapListener.class, MemberCategory.INVOKE_DECLARED_METHODS);
            targetTypes.forEach(type -> hints.reflection().registerType(type));
            var initializer = code.getMethods().add("selectListenerIndex", method -> method
                    .addModifiers(javax.lang.model.element.Modifier.PRIVATE, javax.lang.model.element.Modifier.STATIC)
                    .addParameter(ResourceLoader.class, "context")
                    .addStatement("(($T) context).addBeanFactoryPostProcessor(beans -> $T.select(beans, $S))",
                            GenericApplicationContext.class, ListenerIndex.class, digest));
            code.addInitializer(initializer.toMethodReference());
        };
    }

    private static void requireRegistrar(ConfigurableListableBeanFactory beans) {
        String owner = beans.getBeanDefinition(REGISTRAR).getFactoryBeanName();
        if (owner == null || beans.getType(owner, false) != HazelcastToolkitAutoConfiguration.class
                || beans.getType(REGISTRAR, false) != HzListenersAutoRegistrar.class) {
            throw new IllegalStateException("Expected toolkit registrar definition: " + REGISTRAR);
        }
    }

    // Called only by generated code. Defer until all initializer contributions have registered definitions.
    public static void select(ConfigurableListableBeanFactory beans, String digest) {
        requireRegistrar(beans);
        var definition = beans.getBeanDefinition(REGISTRAR);
        if (definition.hasAttribute(ATTRIBUTE) || beans.containsSingleton(REGISTRAR)) {
            throw new IllegalStateException("Listener index selection is already set or too late");
        }
        definition.setAttribute(ATTRIBUTE, digest);
    }

    private static boolean opaqueFactory(ConfigurableListableBeanFactory beans, String name, Class<?> type) {
        var definition = beans.getBeanDefinition(name);
        if (definition.getRole() == BeanDefinition.ROLE_INFRASTRUCTURE
                && name.startsWith("org.springframework.") && type != null
                && type.getName().startsWith("org.springframework.")) return false;
        // Boot registers this supplier directly, without annotated factory method metadata.
        if (type == CachingMetadataReaderFactory.class
                && name.equals("org.springframework.boot.autoconfigure.internalCachingMetadataReaderFactory")) return false;
        if (definition instanceof AnnotatedBeanDefinition annotated && annotated.getFactoryMethodMetadata() != null) {
            var method = annotated.getFactoryMethodMetadata();
            String owner = method.getDeclaringClassName();
            if (owner.startsWith("org.springframework.")
                    || owner.startsWith("io.github.javaquasar.hazelcast.toolkit.springboot4.")) return false;
            if (owner.equals(ClientApp.class.getName()) && switch (method.getMethodName()) {
                case "indexedScanner", "discoveryGuard", "clientRules" -> true;
                default -> false;
            }) return false;
        }
        if (beans.isFactoryBean(name)) return true;
        boolean factory = definition.getFactoryMethodName() != null
                || (definition instanceof AbstractBeanDefinition abstractDefinition
                && abstractDefinition.getInstanceSupplier() != null);
        return (factory || type == null) && (type == null || !Modifier.isFinal(type.getModifiers()));
    }

    private static boolean listenerType(Class<?> type) {
        return type != null && (MapListener.class.isAssignableFrom(type) || EntryListener.class.isAssignableFrom(type));
    }

    private static boolean hasTopic(Class<?> type) {
        return AnnotationUtils.findAnnotation(type, HzTopicListener.class) != null
                || AnnotationUtils.findAnnotation(type, HzReliableTopicListener.class) != null;
    }

    private static IllegalStateException indeterminate(String name) {
        return new IllegalStateException("Indeterminate listener bean: " + name);
    }

    private static String field(String value) {
        if (value.isBlank() || value.indexOf('\t') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw new IllegalStateException("Invalid listener index field");
        }
        return value;
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
