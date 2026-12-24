package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.client.Client;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.HazelcastClientOfflineException;
import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent.LifecycleState;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.EntryAddedListener;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.hazelcast.core.LifecycleEvent.LifecycleState.CLIENT_CONNECTED;
import static com.hazelcast.core.LifecycleEvent.LifecycleState.CLIENT_DISCONNECTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class Boot3MultiClusterResilienceTest {

    private static final String MAP = "shared-map";
    private static final String CACHED_KEY = "cached-key";
    private static final Duration LIFECYCLE_LIMIT = Duration.ofSeconds(10);
    private static final Duration INVOCATION_LIMIT = Duration.ofSeconds(5);
    private static final Duration QUIET = Duration.ofSeconds(1);

    @Test
    void isolatesEachMemberOutageAndRecoversBothOriginalClients() {
        try (var f = new MultiClusterFixture()) {
            var orders = new RecordingListener();
            var catalog = new RecordingListener();
            f.listen(null, orders);
            var proxy = new ProxyFactory(catalog).getProxy();
            assertThat(AopUtils.isJdkDynamicProxy(proxy)).isTrue();
            f.listen("catalog", proxy);
            var context = assertTimeoutPreemptively(LIFECYCLE_LIMIT, () -> f.open("orders"));
            try {
                eventually("initial readiness").until(f::ready);
                outageAndRecovery(f, "orders", orders, "catalog", catalog);
                outageAndRecovery(f, "catalog", catalog, "orders", orders);
            } finally {
                assertTimeoutPreemptively(LIFECYCLE_LIMIT, context::close);
            }
        }
    }

    @Test
    void closingContextDuringRetryPreventsLaterReconnect() {
        try (var f = new MultiClusterFixture()) {
            var context = assertTimeoutPreemptively(LIFECYCLE_LIMIT, () -> f.open("orders"));
            eventually("initial readiness").until(f::ready);
            var orders = f.client("orders");
            var catalog = f.client("catalog");
            var transitions = connections(orders);
            var originalAddress = f.member("orders").getCluster().getLocalMember().getAddress();
            assertTimeoutPreemptively(LIFECYCLE_LIMIT, () -> f.stop("orders"));
            eventually("orders remains disconnected while retrying").during(QUIET).untilAsserted(() -> {
                assertOutage(f, "orders", orders, "catalog");
                assertThat(transitions).containsExactly(CLIENT_DISCONNECTED);
            });

            assertTimeoutPreemptively(LIFECYCLE_LIMIT, context::close);
            assertThat(orders.getLifecycleService().isRunning()).isFalse();
            assertThat(catalog.getLifecycleService().isRunning()).isFalse();
            assertThat(f.member("catalog").getLifecycleService().isRunning()).isTrue();
            assertTimeoutPreemptively(LIFECYCLE_LIMIT, () -> f.restart("orders"));
            assertThat(f.member("orders").getCluster().getLocalMember().getAddress()).isEqualTo(originalAddress);
            eventually("closed context does not reconnect").during(QUIET).untilAsserted(() -> {
                assertThat(f.member("orders").getClientService().getConnectedClients()).isEmpty();
                assertThat(f.member("catalog").getClientService().getConnectedClients()).isEmpty();
                assertThat(HazelcastClient.getAllHazelcastClients()).doesNotContain(orders, catalog);
                assertThat(transitions).containsExactly(CLIENT_DISCONNECTED);
            });
        }
    }

    private static void outageAndRecovery(MultiClusterFixture f, String lost, RecordingListener lostListener,
                                          String peer, RecordingListener peerListener) {
        var client = f.client(lost);
        var clientId = client.getLocalEndpoint().getUuid();
        var transitions = connections(client);
        var peerTransitions = connections(f.client(peer));
        var originalAddress = f.member(lost).getCluster().getLocalMember().getAddress();
        IMap<String, String> cached = client.getMap(MAP);
        IMap<String, String> peerMemberMap = f.member(peer).getMap(MAP);
        String oldValue = lost + "-old";
        f.member(lost).<String, String>getMap(MAP).put(CACHED_KEY, oldValue);
        var stats = cached.getLocalMapStats().getNearCacheStats();
        assertThat(stats).as("%s Near Cache stats", lost).isNotNull();
        long hits = stats.getHits();
        eventually(lost + " Near Cache warmed").untilAsserted(() -> {
            assertThat(cached.get(CACHED_KEY)).isEqualTo(oldValue);
            assertThat(stats.getHits()).isGreaterThan(hits);
        });

        assertTimeoutPreemptively(LIFECYCLE_LIMIT, () -> f.stop(lost));
        eventually(lost + " disconnected").untilAsserted(() -> {
            assertThat(transitions).containsExactly(CLIENT_DISCONNECTED);
            assertOutage(f, lost, client, peer);
        });

        String marker = "offline-" + UUID.randomUUID();
        assertTimeoutPreemptively(INVOCATION_LIMIT, () -> assertThatThrownBy(() -> cached.put(marker, lost))
                .isInstanceOf(HazelcastClientOfflineException.class));
        assertThat(peerMemberMap.get(marker)).isNull();

        String peerToken = "event-" + UUID.randomUUID();
        IMap<String, String> peerMap = f.client(peer).getMap(MAP);
        assertThat(peerMap.put(peerToken, peer)).isNull();
        assertThat(peerMap.get(peerToken)).isEqualTo(peer);
        assertThat(peerMemberMap.get(peerToken)).isEqualTo(peer);
        requireOneDelivery(peerListener, lostListener, peerToken, peer);
        assertOutage(f, lost, client, peer);

        assertTimeoutPreemptively(LIFECYCLE_LIMIT, () -> f.restart(lost));
        var replacement = f.member(lost);
        assertThat(replacement.getCluster().getLocalMember().getAddress()).isEqualTo(originalAddress);
        String newValue = lost + "-new";
        IMap<String, String> restartedMap = replacement.getMap(MAP);
        restartedMap.put(CACHED_KEY, newValue);
        eventually(lost + " original client reconnected").untilAsserted(() -> {
            assertThat(transitions).containsExactly(CLIENT_DISCONNECTED, CLIENT_CONNECTED);
            assertThat(f.ready()).isTrue();
            assertThat(f.diagnostics(lost).read()).containsEntry("status", "UP");
            assertThat(replacement.getClientService().getConnectedClients())
                    .extracting(Client::getUuid).containsExactly(clientId);
        });
        assertThat(f.client(lost)).isSameAs(client);
        // Check the warmed proxy's first read, without retrying or clearing its Near Cache.
        assertThat(cached.get(CACHED_KEY)).isEqualTo(newValue);

        String probePrefix = "probe-" + UUID.randomUUID();
        var topic = replacement.<String>getTopic("shared-topic");
        eventually(lost + " listener restored").until(() -> {
            restartedMap.put(probePrefix + UUID.randomUUID(), lost);
            topic.publish(probePrefix);
            return lostListener.topics.contains(probePrefix)
                    && lostListener.events.stream().anyMatch(event -> event.key().startsWith(probePrefix));
        });
        String recoveredToken = "event-" + UUID.randomUUID();
        restartedMap.put(recoveredToken, lost);
        topic.publish(recoveredToken);
        requireOneDelivery(lostListener, peerListener, recoveredToken, lost);
        eventually("one topic delivery for " + recoveredToken).during(QUIET).untilAsserted(() -> {
            assertThat(lostListener.topics).containsOnlyOnce(recoveredToken);
            assertThat(peerListener.topics).doesNotContain(recoveredToken);
        });
        assertThat(lostListener.deliveries(peerToken)).isEmpty();
        assertThat(peerListener.deliveries(peerToken)).containsExactly(new Delivery(peerToken, peer));
        assertThat(peerMemberMap.get(marker)).isNull();
        assertThat(restartedMap.get(marker)).isNull();
        assertThat(peerTransitions).isEmpty();
    }

    private static void assertOutage(MultiClusterFixture f, String lost, HazelcastInstance client, String peer) {
        assertThat(client.getLifecycleService().isRunning()).isTrue();
        assertThat(f.diagnostics(lost).read()).containsEntry("status", "DOWN");
        assertThat(f.diagnostics(peer).read()).containsEntry("status", "UP");
        assertThat(f.ready()).isFalse();
    }

    private static List<LifecycleState> connections(HazelcastInstance client) {
        List<LifecycleState> transitions = new CopyOnWriteArrayList<>();
        client.getLifecycleService().addLifecycleListener(event -> {
            if (event.getState() == CLIENT_CONNECTED || event.getState() == CLIENT_DISCONNECTED) {
                transitions.add(event.getState());
            }
        });
        return transitions;
    }

    private static void requireOneDelivery(RecordingListener expected, RecordingListener other,
                                           String key, String value) {
        eventually("one delivery for " + key).during(QUIET).untilAsserted(() -> {
            assertThat(expected.deliveries(key)).containsExactly(new Delivery(key, value));
            assertThat(other.deliveries(key)).isEmpty();
        });
    }

    private static ConditionFactory eventually(String alias) {
        return await(alias).pollInterval(Duration.ofMillis(100)).atMost(Duration.ofSeconds(20));
    }

    private record Delivery(String key, String value) { }

    @HzIMapListener(map = MAP)
    @HzTopicListener(topic = "shared-topic")
    static class RecordingListener implements EntryAddedListener<String, String>, MessageListener<String> {
        private final List<Delivery> events = new CopyOnWriteArrayList<>();
        private final List<String> topics = new CopyOnWriteArrayList<>();

        @Override
        public void onMessage(Message<String> message) {
            topics.add(message.getMessageObject());
        }

        @Override
        public void entryAdded(EntryEvent<String, String> event) {
            events.add(new Delivery(event.getKey(), event.getValue()));
        }

        List<Delivery> deliveries(String key) {
            return events.stream().filter(event -> event.key().equals(key)).toList();
        }
    }
}
