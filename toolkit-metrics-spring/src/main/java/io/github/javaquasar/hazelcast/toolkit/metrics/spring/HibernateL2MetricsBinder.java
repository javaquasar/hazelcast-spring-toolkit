package io.github.javaquasar.hazelcast.toolkit.metrics.spring;

import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.noop.NoopMeter;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Micrometer binder exposing global Hibernate second-level cache statistics.
 *
 * <p>The binder reads Hibernate statistics reflectively so it can be reused across
 * the Boot 2 ({@code javax.persistence} / Hibernate 5) and Boot 3 / 4
 * ({@code jakarta.persistence} / Hibernate 6 or 7) stacks without a separate implementation.
 *
 * <p>Exported metrics:
 * <ul>
 *   <li>{@code hazelcast.toolkit.hibernate.l2.hit.count}</li>
 *   <li>{@code hazelcast.toolkit.hibernate.l2.miss.count}</li>
 *   <li>{@code hazelcast.toolkit.hibernate.l2.put.count}</li>
 *   <li>{@code hazelcast.toolkit.hibernate.query.cache.hit.count}</li>
 *   <li>{@code hazelcast.toolkit.hibernate.query.cache.miss.count}</li>
 *   <li>{@code hazelcast.toolkit.hibernate.query.cache.put.count}</li>
 *   <li>{@code hazelcast.toolkit.hibernate.statistics.enabled}</li>
 * </ul>
 */
public class HibernateL2MetricsBinder implements MeterBinder {

    private final Object entityManagerFactory;
    private final HzToolkitProperties properties;
    private final Map<MeterRegistry, Binding> bindings = new IdentityHashMap<>();

    public HibernateL2MetricsBinder(Object entityManagerFactory,
                                    HzToolkitProperties properties) {
        this.entityManagerFactory = entityManagerFactory;
        this.properties = properties;
    }

    /**
     * Repeated successful binds are idempotent. Retry a failed bind explicitly;
     * overlapping calls for the same registry fail rather than waiting inside a callback.
     */
    @Override
    public void bindTo(MeterRegistry registry) {
        Binding binding;
        synchronized (bindings) {
            binding = bindings.computeIfAbsent(registry, ignored -> new Binding());
            if (binding.state == State.BOUND) {
                return;
            }
            if (binding.state == State.REGISTERING) {
                throw new IllegalStateException("Hibernate metrics registration is already in progress");
            }
            binding.state = State.REGISTERING;
        }
        boolean success = false;
        try {
            registerMeters(registry, binding);
            binding.partial.clear();
            success = true;
        } finally {
            synchronized (bindings) {
                if (binding.tags == null) {
                    bindings.remove(registry);
                } else {
                    binding.state = success ? State.BOUND : State.RETRYABLE;
                }
            }
        }
    }

    private void registerMeters(MeterRegistry registry, Binding binding) {
        Object statistics = extractStatistics();
        if (statistics == null) {
            throw new IllegalStateException("Hibernate SessionFactory returned no statistics");
        }
        if (binding.tags == null) {
            Tags tags = Tags.of("regionFactory", properties.getHibernate().getL2().getRegionFactory().name());
            registry.config().onMeterAdded(binding.additions::record);
            binding.tags = tags;
        }
        // Meters installed before a failure must follow the new source on retry.
        binding.statistics = statistics;
        registerCounter(registry, binding, "l2.hit.count", "getSecondLevelCacheHitCount");
        registerCounter(registry, binding, "l2.miss.count", "getSecondLevelCacheMissCount");
        registerCounter(registry, binding, "l2.put.count", "getSecondLevelCachePutCount");
        registerCounter(registry, binding, "query.cache.hit.count", "getQueryCacheHitCount");
        registerCounter(registry, binding, "query.cache.miss.count", "getQueryCacheMissCount");
        registerCounter(registry, binding, "query.cache.put.count", "getQueryCachePutCount");

        String name = "hazelcast.toolkit.hibernate.statistics.enabled";
        binding.register(name, () -> Gauge.builder(name, binding,
                        source -> readBoolean(source.statistics, "isStatisticsEnabled") ? 1.0d : 0.0d)
                .tags(binding.tags)
                .register(registry));
    }

    private void registerCounter(MeterRegistry registry, Binding binding, String suffix, String method) {
        String name = "hazelcast.toolkit.hibernate." + suffix;
        binding.register(name, () -> FunctionCounter.builder(name, binding,
                        source -> readLong(source.statistics, method))
                .tags(binding.tags)
                .register(registry));
    }

    private enum State { RETRYABLE, REGISTERING, BOUND }

    private static final class Binding {
        private State state = State.RETRYABLE;
        private final Additions additions = new Additions();
        private final Set<Meter> partial = Collections.newSetFromMap(new IdentityHashMap<>());
        private Tags tags;
        private volatile Object statistics;

        private void register(String name, Supplier<Meter> register) {
            additions.owner = Thread.currentThread();
            try {
                Meter meter = register.get();
                // Micrometer returns a no-op for a denied ID, or the incumbent for a duplicate.
                if (meter instanceof NoopMeter) {
                    return;
                }
                // Filters may merge IDs. Only reuse the exact instance from this binding.
                if (!additions.current.contains(meter) && !partial.contains(meter)) {
                    throw new IllegalStateException("Hibernate meter already registered by another source: " + name);
                }
                partial.add(meter);
            } finally {
                additions.owner = null;
                additions.current.clear();
            }
        }
    }

    // Micrometer retains this listener. Keep it independent of the binder and statistics,
    // and only track synchronous additions during a single builder.register() call.
    private static final class Additions {
        private volatile Thread owner;
        private final Set<Meter> current = Collections.newSetFromMap(new IdentityHashMap<>());

        private void record(Meter meter) {
            if (owner == Thread.currentThread()) {
                current.add(meter);
            }
        }
    }

    private Object extractStatistics() {
        try {
            Method unwrap = entityManagerFactory.getClass().getMethod("unwrap", Class.class);
            Class<?> sessionFactoryClass = Class.forName("org.hibernate.SessionFactory");
            Object sessionFactory = unwrap.invoke(entityManagerFactory, sessionFactoryClass);
            return sessionFactoryClass.getMethod("getStatistics").invoke(sessionFactory);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to unwrap Hibernate SessionFactory statistics", ex);
        }
    }

    private double readLong(Object target, String methodName) {
        try {
            Number value = (Number) target.getClass().getMethod(methodName).invoke(target);
            return value.doubleValue();
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to read Hibernate statistics method " + methodName, ex);
        }
    }

    private boolean readBoolean(Object target, String methodName) {
        try {
            return (Boolean) target.getClass().getMethod(methodName).invoke(target);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to read Hibernate statistics method " + methodName, ex);
        }
    }
}
