package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.client.HazelcastClientOfflineException;
import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.EntryAddedListener;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.HazelcastClientRegistry;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings.Binding;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.test.context.FilteredClassLoader;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static io.github.javaquasar.hazelcast.toolkit.boot3.Boot3MultiClusterBindingsMeters.KEY;
import static io.github.javaquasar.hazelcast.toolkit.boot3.Boot3MultiClusterBindingsMeters.MAP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class Boot3MultiClusterBindingsTest extends Boot3MultiClusterBindingsSupport {
    private static final String TOPIC = "shared-topic";
    private static final Duration QUIET = Duration.ofMillis(500);
    private final Map<String, IMap<String, String>> maps = new HashMap<>();
    private final Map<String, String> values = new HashMap<>();
    private final List<Delivery> events = new CopyOnWriteArrayList<>();
    private final List<String> advised = new CopyOnWriteArrayList<>();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final Boot3MultiClusterBindingsMeters metrics = new Boot3MultiClusterBindingsMeters(meters, maps);

    @AfterEach
    void closeMeters() {
        meters.close();
    }

    @ParameterizedTest
    @CsvSource({
            "orders,orders,false,false",
            "orders,catalog,true,false",
            "catalog,orders,false,true",
            "catalog,catalog,true,true"
    })
    void routesByBindingRegardlessOfOrderNameOrPrimary(String defaultId, String first, boolean misleadingName,
                                                      boolean primaryPeer) throws IOException {
        run(defaultId, first, misleadingName, primaryPeer, registry -> {
            publishAndCheck(registry, "orders");
            publishAndCheck(registry, "catalog");
            assertThat(advised).containsExactlyInAnyOrder("entryAdded", "onMessage");
            values.forEach((id, value) -> maps.get(id).put(KEY, value));
            for (String id : IDS) {
                assertThat(memberMap(id).get(KEY)).isEqualTo(values.get(id));
            }
            metrics.assertIndependentHits(values);
            maps.get("orders").put(KEY, "updated");
            assertThat(memberMap("orders").get(KEY)).isEqualTo("updated");
            assertThat(memberMap("catalog").get(KEY)).isEqualTo(values.get("catalog"));
            assertThat(maps.get("orders").evict(KEY)).isTrue();
            assertThat(memberMap("orders").get(KEY)).isNull();
            assertThat(memberMap("catalog").get(KEY)).isEqualTo(values.get("catalog"));
            assertThat(maps.get("catalog").get(KEY)).isEqualTo(values.get("catalog"));
        });
    }

    @Test
    void bothOutagesRecoverTheOriginalProxiesListenersAndIndependentMeters() throws IOException {
        run("orders", "catalog", true, true, registry -> {
            values.forEach((id, value) -> memberMap(id).put(KEY, value));
            metrics.assertIndependentHits(values);
            outage(registry, "orders", "catalog");
            outage(registry, "catalog", "orders");
        });
    }

    @Test
    void detachedBindingStaysDetachedAcrossReconnectAndDoubleClose() throws IOException {
        run("catalog", "orders", false, false, registry -> {
            publishAndCheck(registry, "orders");
            publishAndCheck(registry, "catalog");
            assertTimeoutPreemptively(LIFECYCLE, () -> registry.detach("orders"));
            assertThat(registry.status("orders")).isEqualTo("DOWN");
            assertThat(registry.ready()).isFalse();
            assertConnected(registry, "catalog");
            metrics.assertInventory("catalog");
            assertDetached("orders");

            assertTimeoutPreemptively(LIFECYCLE, () -> clusters.stop("orders"));
            assertTimeoutPreemptively(LIFECYCLE, () -> clusters.restart("orders"));
            var newId = localMember("orders").getUuid();
            eventually("borrowed orders client reconnects").until(() -> clients.get("orders").getCluster()
                    .getMembers().stream().anyMatch(member -> member.getUuid().equals(newId)));
            assertDetached("orders");
            assertThat(registry.status("orders")).isEqualTo("DOWN");
            assertThat(registry.ready()).isFalse();
            publishAndCheck(registry, "catalog");
            metrics.assertInventory("catalog");

            assertTimeoutPreemptively(LIFECYCLE, registry::close);
            assertTimeoutPreemptively(LIFECYCLE, registry::close);
            metrics.assertInventory();
            assertDetached("catalog");
        });
    }

    private void run(String defaultId, String first, boolean misleadingName, boolean primaryPeer,
                     Consumer<HazelcastClientRegistry> scenario) throws IOException {
        String peer = other(defaultId);
        String peerName = misleadingName ? "hazelcastInstance" : peer + "Hz";
        var bindings = List.of(first, other(first)).stream().map(id -> id.equals(defaultId)
                ? new Binding(id, id + "Hz", null, List.of())
                : new Binding(id, peerName, null, List.of("explicitListener"))).toList();
        var proxy = new ProxyFactory(new Listener(peer, events));
        proxy.addAdvice((MethodInterceptor) invocation -> {
            String method = invocation.getMethod().getName();
            if (method.equals("entryAdded") || method.equals("onMessage")) {
                advised.add(method);
            }
            return invocation.proceed();
        });
        var explicit = (MessageListener<?>) proxy.getProxy();
        assertThat(AopUtils.isJdkDynamicProxy(explicit)).isTrue();
        var unrelated = meters.counter("application.unrelated");
        for (String id : IDS) {
            values.put(id, id + "-original");
            maps.put(id, clients.get(id).getMap(MAP));
            clients.get(id).getMap("shared-excluded");
            clients.get(id).getMap(id + "-only");
        }
        try (var loader = new FilteredClassLoader("org.springframework.jdbc", "javax.cache",
                "org.springframework.cache.jcache")) {
            application(defaultId, bindings, primaryPeer)
                    .withClassLoader(loader)
                    .withPropertyValues("hazelcast.toolkit.metrics.enabled=true",
                            "hazelcast.toolkit.metrics.near-cache-include=shared-*",
                            "hazelcast.toolkit.metrics.near-cache-exclude=shared-excluded")
                    .withBean("sharedRegistry", SimpleMeterRegistry.class, () -> meters,
                            bean -> bean.setDestroyMethodName(""))
                    .withBean("defaultListener", Listener.class, () -> new Listener(defaultId, events))
                    .withBean("explicitListener", MessageListener.class, () -> explicit)
                    .run(context -> {
                        var registry = assertBindings(context);
                        assertThat(context).doesNotHaveBean(javax.cache.CacheManager.class)
                                .doesNotHaveBean(org.springframework.cache.CacheManager.class)
                                .hasSingleBean(MeterRegistry.class);
                        assertThat(context.getBean(MeterRegistry.class)).isSameAs(meters);
                        if (primaryPeer) {
                            assertThat(context.getBean(HazelcastInstance.class)).isSameAs(clients.get(peer));
                        }
                        for (String id : IDS) {
                            assertThat(registry.diagnostics(id))
                                    .containsEntry("listeners", Map.of("map", 1, "topic", 1, "reliableTopic", 0))
                                    .containsEntry("cacheProviders", List.of());
                        }
                        metrics.assertInventory("orders", "catalog");
                        scenario.accept(registry);
                        assertTimeoutPreemptively(LIFECYCLE, context::close);
                    });
        }
        metrics.assertInventory();
        assertThat(meters.get("application.unrelated").counter()).isSameAs(unrelated);
        for (String id : IDS) {
            assertDetached(id);
        }
    }

    private void outage(HazelcastClientRegistry registry, String lost, String peer) {
        var original = localMember(lost);
        var warmed = maps.get(lost);
        assertTimeoutPreemptively(LIFECYCLE, () -> clusters.stop(lost));
        eventually(lost + " offline").untilAsserted(() -> {
            assertThat(registry.status(lost)).isEqualTo("DOWN");
            assertThat(registry.ready()).isFalse();
            assertConnected(registry, peer);
        });
        String marker = "offline-" + UUID.randomUUID();
        assertThat(registry.client(lost)).isSameAs(clients.get(lost));
        assertThat(clients.get(lost).getLifecycleService().isRunning()).isTrue();
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertThatThrownBy(() -> warmed.put(marker, lost))
                .isInstanceOf(HazelcastClientOfflineException.class));
        assertThat(memberMap(peer).get(marker)).isNull();
        publishAndCheck(registry, peer);
        assertThat(registry.status(lost)).isEqualTo("DOWN");
        assertThat(registry.ready()).isFalse();

        assertTimeoutPreemptively(LIFECYCLE, () -> clusters.restart(lost));
        assertThat(localMember(lost).getAddress()).isEqualTo(original.getAddress());
        assertThat(localMember(lost).getUuid()).isNotEqualTo(original.getUuid());
        values.put(lost, lost + "-replacement");
        memberMap(lost).put(KEY, values.get(lost));
        eventually(lost + " reconnected").untilAsserted(() -> {
            assertConnected(registry, lost);
            assertConnected(registry, peer);
            assertThat(registry.ready()).isTrue();
        });
        assertThat(registry.client(lost)).isSameAs(clients.get(lost));
        assertThat(warmed.get(KEY)).isEqualTo(values.get(lost));
        assertThat(memberMap(lost).get(marker)).isNull();
        assertThat(memberMap(peer).get(marker)).isNull();

        // Re-registration can trail connection readiness. Never retry the measured token.
        String probe = "probe-" + UUID.randomUUID();
        eventually(lost + " listeners restored").until(() -> {
            String key = probe + UUID.randomUUID();
            memberMap(lost).put(key, probe);
            clusters.member(lost).getTopic(TOPIC).publish(probe);
            return events.contains(new Delivery(lost, "map", probe))
                    && events.contains(new Delivery(lost, "topic", probe));
        });
        publishAndCheck(registry, lost);
        publishAndCheck(registry, peer);
        metrics.assertIndependentHits(values);
    }

    private void publishAndCheck(HazelcastClientRegistry registry, String id) {
        String token = publish(registry.client(id), id);
        eventually(id + " unique map and topic delivery").during(QUIET).untilAsserted(() ->
                assertThat(events).filteredOn(e -> e.token().equals(token)).containsExactlyInAnyOrder(
                        new Delivery(id, "map", token), new Delivery(id, "topic", token)));
    }

    private void assertDetached(String id) {
        String token = publish(clients.get(id), id);
        eventually(id + " no callbacks").during(QUIET).untilAsserted(() ->
                assertThat(events).noneMatch(e -> e.token().equals(token)));
    }

    private String publish(HazelcastInstance client, String id) {
        String token = id + "-" + UUID.randomUUID();
        var map = client.<String, String>getMap(MAP);
        map.put(token, token);
        assertThat(map.get(token)).isEqualTo(token);
        assertThat(memberMap(id).get(token)).isEqualTo(token);
        client.getTopic(TOPIC).publish(token);
        return token;
    }

    private IMap<String, String> memberMap(String id) {
        return clusters.member(id).getMap(MAP);
    }

    private static String other(String id) {
        return id.equals("orders") ? "catalog" : "orders";
    }

    private record Delivery(String id, String route, String token) {}

    @HzIMapListener(map = MAP)
    @HzTopicListener(topic = TOPIC)
    private record Listener(String id, List<Delivery> events)
            implements EntryAddedListener<String, String>, MessageListener<String> {
        @Override
        public void entryAdded(EntryEvent<String, String> event) {
            events.add(new Delivery(id, "map", event.getValue()));
        }

        @Override
        public void onMessage(Message<String> message) {
            events.add(new Delivery(id, "topic", message.getMessageObject()));
        }
    }
}
