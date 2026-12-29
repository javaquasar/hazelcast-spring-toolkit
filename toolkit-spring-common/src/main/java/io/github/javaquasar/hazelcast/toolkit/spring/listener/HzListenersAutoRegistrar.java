package io.github.javaquasar.hazelcast.toolkit.spring.listener;

import com.hazelcast.core.EntryListener;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.MapListener;
import com.hazelcast.topic.ITopic;
import com.hazelcast.topic.MessageListener;
import com.hazelcast.topic.ReliableMessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzReliableTopicListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.annotation.AnnotationUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.Predicate;

/**
 * Registers annotated map and topic listeners after Spring initializes its singletons.
 * Annotations are read from target classes, but Hazelcast receives the original Spring beans.
 * Only registrations owned by this registrar are removed on startup failure or shutdown.
 *
 * @see HzIMapListener
 * @see HzTopicListener
 * @see HzReliableTopicListener
 * @since 0.1.0
 */
public class HzListenersAutoRegistrar implements SmartInitializingSingleton, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(HzListenersAutoRegistrar.class);

    private final HazelcastInstance hazelcastInstance;
    private final ListableBeanFactory beanFactory;
    private final Map<RegistrationKey, Registration> registrations = new LinkedHashMap<>();
    private final AtomicIntegerArray counts = new AtomicIntegerArray(Kind.values().length);
    // One lifecycle operation owns registrations at a time. Never hold a monitor across Hazelcast callbacks.
    private boolean busy;
    private volatile boolean destroyed;
    private boolean destructionStarted;

    public HzListenersAutoRegistrar(HazelcastInstance hazelcastInstance,
                                    ListableBeanFactory beanFactory) {
        this.hazelcastInstance = hazelcastInstance;
        this.beanFactory = beanFactory;
    }

    @Override
    public void afterSingletonsInstantiated() {
        synchronized (this) {
            if (busy || destroyed) {
                return;
            }
            busy = true;
        }
        try {
            discoverCandidates().forEach(this::registerBean);
        } catch (RuntimeException | Error failure) {
            removeOwnedRegistrations(failure, false);
            throw failure;
        } finally {
            boolean destroyPending;
            synchronized (this) {
                destroyPending = destroyed;
                if (!destroyPending) {
                    busy = false;
                }
            }
            if (destroyPending) {
                // Keep ownership through deferred destruction so another caller cannot start a second pass.
                destroyOwnedRegistrations();
            }
        }
    }

    private Map<String, Object> discoverCandidates() {
        Map<String, Object> candidates = new LinkedHashMap<>();
        candidates.putAll(beanFactory.getBeansWithAnnotation(HzIMapListener.class));
        candidates.putAll(beanFactory.getBeansWithAnnotation(HzTopicListener.class));
        candidates.putAll(beanFactory.getBeansWithAnnotation(HzReliableTopicListener.class));
        Object factory = beanFactory instanceof ConfigurableApplicationContext context
                ? context.getBeanFactory() : beanFactory;
        if (factory instanceof SingletonBeanRegistry singletons) {
            // Interface-returning factory methods can hide the annotated target behind a JDK proxy.
            for (String beanName : singletons.getSingletonNames()) {
                Object bean = singletons.getSingleton(beanName);
                if (bean instanceof MessageListener<?> || AopUtils.isAopProxy(bean)) {
                    candidates.putIfAbsent(beanName, bean);
                }
            }
        }
        return candidates;
    }

    private void registerBean(String beanName, Object bean) {
        if (destroyed) {
            return;
        }
        Class<?> targetClass = AopProxyUtils.ultimateTargetClass(bean);
        HzIMapListener mapMeta = AnnotationUtils.findAnnotation(targetClass, HzIMapListener.class);
        if (mapMeta != null) {
            if (!(bean instanceof MapListener) && !(bean instanceof EntryListener<?, ?>)) {
                throw invalidListener(beanName, targetClass, "HzIMapListener", "MapListener or EntryListener");
            }
            RegistrationKey key = new RegistrationKey(Kind.MAP, mapMeta.map(), bean);
            if (!destroyed && !registrations.containsKey(key)) {
                IMap<Object, Object> map = hazelcastInstance.getMap(key.name());
                if (!destroyed) {
                    remember(key, registerMapListener(map, bean, mapMeta), map::removeEntryListener);
                }
            }
        }

        HzTopicListener topicMeta = AnnotationUtils.findAnnotation(targetClass, HzTopicListener.class);
        if (topicMeta != null) {
            if (!(bean instanceof MessageListener<?> listener)) {
                throw invalidListener(beanName, targetClass, "HzTopicListener", "MessageListener");
            }
            registerTopic(Kind.TOPIC, topicName(topicMeta.topic(), beanName, "HzTopicListener"), listener);
        }

        HzReliableTopicListener reliableMeta = AnnotationUtils.findAnnotation(targetClass, HzReliableTopicListener.class);
        if (reliableMeta != null) {
            if (!(bean instanceof ReliableMessageListener<?> listener)) {
                throw invalidListener(beanName, targetClass, "HzReliableTopicListener", "ReliableMessageListener");
            }
            registerTopic(Kind.RELIABLE_TOPIC,
                    topicName(reliableMeta.topic(), beanName, "HzReliableTopicListener"), listener);
        }
    }

    private static IllegalStateException invalidListener(String beanName, Class<?> targetClass,
                                                          String annotation, String listenerType) {
        return new IllegalStateException("@%s bean '%s' (%s) must expose %s"
                .formatted(annotation, beanName, targetClass.getName(), listenerType));
    }

    private static String topicName(String value, String beanName, String annotation) {
        String topic = value.trim();
        if (topic.isBlank() || topic.contains("${") || topic.contains("#{")) {
            throw new IllegalStateException("@%s bean '%s' must declare a nonblank literal topic name"
                    .formatted(annotation, beanName));
        }
        return topic;
    }

    private <E> void registerTopic(Kind kind, String name, MessageListener<E> listener) {
        RegistrationKey key = new RegistrationKey(kind, name, listener);
        if (!destroyed && !registrations.containsKey(key)) {
            ITopic<E> topic = kind == Kind.RELIABLE_TOPIC
                    ? hazelcastInstance.getReliableTopic(name) : hazelcastInstance.getTopic(name);
            if (!destroyed) {
                remember(key, topic.addMessageListener(listener), topic::removeMessageListener);
            }
        }
    }

    private void remember(RegistrationKey key, UUID id, Predicate<UUID> remove) {
        registrations.put(key, new Registration(Objects.requireNonNull(id, "listener registration ID"), remove, false));
        counts.incrementAndGet(key.kind().ordinal());
        log.debug("Registered Hazelcast listener: kind={}, name={}, registrationId={}", key.kind(), key.name(), id);
    }

    private UUID registerMapListener(IMap<Object, Object> map, Object bean, HzIMapListener meta) {
        if (bean instanceof MapListener mapListener) {
            return meta.localOnly()
                    ? map.addLocalEntryListener(mapListener)
                    : map.addEntryListener(mapListener, meta.includeValue());
        }

        EntryListener<?, ?> entryListener = (EntryListener<?, ?>) bean;
        return meta.localOnly()
                ? map.addLocalEntryListener(entryListener)
                : map.addEntryListener(entryListener, meta.includeValue());
    }

    @Override
    public void destroy() {
        synchronized (this) {
            destroyed = true;
            if (busy) {
                return;
            }
            busy = true;
        }
        destroyOwnedRegistrations();
    }

    private void destroyOwnedRegistrations() {
        try {
            boolean retryNewFailures = !destructionStarted;
            destructionStarted = true;
            removeOwnedRegistrations(null, retryNewFailures);
        } finally {
            synchronized (this) {
                busy = false;
            }
        }
    }

    private void removeOwnedRegistrations(Throwable startupFailure, boolean retryNewFailures) {
        var retry = retryNewFailures ? new ArrayList<RegistrationKey>() : null;
        var iterator = registrations.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            RegistrationKey key = entry.getKey();
            Registration registration = entry.getValue();
            // A second initialization may fail too. Reserve the survivor's remaining attempt for destruction.
            if (startupFailure != null && registration.rollbackFailed()) {
                continue;
            }
            if (tryRemove(key, registration, startupFailure)) {
                iterator.remove();
                counts.decrementAndGet(key.kind().ordinal());
            } else if (startupFailure != null) {
                entry.setValue(new Registration(registration.id(), registration.remove(), true));
            } else if (retry != null && !registration.rollbackFailed()) {
                retry.add(key);
            }
        }
        if (retry != null) {
            for (RegistrationKey key : retry) {
                if (tryRemove(key, registrations.get(key), null)) {
                    registrations.remove(key);
                    counts.decrementAndGet(key.kind().ordinal());
                }
            }
        }
    }

    private boolean tryRemove(RegistrationKey key, Registration registration, Throwable startupFailure) {
        try {
            registration.remove().test(registration.id());
            return true; // A normal false also confirms this ID is no longer registered.
        } catch (RuntimeException e) {
            if (startupFailure != null && startupFailure != e) {
                startupFailure.addSuppressed(e);
            }
            log.warn("Failed to deregister Hazelcast listener: kind={}, name={}, registrationId={}",
                    key.kind(), key.name(), registration.id(), e);
            return false;
        }
    }

    /** Owned registrations only. No listener bean names, topic names or registration IDs. */
    public Map<String, Integer> registrationCounts() {
        return Map.of("map", counts.get(Kind.MAP.ordinal()), "topic", counts.get(Kind.TOPIC.ordinal()),
                "reliableTopic", counts.get(Kind.RELIABLE_TOPIC.ordinal()));
    }

    private enum Kind { MAP, TOPIC, RELIABLE_TOPIC }

    private record Registration(UUID id, Predicate<UUID> remove, boolean rollbackFailed) {
    }

    // The instance is fixed per registrar. Bean identity avoids proxy equals/hashCode and alias duplicates.
    private record RegistrationKey(Kind kind, String name, Object bean) {
        @Override
        public boolean equals(Object other) {
            return other instanceof RegistrationKey key && kind == key.kind && name.equals(key.name) && bean == key.bean;
        }

        @Override
        public int hashCode() {
            return 31 * (31 * kind.hashCode() + name.hashCode()) + System.identityHashCode(bean);
        }
    }
}
