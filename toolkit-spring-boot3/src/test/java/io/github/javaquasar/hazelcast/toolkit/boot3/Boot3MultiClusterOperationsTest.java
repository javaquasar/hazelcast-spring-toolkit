package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.client.Client;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.core.Hazelcast;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;

import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(90)
class Boot3MultiClusterOperationsTest {
    private static final String MAP = "shared-map";
    private static final String HITS = "hazelcast.toolkit.near.cache.hits";

    @Test
    void rejectsAmbiguousRoutesBeforeConnecting() {
        var before = Set.copyOf(HazelcastClient.getAllHazelcastClients());
        var ids = List.of("orders", "catalog");
        var defaults = List.of("orders");
        for (var invalid : List.of(List.of("", "catalog"), List.of("orders", "orders"),
                List.of("orders", "unknown"))) {
            assertThatThrownBy(() -> MultiClusterFixture.validate(invalid, defaults, ids))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        for (var invalid : List.of(List.<String>of(), ids, List.of("unknown"))) {
            assertThatThrownBy(() -> MultiClusterFixture.validate(ids, invalid, ids))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> MultiClusterFixture.validate(ids, defaults, List.of("Client A", "client-a")))
                .isInstanceOf(IllegalArgumentException.class);
        try (var f = new MultiClusterFixture()) {
            f.listen("SECRET-unknown", new Object());
            assertThatThrownBy(() -> f.open("orders")).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContaining("SECRET");
        }
        assertThat(HazelcastClient.getAllHazelcastClients()).containsExactlyInAnyOrderElementsOf(before);
    }

    @ParameterizedTest
    @CsvSource({"orders,false", "orders,true", "catalog,false", "catalog,true"})
    void scopesEffectiveSettingsAndDiagnosticInventories(String defaultId, boolean catalogFirst) throws Exception {
        var members = Set.copyOf(Hazelcast.getAllHazelcastInstances());
        var clients = Set.copyOf(HazelcastClient.getAllHazelcastClients());
        try (var f = new MultiClusterFixture(catalogFirst)) {
            var listener = new Boot3MultiClusterOwnershipTest.RecordingListener();
            f.listen(null, listener);
            var context = f.open(defaultId);
            assertThat(context.getBeansOfType(HzListenersAutoRegistrar.class))
                    .containsOnlyKeys("ordersRegistrar", "catalogRegistrar");
            assertThat(Hazelcast.getAllHazelcastInstances()).hasSize(members.size() + 2);
            assertThat(HazelcastClient.getAllHazelcastClients()).hasSize(clients.size() + 2);
            f.views.get("catalog").registerSingleton("other", new ConcurrentMapCacheManager());
            for (String id : List.of("orders", "catalog")) {
                var member = f.member(id);
                member.<String>getTopic("owned-events").publish(id);
                var config = f.configs.get(id);
                assertThat(member.getClientService().getConnectedClients()).extracting(Client::getUuid)
                        .containsExactly(f.client(id).getLocalEndpoint().getUuid());
                assertThat(config.getClusterName()).isEqualTo(member.getConfig().getClusterName());
                assertThat(config.getNetworkConfig().getAddresses()).containsExactly(
                        "127.0.0.1:" + member.getCluster().getLocalMember().getAddress().getPort());
                assertThat(config.getLabels()).containsExactlyInAnyOrder("shop", id);
                assertThat(config.getNearCacheConfigMap()).containsOnlyKeys(MAP, id + "-only");
                assertThat(config.getConnectionStrategyConfig().getConnectionRetryConfig().getInitialBackoffMillis())
                        .isEqualTo(id.equals("orders") ? 100 : 200);
                var inventory = Set.copyOf(member.getDistributedObjects());
                var summary = f.diagnostics(id).read();
                assertThat(summary.get("listeners")).isEqualTo(java.util.Map.of(
                        "map", 0, "topic", id.equals(defaultId) ? 1 : 0, "reliableTopic", 0));
                assertThat(summary.get("cacheProviders").toString()).contains("JCACHE");
                assertThat(summary.get("cacheProviders").toString().contains("SPRING_OTHER")).isEqualTo(id.equals("catalog"));
                assertThat(summary.toString()).doesNotContain(config.getClusterName(), "127.0.0.1", f.client(id).getName());
                assertThat(member.getDistributedObjects()).containsExactlyInAnyOrderElementsOf(inventory);
            }
            assertThat(listener.messages.poll(5, TimeUnit.SECONDS)).isEqualTo(defaultId);
            assertThat(listener.messages.poll(500, TimeUnit.MILLISECONDS)).isNull();
        }
        assertThat(HazelcastClient.getAllHazelcastClients()).containsExactlyInAnyOrderElementsOf(clients);
        assertThat(Hazelcast.getAllHazelcastInstances()).containsExactlyInAnyOrderElementsOf(members);
    }

    @Test
    void stockBinderCollidesAndOnlyReportsFirstClientsHits() {
        var registry = new SimpleMeterRegistry();
        try (var f = new MultiClusterFixture()) {
            f.open("orders");
            f.member("orders").getMap(MAP).put("probe", "orders");
            f.member("catalog").getMap(MAP).put("probe", "catalog");
            var orders = f.client("orders").<String, String>getMap(MAP);
            var catalog = f.client("catalog").<String, String>getMap(MAP);
            var first = new HazelcastNearCacheMetricsBinder(f.manager("orders"), f.client("orders"), List.of(MAP), List.of());
            var second = new HazelcastNearCacheMetricsBinder(f.manager("catalog"), f.client("catalog"), List.of(MAP), List.of());
            try {
                first.bindTo(registry);
                second.bindTo(registry);
                // Characterize the blocker: Micrometer retains the first source for a duplicate ID.
                assertThat(registry.getMeters()).hasSize(8);
                var hits = registry.get(HITS).tags("kind", "imap", "cache", MAP).functionCounter();
                assertThat(catalog.get("probe")).isEqualTo("catalog");
                double initial = hits.count();
                long peer = catalog.getLocalMapStats().getNearCacheStats().getHits();
                catalog.get("probe");
                assertThat(catalog.getLocalMapStats().getNearCacheStats().getHits()).isGreaterThan(peer);
                assertThat(hits.count()).isEqualTo(initial);
                assertThat(orders.get("probe")).isEqualTo("orders");
                orders.get("probe");
                assertThat(hits.count()).isGreaterThan(initial);
                for (int i = 0; i < 10; i++) {
                    f.client("orders").getMap("excluded-" + i).destroy();
                }
                assertThat(registry.getMeters()).hasSize(8);
            } finally {
                second.destroy();
                first.destroy();
            }
            assertThat(registry.getMeters()).isEmpty();
        } finally {
            registry.close();
        }
    }
}
