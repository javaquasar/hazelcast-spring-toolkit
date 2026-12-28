package io.github.javaquasar.hazelcast.toolkit.metrics.spring;

import com.hazelcast.core.HazelcastInstance;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.DisposableBean;

import java.util.List;

/**
 * Client Near Cache meters for IMaps only. Does not require the JCache API.
 *
 * <p>Cleanup preserves meters already replaced by the application. Do not replace a
 * meter with the same ID concurrently with cleanup: Micrometer removes by ID and
 * cannot atomically check identity and remove the meter.
 */
public final class HazelcastIMapNearCacheMetricsBinder implements MeterBinder, DisposableBean {

    private final NearCacheMeters meters;

    public HazelcastIMapNearCacheMetricsBinder(HazelcastInstance instance, List<String> include, List<String> exclude) {
        meters = new NearCacheMeters(instance, include, exclude, null);
    }

    /**
     * Adds the {@code client} tag. The logical ID must match {@code [a-z][a-z0-9-]{0,31}}
     * and be unique among Near Cache bindings in each registry.
     */
    public HazelcastIMapNearCacheMetricsBinder(HazelcastInstance instance, List<String> include, List<String> exclude,
                                               String clientAlias) {
        meters = new NearCacheMeters(instance, include, exclude, NearCacheMeters.validateAlias(clientAlias));
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        meters.bindTo(registry);
    }

    @Override
    public void destroy() {
        meters.destroy();
    }
}
