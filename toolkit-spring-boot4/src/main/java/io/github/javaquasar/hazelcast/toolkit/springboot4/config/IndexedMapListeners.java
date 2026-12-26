package io.github.javaquasar.hazelcast.toolkit.springboot4.config;

import com.hazelcast.core.EntryListener;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.listener.MapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzReliableTopicListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.util.ClassUtils;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** Private input to the existing registrar, only for the closed Boot 4 AOT experiment. */
final class IndexedMapListeners extends StaticListableBeanFactory {
    private static final String REGISTRAR = "hzListenersAutoRegistrar";
    private static final String SELECTION = "io.github.javaquasar.hazelcast.toolkit.listenerIndex.v1";
    private static final String RESOURCE = "META-INF/hazelcast-toolkit/listeners-v1.tsv";

    private final ConfigurableListableBeanFactory beans;
    private final HazelcastInstance client;
    private final String digest;

    static ListableBeanFactory select(ListableBeanFactory original, HazelcastInstance client) {
        ListableBeanFactory factory = original instanceof ConfigurableApplicationContext context
                ? context.getBeanFactory() : original;
        if (!(factory instanceof ConfigurableListableBeanFactory beans) || !beans.containsBeanDefinition(REGISTRAR)) {
            return original;
        }
        Object selection = beans.getBeanDefinition(REGISTRAR).getAttribute(SELECTION);
        if (selection == null) return original;
        if (!(selection instanceof String digest) || !digest.matches("[0-9a-f]{64}")) {
            throw new IllegalStateException("Invalid listener index selection");
        }
        return new IndexedMapListeners(beans, client, digest);
    }

    private IndexedMapListeners(ConfigurableListableBeanFactory beans, HazelcastInstance client, String digest) {
        this.beans = beans;
        this.client = client;
        this.digest = digest;
    }

    // Do not expose SingletonBeanRegistry: the ordinary registrar also searches it for proxies.
    @Override
    public Map<String, Object> getBeansWithAnnotation(Class<? extends Annotation> annotation) {
        if (annotation == HzTopicListener.class || annotation == HzReliableTopicListener.class) return Map.of();
        if (annotation != HzIMapListener.class) throw new IllegalArgumentException(annotation.getName());

        String[] lines = readIndex().split("\n", -1);
        if (lines.length < 3 || !lines[lines.length - 1].isEmpty() || lines[0].contains("\t")) {
            throw new IllegalStateException("Invalid listener index");
        }
        if (singleton(lines[0]) != client) {
            throw new IllegalStateException("Stale listener client: " + lines[0]);
        }

        // Resolve and validate the entire set before the registrar can add the first listener.
        var candidates = new LinkedHashMap<String, Object>();
        String previous = "";
        for (int i = 1; i < lines.length - 1; i++) {
            String[] fields = lines[i].split("\t", -1);
            String name = fields[0];
            if (fields.length != 5 || previous.compareTo(name) >= 0 || fields[2].isBlank()) {
                throw new IllegalStateException("Invalid listener index line " + (i + 1));
            }
            Object bean = singleton(name);
            Class<?> type = AopProxyUtils.ultimateTargetClass(bean);
            HzIMapListener metadata = type.getDeclaredAnnotation(HzIMapListener.class);
            if (!(bean instanceof MapListener || bean instanceof EntryListener<?, ?>)
                    || !type.getName().equals(fields[1]) || metadata == null
                    || !metadata.map().equals(fields[2])
                    || !Boolean.toString(metadata.includeValue()).equals(fields[3])
                    || !Boolean.toString(metadata.localOnly()).equals(fields[4])
                    || AnnotationUtils.findAnnotation(type, HzTopicListener.class) != null
                    || AnnotationUtils.findAnnotation(type, HzReliableTopicListener.class) != null) {
                throw new IllegalStateException("Stale listener descriptor: " + name);
            }
            candidates.put(name, bean);
            previous = name;
        }
        return candidates;
    }

    private Object singleton(String name) {
        if (name.isBlank() || !(beans.containsBeanDefinition(name) || beans.containsSingleton(name))
                || !beans.isSingleton(name)) {
            throw new IllegalStateException("Expected local listener index singleton: " + name);
        }
        return beans.getBean(name);
    }

    private String readIndex() {
        ClassLoader loader = beans.getBeanClassLoader();
        if (loader == null) loader = ClassUtils.getDefaultClassLoader();
        if (loader == null) throw new IllegalStateException("No listener index class loader");
        try {
            var resources = loader.getResources(RESOURCE);
            if (!resources.hasMoreElements()) throw new IllegalStateException("Missing listener index: " + RESOURCE);
            var resource = resources.nextElement();
            if (resources.hasMoreElements()) throw new IllegalStateException("Duplicate listener index: " + RESOURCE);
            try (var stream = resource.openStream()) {
                byte[] bytes = stream.readAllBytes();
                byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
                if (!digest.equals(HexFormat.of().formatHex(hash))) {
                    throw new IllegalStateException("Listener index digest mismatch");
                }
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            }
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot read listener index: " + RESOURCE, e);
        }
    }
}
