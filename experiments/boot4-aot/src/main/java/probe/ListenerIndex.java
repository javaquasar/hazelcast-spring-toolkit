package probe;

import com.hazelcast.core.EntryListener;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.listener.MapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzReliableTopicListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.DestructionAwareBeanPostProcessor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;

public class ListenerIndex implements BeanFactoryInitializationAotProcessor {
    private static final String REGISTRAR = "hzListenersAutoRegistrar";
    private static final String RESOURCE = "META-INF/probe/listeners.tsv";

    @Override
    public BeanFactoryInitializationAotContribution processAheadOfTime(ConfigurableListableBeanFactory beans) {
        var env = (Environment) beans.getSingleton(ConfigurableApplicationContext.ENVIRONMENT_BEAN_NAME);
        if (env == null || !env.getProperty("probe.indexed", Boolean.class, false)) return null;

        String[] clients = beans.getBeanNamesForType(HazelcastInstance.class, false, false);
        if (clients.length != 1) throw new IllegalStateException("Expected one indexed HazelcastInstance bean");
        var targetTypes = new ArrayList<Class<?>>();
        var descriptor = new StringBuilder(field(clients[0])).append('\n');
        for (String name : Arrays.stream(beans.getBeanDefinitionNames()).sorted().toList()) {
            Class<?> type = beans.getType(name, false);
            HzIMapListener annotation = type == null ? null : AnnotationUtils.findAnnotation(type, HzIMapListener.class);
            if (type != null && hasTopic(type)) {
                throw new IllegalStateException("Topic listener is outside the probe: " + name);
            }
            if (type == null || type == Object.class || type.isInterface() || Modifier.isAbstract(type.getModifiers())) {
                if (annotation != null || listenerType(type) || opaqueProbeFactory(beans, name, type)) {
                    throw indeterminate(name);
                }
            } else if (annotation != null) {
                if (!beans.isSingleton(name) || type.getDeclaredAnnotation(HzIMapListener.class) == null) {
                    throw indeterminate(name);
                }
                targetTypes.add(type);
                descriptor.append(field(name)).append('\t').append(type.getName()).append('\t')
                        .append(field(annotation.map())).append('\t').append(annotation.includeValue())
                        .append('\t').append(annotation.localOnly()).append('\n');
            } else if (listenerType(type) && !Modifier.isFinal(type.getModifiers())) {
                throw indeterminate(name);
            }
        }
        if (targetTypes.isEmpty()) throw new IllegalStateException("No indexed map listeners");
        String content = descriptor.toString();
        return (context, code) -> {
            context.getGeneratedFiles().addResourceFile(RESOURCE, content);
            var hints = context.getRuntimeHints();
            hints.resources().registerPattern(RESOURCE);
            hints.proxies().registerJdkProxy(ListableBeanFactory.class);
            hints.reflection().registerType(HzIMapListener.class, MemberCategory.INVOKE_DECLARED_METHODS);
            targetTypes.forEach(type -> hints.reflection().registerType(type));
        };
    }

    private static boolean opaqueProbeFactory(ConfigurableListableBeanFactory beans, String name, Class<?> type) {
        // These are the fixture's known infrastructure contracts, not possible listener declarations.
        if (type == HazelcastClientConfigCustomizer.class || type == ClassScanner.class
                || type == BeanPostProcessor.class) return false;
        return beans.getBeanDefinition(name) instanceof AnnotatedBeanDefinition definition
                && definition.getFactoryMethodMetadata() != null
                && definition.getFactoryMethodMetadata().getDeclaringClassName().startsWith("probe.");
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
        if (value.indexOf('\t') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw new IllegalStateException("Invalid listener index field");
        }
        return value;
    }

