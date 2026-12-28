package io.github.javaquasar.hazelcast.toolkit.metrics.spring;

import com.hazelcast.core.HazelcastInstance;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.DisposableBean;

import java.util.List;

/** Client Near Cache meters for IMaps only. Does not require the JCache API. */
public final class HazelcastIMapNearCacheMetricsBinder implements MeterBinder, DisposableBean {

    private final NearCacheMeters meters;

    public HazelcastIMapNearCacheMetricsBinder(HazelcastInstance instance, List<String> include, List<String> exclude) {
        meters = new NearCacheMeters(instance, include, exclude);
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
