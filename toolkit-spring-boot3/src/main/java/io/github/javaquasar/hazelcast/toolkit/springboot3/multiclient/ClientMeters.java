package io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient;

import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastIMapNearCacheMetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

/** Loaded only when Micrometer is available. Own one binder per slot, not per scrape. */
final class ClientMeters implements MeterBinder {
    private final HazelcastClientRegistry clients;

    ClientMeters(HazelcastClientRegistry clients) {
        this.clients = clients;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        var metrics = clients.properties.getMetrics();
        var include = metrics.getNearCacheInclude();
        var exclude = metrics.getNearCacheExclude();
        try {
            for (var slot : clients.slots.values()) {
                var binder = slot.meters(() -> slot.manager == null
                        ? new HazelcastIMapNearCacheMetricsBinder(slot.client, include, exclude, slot.id)
                        : new HazelcastNearCacheMetricsBinder((javax.cache.CacheManager) slot.manager,
                                slot.client, include, exclude, slot.id));
                if (binder != null) ((MeterBinder) binder).bindTo(registry);
            }
        } catch (RuntimeException | Error failure) {
            clients.close();
            throw failure;
        }
    }
}