    static BeanPostProcessor adapter(ListableBeanFactory beans) {
        return new DestructionAwareBeanPostProcessor() {
            private volatile Object original;
            private HzListenersAutoRegistrar replacement;

            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                if (!REGISTRAR.equals(name) || bean.getClass() != HzListenersAutoRegistrar.class) return bean;
                var index = readIndex(beans);
                var client = beans.getBean(index.client(), HazelcastInstance.class);
                List<Entry> entries = Boolean.getBoolean("probe.omitListener") ? List.of() : index.entries();
                replacement = new IndexedRegistrar(client, indexedView(beans, entries));
                original = bean;
                return replacement;
            }

            @Override
            public boolean requiresDestruction(Object bean) {
                return bean == original;
            }

            @Override
            public void postProcessBeforeDestruction(Object bean, String name) {
                // Spring registers the raw registrar for destruction, not its exposed replacement.
                if (REGISTRAR.equals(name) && bean == original) replacement.destroy();
            }
        };
    }

    static final class IndexedRegistrar extends HzListenersAutoRegistrar {
        private IndexedRegistrar(HazelcastInstance client, ListableBeanFactory view) {
            super(client, view);
        }
    }

    private static Index readIndex(ListableBeanFactory beans) {
        ClassLoader loader = beans instanceof ConfigurableBeanFactory factory ? factory.getBeanClassLoader()
                : ListenerIndex.class.getClassLoader();
        var resource = new ClassPathResource(RESOURCE, loader);
        if (!resource.exists()) throw new IllegalStateException("Missing listener index: " + RESOURCE);
        try (var reader = new BufferedReader(new InputStreamReader(resource.getInputStream(), UTF_8))) {
            String client = reader.readLine();
            var entries = new ArrayList<Entry>();
            for (String row; (row = reader.readLine()) != null; ) {
                String[] parts = row.split("\t", -1);
                if (parts.length != 5 || parts[0].isBlank() || parts[1].isBlank()
                        || !isBoolean(parts[3]) || !isBoolean(parts[4])) throw invalidIndex();
                entries.add(new Entry(parts[0], parts[1], parts[2], Boolean.parseBoolean(parts[3]),
                        Boolean.parseBoolean(parts[4])));
            }
            if (client == null || client.isBlank() || entries.isEmpty()) throw invalidIndex();
            return new Index(client, List.copyOf(entries));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read listener index: " + RESOURCE, e);
        }
    }

    private static boolean isBoolean(String value) {
        return "true".equals(value) || "false".equals(value);
    }

    private static IllegalStateException invalidIndex() {
        return new IllegalStateException("Invalid listener index: " + RESOURCE);
    }

    private static ListableBeanFactory indexedView(ListableBeanFactory beans, List<Entry> entries) {
        // Expose only ListableBeanFactory, not SingletonBeanRegistry, and never forward discovery.
        return (ListableBeanFactory) Proxy.newProxyInstance(ListableBeanFactory.class.getClassLoader(),
                new Class<?>[]{ListableBeanFactory.class}, (proxy, method, args) -> {
                    if ("getBeansWithAnnotation".equals(method.getName())) {
                        if (args[0] == HzIMapListener.class) {
                            var candidates = new LinkedHashMap<String, Object>();
                            entries.forEach(entry -> candidates.put(entry.name(), entry.resolve(beans)));
                            return candidates;
                        }
                        if (args[0] == HzTopicListener.class || args[0] == HzReliableTopicListener.class) return Map.of();
                    }
                    throw new UnsupportedOperationException("Listener discovery forbidden: " + method.getName());
                });
    }

    private record Index(String client, List<Entry> entries) {}

    private record Entry(String name, String type, String map, boolean includeValue, boolean localOnly) {
        Object resolve(ListableBeanFactory beans) {
            Object bean;
            try {
                bean = beans.getBean(name);
            } catch (BeansException e) {
                throw new IllegalStateException("Stale listener descriptor: " + name, e);
            }
            Class<?> target = AopProxyUtils.ultimateTargetClass(bean);
            HzIMapListener annotation = AnnotationUtils.findAnnotation(target, HzIMapListener.class);
            if (!type.equals(target.getName()) || annotation == null || !map.equals(annotation.map())
                    || includeValue != annotation.includeValue() || localOnly != annotation.localOnly()
                    || hasTopic(target)) {
                throw new IllegalStateException("Stale listener descriptor: " + name);
            }
            return bean;
        }
    }
}
