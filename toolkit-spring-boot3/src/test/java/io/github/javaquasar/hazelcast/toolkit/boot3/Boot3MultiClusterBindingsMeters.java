package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.map.IMap;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

import java.util.List;
import java.util.Map;

import static io.github.javaquasar.hazelcast.toolkit.boot3.Boot3MultiClusterBindingsSupport.eventually;
import static org.assertj.core.api.Assertions.assertThat;

final class Boot3MultiClusterBindingsMeters {
    private static final String PREFIX = "hazelcast.toolkit.near.cache.";
    static final String MAP = "shared-map";
    static final String KEY = "cached-key";

    private final MeterRegistry meters;
    private final Map<String, IMap<String, String>> maps;

    Boot3MultiClusterBindingsMeters(MeterRegistry meters, Map<String, IMap<String, String>> maps) {
        this.meters = meters;
        this.maps = maps;
    }

    void assertInventory(String... ids) {
        var owned = meters.getMeters().stream().filter(m -> m.getId().getName().startsWith(PREFIX)).toList();
        assertThat(owned).hasSize(8 * ids.length);
        for (String id : ids) {
            var tags = Tags.of("cache", MAP, "kind", "imap", "client", id);
            for (String suffix : List.of("enabled", "owned.entries", "owned.entry.memory.bytes")) {
                var gauge = meters.get(PREFIX + suffix).tags(tags).gauge();
                assertThat(gauge.getId().getTags()).containsExactlyElementsOf(tags);
                assertThat(gauge.getId().getType()).isEqualTo(Meter.Type.GAUGE);
            }
            for (String suffix : List.of("hits", "misses", "invalidations", "evictions", "expirations")) {
                var counter = meters.get(PREFIX + suffix).tags(tags).functionCounter();
                assertThat(counter.getId().getTags()).containsExactlyElementsOf(tags);
                assertThat(counter.getId().getType()).isEqualTo(Meter.Type.COUNTER);
            }
        }
    }

    void assertIndependentHits(Map<String, String> values) {
        eventually("two complete Near Cache inventories").untilAsserted(() -> assertInventory("orders", "catalog"));
        assertThat(counter("orders")).isNotSameAs(counter("catalog"));
        values.forEach((id, value) -> {
            var map = maps.get(id);
            long initial = localHits(id);
            eventually(id + " Near Cache warmed").untilAsserted(() -> {
                assertThat(map.get(KEY)).isEqualTo(value);
                assertThat(localHits(id)).isGreaterThan(initial);
            });
        });
        assertBatch("orders", values.get("orders"), 3, "catalog");
        assertBatch("catalog", values.get("catalog"), 7, "orders");
    }

    private void assertBatch(String id, String value, int reads, String peer) {
        var active = counter(id);
        var idle = counter(peer);
        long before = localHits(id);
        long peerBefore = localHits(peer);
        double start = active.count();
        double peerStart = idle.count();
        assertThat(start).isEqualTo((double) before);
        assertThat(peerStart).isEqualTo((double) peerBefore);
        for (int i = 0; i < reads; i++) {
            assertThat(maps.get(id).get(KEY)).isEqualTo(value);
        }
        long delta = localHits(id) - before;
        assertThat(delta).as("%s local hits", id).isEqualTo(reads);
        assertThat(active.count() - start).as("%s metered hits", id).isEqualTo((double) delta);
        assertThat(localHits(peer) - peerBefore).as("%s local hits", peer).isZero();
        assertThat(idle.count() - peerStart).as("%s metered hits", peer).isZero();
    }

    private long localHits(String id) {
        return maps.get(id).getLocalMapStats().getNearCacheStats().getHits();
    }

    private FunctionCounter counter(String id) {
        return meters.get(PREFIX + "hits").tags("client", id, "kind", "imap", "cache", MAP).functionCounter();
    }
}
