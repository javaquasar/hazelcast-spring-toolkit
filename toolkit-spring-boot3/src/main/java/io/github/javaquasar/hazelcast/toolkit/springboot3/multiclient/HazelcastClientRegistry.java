package io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient;

import com.hazelcast.client.Client;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzReliableTopicListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.spring.actuator.HazelcastToolkitDiagnostics;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.util.ClassUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Fixed client routes. Detaching a route never closes its application-owned
 * client or manager and never redirects calls to the remaining client.
 * @since 0.35.0
 */
public final class HazelcastClientRegistry implements SmartInitializingSingleton, AutoCloseable {
    private static final List<Class<? extends java.lang.annotation.Annotation>> LISTENERS =
            List.of(HzIMapListener.class, HzTopicListener.class, HzReliableTopicListener.class);

    private final ConfigurableListableBeanFactory beans;
    private final MultiClientBindings plan;
    final HzToolkitProperties properties;
    final Map<String, Slot> slots = new LinkedHashMap<>();

    HazelcastClientRegistry(ConfigurableListableBeanFactory beans, HzToolkitProperties properties) {
        this.beans = beans;
        this.properties = properties;
        plan = singleton(beans.getBeanNamesForType(MultiClientBindings.class)[0], MultiClientBindings.class);
        var names = Set.of(beans.getBeanNamesForType(HazelcastInstance.class));
        if (names.size() != 2 || !plan.bindings().stream().allMatch(b -> names.contains(b.clientBean()))) {
            throw new IllegalStateException("Bind exactly the two HazelcastInstance beans by canonical name");
        }
        var clients = new java.util.HashSet<java.util.UUID>();
        boolean api = ClassUtils.isPresent("javax.cache.CacheManager", beans.getBeanClassLoader());
        if (api) JCacheBindings.validateNames(beans, plan);
        for (var binding : plan.bindings()) {
            var client = singleton(binding.clientBean(), HazelcastInstance.class);
            if (!(client.getLocalEndpoint() instanceof Client endpoint) || endpoint.getUuid() == null ||
                    !clients.add(endpoint.getUuid())) {
                throw new IllegalStateException("Expected two distinct clients, not members or duplicate references");
            }
            Object manager = null;
            if (binding.managerBean() != null) {
                if (!api) throw new IllegalStateException("JCache manager bindings require javax.cache");
                manager = singleton(binding.managerBean(), Object.class);
                JCacheBindings.validateManager(manager, client);
            }
            slots.put(binding.id(), new Slot(binding.id(), client, manager));
        }
    }

    private <T> T singleton(String name, Class<T> type) {
        if (!beans.containsLocalBean(name) || !beans.isSingleton(name)) {
            throw new IllegalStateException("Expected a local singleton for each multi-client binding");
        }
        beans.registerDependentBean(name, "hazelcastClientRegistry");
        return beans.getBean(name, type);
    }

    @Override
    public void afterSingletonsInstantiated() {
        try {
            if (beans.getBeanNamesForType(org.springframework.cache.CacheManager.class).length != 0) {
                if (slots.get(plan.defaultId()).manager == null) {
                    throw new IllegalStateException("Spring Cache wrappers require two bound JCache managers");
                }
                JCacheBindings.validateWrappers(beans, slots.values());
            }
            assignListeners();
            for (var slot : slots.values()) slot.attach(properties);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private void assignListeners() {
        var owners = new HashMap<String, String>();
        plan.bindings().forEach(binding -> binding.listenerBeans().forEach(name -> owners.put(name, binding.id())));
        var names = new LinkedHashSet<>(owners.keySet());
        LISTENERS.forEach(type -> names.addAll(Arrays.asList(beans.getBeanNamesForAnnotation(type))));
        // Interface-returning factory methods can hide an annotated target behind a JDK proxy.
        for (String name : beans.getSingletonNames()) {
            Object bean = beans.getSingleton(name);
            if (AopUtils.isAopProxy(bean) && annotated(bean)) names.add(name);
        }
        var seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String name : names) {
            var listener = singleton(name, Object.class);
            if (!annotated(listener) || !seen.add(listener)) {
                throw new IllegalStateException("Expected a distinct annotated Hazelcast listener per binding");
            }
            var slot = slots.get(owners.getOrDefault(name, plan.defaultId()));
            slot.view.registerSingleton("listener" + seen.size(), listener);
        }
    }

    private static boolean annotated(Object bean) {
        var type = AopProxyUtils.ultimateTargetClass(bean);
        return LISTENERS.stream().anyMatch(annotation -> AnnotationUtils.findAnnotation(type, annotation) != null);
    }

    private Slot slot(String id) {
        Slot slot = slots.get(id);
        if (slot == null) throw new IllegalArgumentException("Unknown client ID");
        return slot;
    }

    /** Return the original client, even while disconnected. */
    public HazelcastInstance client(String id) {
        Slot slot = slot(id);
        if (slot.detached) throw new IllegalStateException("Client binding detached");
        return slot.client;
    }

    /** Passive, locally observed UP or DOWN. Detached routes are DOWN. */
    public String status(String id) {
        return (String) diagnostics(id).get("status");
    }

    /** Redacted diagnostics for this binding only. */
    public Map<String, Object> diagnostics(String id) {
        Slot slot = slot(id);
        var diagnostics = slot.diagnostics;
        return slot.detached || diagnostics == null ? Map.of("status", "DOWN") : diagnostics.read();
    }

    /** Both clients are required. No liveness state is changed. */
    public boolean ready() {
        return slots.keySet().stream().allMatch(id -> "UP".equals(status(id)));
    }

    /** Permanently stop this route until the next context startup. */
    public void detach(String id) {
        slot(id).close();
    }

    @Override
    public void close() {
        try {
            detach(plan.bindings().get(1).id());
        } finally {
            detach(plan.bindings().get(0).id());
        }
    }

    static final class Slot {
        final String id;
        final HazelcastInstance client;
        final Object manager;
        final DefaultListableBeanFactory view = new DefaultListableBeanFactory();
        private final HzListenersAutoRegistrar registrar;
        private volatile HazelcastToolkitDiagnostics diagnostics;
        private volatile boolean detached;
        private DisposableBean binder;

        Slot(String id, HazelcastInstance client, Object manager) {
            this.id = id;
            this.client = client;
            this.manager = manager;
            registrar = new HzListenersAutoRegistrar(client, view);
            view.registerSingleton("registrar", registrar);
            if (manager != null) view.registerSingleton("manager", manager);
        }

        synchronized DisposableBean meters(Supplier<DisposableBean> factory) {
            if (detached) return null;
            if (binder == null) binder = factory.get();
            return binder;
        }

        void attach(HzToolkitProperties properties) {
            if (detached) return;
            registrar.afterSingletonsInstantiated();
            if (detached) return;
            var monitor = new HazelcastToolkitDiagnostics(client, view, properties);
            synchronized (this) {
                if (!detached) {
                    diagnostics = monitor;
                    return;
                }
            }
            monitor.close();
        }

        void close() {
            DisposableBean meters;
            synchronized (this) {
                detached = true;
                meters = binder;
                binder = null;
            }
            // Never hold the slot lock across Hazelcast or registry callbacks.
            if (diagnostics != null) diagnostics.close();
            registrar.destroy();
            if (meters != null) {
                try {
                    meters.destroy();
                } catch (Exception failure) {
                    throw new IllegalStateException("Failed to remove multi-client meters", failure);
                }
            }
        }
    }
}
