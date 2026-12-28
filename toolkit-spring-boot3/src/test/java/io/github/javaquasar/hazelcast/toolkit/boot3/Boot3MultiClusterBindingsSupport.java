package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.client.Client;
import com.hazelcast.cluster.Member;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.HazelcastClientRegistry;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings.Binding;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
abstract class Boot3MultiClusterBindingsSupport {
    static final Duration LIFECYCLE = Duration.ofSeconds(10);
    static final List<String> IDS = List.of("orders", "catalog");
    final MultiClusterFixture clusters = new MultiClusterFixture();
    final Map<String, HazelcastInstance> clients = new HashMap<>();

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Application {}

    @BeforeEach
    void connect() {
        for (String id : IDS) {
            assertTimeoutPreemptively(LIFECYCLE, () -> clusters.restart(id));
            // Keep the handle for cleanup even if a slow connect exceeds its budget.
            assertTimeout(LIFECYCLE, () -> {
                clients.put(id, clusters.createClient(id));
            });
        }
        assertThat(localMember("orders").getUuid()).isNotEqualTo(localMember("catalog").getUuid());
    }

    @AfterEach
    void shutdown() {
        try {
            assertAll(clients.values().stream().map(client ->
                    () -> assertTimeoutPreemptively(LIFECYCLE, client::shutdown)));
        } finally {
            clusters.close();
        }
    }

    ApplicationContextRunner application(String defaultId, List<Binding> bindings, boolean primaryPeer) {
        var runner = new ApplicationContextRunner()
                .withUserConfiguration(Application.class)
                .withPropertyValues("hazelcast.toolkit.multi-client.enabled=true",
                        "management.metrics.use-global-registry=false")
                .withBean(MultiClientBindings.class, () -> new MultiClientBindings(defaultId, bindings));
        for (Binding binding : bindings) {
            runner = runner.withBean(binding.clientBean(), HazelcastInstance.class, () -> clients.get(binding.id()),
                    bean -> {
                        bean.setPrimary(primaryPeer && !binding.id().equals(defaultId));
                        bean.setDestroyMethodName("");
                    });
        }
        return runner;
    }

    HazelcastClientRegistry assertBindings(AssertableApplicationContext context) {
        assertThat(context).hasNotFailed().hasSingleBean(HazelcastClientRegistry.class);
        var registry = context.getBean(HazelcastClientRegistry.class);
        var bindings = context.getBean(MultiClientBindings.class);
        assertThat(context.getBeansOfType(HazelcastInstance.class)).hasSize(2);
        for (Binding binding : bindings.bindings()) {
            String id = binding.id();
            assertThat(context.getBean(binding.clientBean())).isSameAs(clients.get(id));
            assertThat(registry.client(id)).isSameAs(clients.get(id));
            var inventory = Set.copyOf(clusters.member(id).getDistributedObjects());
            eventually(id + " connected").untilAsserted(() -> assertConnected(registry, id));
            assertThat(clusters.member(id).getDistributedObjects()).containsExactlyInAnyOrderElementsOf(inventory);
        }
        assertThat(registry.ready()).isTrue();
        return registry;
    }

    void assertConnected(HazelcastClientRegistry registry, String id) {
        assertThat(registry.status(id)).isEqualTo("UP");
        assertThat(clusters.member(id).getClientService().getConnectedClients())
                .extracting(Client::getUuid).containsExactly(clients.get(id).getLocalEndpoint().getUuid());
        assertThat(clients.get(id).getCluster().getMembers()).extracting(Member::getUuid)
                .containsExactly(localMember(id).getUuid());
    }

    Member localMember(String id) {
        return clusters.member(id).getCluster().getLocalMember();
    }

    static ConditionFactory eventually(String alias) {
        return await(alias).pollInterval(Duration.ofMillis(100)).atMost(Duration.ofSeconds(20));
    }
}
