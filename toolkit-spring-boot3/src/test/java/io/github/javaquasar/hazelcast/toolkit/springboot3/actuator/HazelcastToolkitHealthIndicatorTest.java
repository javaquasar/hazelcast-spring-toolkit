package io.github.javaquasar.hazelcast.toolkit.springboot3.actuator;

import com.hazelcast.client.Client;
import com.hazelcast.cluster.Cluster;
import com.hazelcast.cluster.ClusterState;
import com.hazelcast.cluster.Endpoint;
import com.hazelcast.cluster.Member;
import com.hazelcast.config.Config;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent;
import com.hazelcast.core.LifecycleListener;
import com.hazelcast.core.LifecycleService;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastHealthAutoConfiguration;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HazelcastToolkitHealthIndicatorTest {

    @Test
    void reconnectAllowsNewReadButInvalidatesOverlappingRead() throws Exception {
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var reads = new AtomicInteger();
        var listener = new AtomicReference<LifecycleListener>();
        var service = mock(LifecycleService.class);
        when(service.isRunning()).thenReturn(true);
        when(service.addLifecycleListener(any())).thenAnswer(call -> {
            listener.set(call.getArgument(0));
            return UUID.randomUUID();
        });
        var endpoint = mock(Client.class);
        when(endpoint.getSocketAddress()).thenReturn(new InetSocketAddress("127.0.0.1", 5701));
        var cluster = mock(Cluster.class);
        when(cluster.getMembers()).thenAnswer(call -> {
            if (reads.incrementAndGet() == 1) {
                entered.countDown();
                assertThat(resume.await(10, TimeUnit.SECONDS)).isTrue();
            }
            return Set.of(member(false));
        });
        var client = mock(HazelcastInstance.class);
        when(client.getName()).thenReturn("client");
        when(client.getLocalEndpoint()).thenReturn(endpoint);
        when(client.getLifecycleService()).thenReturn(service);
        when(client.getCluster()).thenReturn(cluster);

        var workers = Executors.newFixedThreadPool(2);
        try (var indicator = new HazelcastToolkitHealthIndicator(client, true)) {
            var old = workers.submit(indicator::health);
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            try {
                var fresh = workers.submit(() -> {
                    listener.get().stateChanged(new LifecycleEvent(LifecycleEvent.LifecycleState.CLIENT_DISCONNECTED));
                    listener.get().stateChanged(new LifecycleEvent(LifecycleEvent.LifecycleState.CLIENT_CONNECTED));
                    return indicator.health();
                });
                assertThat(fresh.get(5, TimeUnit.SECONDS).getStatus()).isEqualTo(Status.UP);
            } finally {
                resume.countDown();
            }
            var interrupted = old.get(5, TimeUnit.SECONDS);
            assertThat(interrupted.getStatus()).isEqualTo(Status.DOWN);
            assertThat(interrupted.getDetails()).containsEntry("connected", false)
                    .containsEntry("reason", "CLIENT_DISCONNECTED").containsEntry("clusterState", "unknown")
                    .containsEntry("memberCount", -1).containsEntry("dataMemberCount", -1)
                    .containsEntry("liteMemberCount", -1);
            assertThat(reads.get()).isEqualTo(2);
        } finally {
            resume.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    void missingClientSocketSuppressesStaleMembershipWithoutAnEvent() {
        Client endpoint = mock(Client.class);
        HazelcastInstance client = hazelcastInstance(true, endpoint, () -> Set.of(member(false)));

        try (var indicator = new HazelcastToolkitHealthIndicator(client, true)) {
            Health down = indicator.health();
            assertThat(down.getStatus()).isEqualTo(Status.DOWN);
            assertThat(down.getDetails()).containsEntry("lifecycleRunning", true)
                    .containsEntry("connected", false).containsEntry("reason", "CLIENT_DISCONNECTED")
                    .containsEntry("memberCount", -1).containsEntry("dataMemberCount", -1)
                    .containsEntry("liteMemberCount", -1);

            when(endpoint.getSocketAddress()).thenReturn(new InetSocketAddress("127.0.0.1", 5701));
            Health recovered = indicator.health();
            assertThat(recovered.getStatus()).isEqualTo(Status.UP);
            assertThat(recovered.getDetails()).containsEntry("connected", true)
                    .containsEntry("dataMemberCount", 1).doesNotContainKey("reason");
        }
    }

    @Test
    void reconnectDuringSocketInspectionRejectsOnlyTheInterruptedRead() {
        var listener = new AtomicReference<LifecycleListener>();
        var service = mock(LifecycleService.class);
        when(service.isRunning()).thenReturn(true);
        when(service.addLifecycleListener(any())).thenAnswer(call -> {
            listener.set(call.getArgument(0));
            return UUID.randomUUID();
        });
        var endpoint = mock(Client.class);
        var lookups = new AtomicInteger();
        when(endpoint.getSocketAddress()).thenAnswer(call -> {
            if (lookups.incrementAndGet() == 1) {
                listener.get().stateChanged(new LifecycleEvent(LifecycleEvent.LifecycleState.CLIENT_DISCONNECTED));
            }
            listener.get().stateChanged(new LifecycleEvent(LifecycleEvent.LifecycleState.CLIENT_CONNECTED));
            return new InetSocketAddress("127.0.0.1", 5701);
        });
        var reads = new AtomicInteger();
        var delegate = hazelcastInstance(true, endpoint, () -> {
            reads.incrementAndGet();
            return Set.of(member(false));
        });
        var client = proxy(HazelcastInstance.class, (proxy, method, args) ->
                "getLifecycleService".equals(method.getName()) ? service : method.invoke(delegate, args));
        try (var indicator = new HazelcastToolkitHealthIndicator(client, true)) {
            assertThat(indicator.health().getDetails()).containsEntry("reason", "CLIENT_DISCONNECTED");
            assertThat(reads.get()).isZero();
            // The extra CONNECTED in the second lookup must not invalidate an uninterrupted observation.
            assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
            assertThat(reads.get()).isOne();
        }
    }

    @Test
    void disconnectOverridesStaleMembershipAndCloseRemovesOnlyOurListenerOnce() {
        UUID id = UUID.randomUUID();
        AtomicReference<LifecycleListener> listener = new AtomicReference<>();
        AtomicInteger removals = new AtomicInteger();
        LifecycleService service = proxy(LifecycleService.class, (proxy, method, args) -> switch (method.getName()) {
            case "isRunning" -> true;
            case "addLifecycleListener" -> {
                listener.set((LifecycleListener) args[0]);
                yield id;
            }
            case "removeLifecycleListener" -> {
                assertThat(args[0]).isEqualTo(id);
                removals.incrementAndGet();
                yield true;
            }
            default -> defaultValue(method.getReturnType());
        });
        HazelcastInstance stale = hazelcastInstance(true, 1, false, false);
        HazelcastInstance client = proxy(HazelcastInstance.class, (proxy, method, args) ->
                "getLifecycleService".equals(method.getName()) ? service : method.invoke(stale, args));
        var indicator = new HazelcastHealthAutoConfiguration().hazelcastToolkitHealthIndicator(client);
        try (indicator) {
            assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
            listener.get().stateChanged(new LifecycleEvent(LifecycleEvent.LifecycleState.CLIENT_DISCONNECTED));
            Health down = indicator.health();
            assertThat(down.getStatus()).isEqualTo(Status.DOWN);
            assertThat(down.getDetails()).containsEntry("connected", false).containsEntry("memberCount", -1);
            listener.get().stateChanged(new LifecycleEvent(LifecycleEvent.LifecycleState.CLIENT_CONNECTED));
            assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
        }
        indicator.close();
        assertThat(removals.get()).isEqualTo(1);
    }

    @Test
    void reportsUpWhenLifecycleRunsAndMembersAreVisible() {
        Health health = new HazelcastToolkitHealthIndicator(hazelcastInstance(true, 1, false)).health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("instanceName", "test-hazelcast");
        assertThat(health.getDetails()).containsEntry("mode", "member");
        assertThat(health.getDetails()).containsEntry("clusterName", "test-cluster");
        assertThat(health.getDetails()).containsEntry("lifecycleRunning", true);
        assertThat(health.getDetails()).containsEntry("clusterState", "ACTIVE");
        assertThat(health.getDetails()).containsEntry("memberCount", 1);
        assertThat(health.getDetails()).containsEntry("dataMemberCount", 1)
                .containsEntry("liteMemberCount", 0).containsEntry("liteMember", false);
    }

    @Test
    void liteOnlyMemberIsUpUnlessDataReadinessIsRequired() {
        Member local = member(true);
        HazelcastInstance lite = hazelcastInstance(true, local, () -> Set.of(local));
        Health health = new HazelcastToolkitHealthIndicator(lite).health();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("liteMember", true)
                .containsEntry("memberCount", 1).containsEntry("dataMemberCount", 0)
                .containsEntry("liteMemberCount", 1).doesNotContainKey("reason");

        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class, HazelcastHealthAutoConfiguration.class))
                .withBean(HazelcastInstance.class, () -> lite)
                .withPropertyValues("hazelcast.toolkit.health.enabled=true");
        runner.run(context -> assertThat(context.getBean(HazelcastToolkitHealthIndicator.class)
                .health().getStatus()).isEqualTo(Status.UP));
        runner.withPropertyValues("hazelcast.toolkit.health.require-data-member=true").run(context -> {
            Health strict = context.getBean(HazelcastToolkitHealthIndicator.class).health();
            assertThat(strict.getStatus()).isEqualTo(Status.DOWN);
            assertThat(strict.getDetails()).containsEntry("reason", "NO_DATA_MEMBERS");
        });
    }

    @Test
    void healthAutoConfigurationAlsoWorksWithOnlyAnExternalInstance() {
        Member local = member(true);
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HazelcastHealthAutoConfiguration.class))
                .withBean(HazelcastInstance.class, () -> hazelcastInstance(true, local, () -> Set.of(local)))
                .withPropertyValues("hazelcast.toolkit.health.enabled=true",
                        "hazelcast.toolkit.health.require-data-member=true")
                .run(context -> assertThat(context.getBean(HazelcastToolkitHealthIndicator.class)
                        .health().getDetails()).containsEntry("reason", "NO_DATA_MEMBERS"));
    }

    @Test
    void clientCanBeConnectedWithoutDataMembers() {
        HazelcastInstance client = hazelcastInstance(true, null, () -> Set.of(member(true)));
        Health health = new HazelcastToolkitHealthIndicator(client, true).health();
        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("connected", true)
                .containsEntry("reason", "NO_DATA_MEMBERS").doesNotContainKey("liteMember");
    }

    @Test
    void strictClientUsesOneViewPerCheckAndRecoversAfterUnavailableMembership() {
        AtomicInteger reads = new AtomicInteger();
        HazelcastInstance client = hazelcastInstance(true, null, () -> switch (reads.incrementAndGet()) {
            case 1 -> Set.of();
            case 2 -> throw new IllegalStateException("membership unavailable");
            default -> Set.of(member(false));
        });
        HazelcastToolkitHealthIndicator indicator = new HazelcastToolkitHealthIndicator(client, true);
        Health empty = indicator.health();
        assertThat(empty.getStatus()).isEqualTo(Status.DOWN);
        assertThat(empty.getDetails()).containsEntry("connected", false).containsEntry("memberCount", 0)
                .containsEntry("dataMemberCount", 0).containsEntry("liteMemberCount", 0)
                .containsEntry("reason", "NO_MEMBERS");
        Health unavailable = indicator.health();
        assertThat(unavailable.getStatus()).isEqualTo(Status.DOWN);
        assertThat(unavailable.getDetails()).containsEntry("connected", false).containsEntry("memberCount", -1)
                .containsEntry("dataMemberCount", -1).containsEntry("liteMemberCount", -1)
                .containsEntry("reason", "MEMBERSHIP_UNAVAILABLE");
        Health recovered = indicator.health();
        assertThat(recovered.getStatus()).isEqualTo(Status.UP);
        assertThat(recovered.getDetails()).containsEntry("connected", true)
                .containsEntry("dataMemberCount", 1).doesNotContainKey("reason");
        assertThat(reads.get()).isEqualTo(3);
    }

    @Test
    void reportsClientModeAndConnectedStateWhenLocalEndpointIsNotMember() {
        Health health = new HazelcastToolkitHealthIndicator(hazelcastInstance(true, 1, false, false)).health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("mode", "client");
        assertThat(health.getDetails()).containsEntry("clusterName", "test-cluster");
        assertThat(health.getDetails()).containsEntry("memberCount", 1);
        assertThat(health.getDetails()).containsEntry("connected", true);
    }

    @Test
    void reportsClientModeAsDisconnectedWhenClusterInspectionFails() {
        Health health = new HazelcastToolkitHealthIndicator(hazelcastInstance(true, 1, true, false)).health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("mode", "client");
        assertThat(health.getDetails()).containsEntry("clusterName", "test-cluster");
        assertThat(health.getDetails()).containsEntry("lifecycleRunning", true);
        assertThat(health.getDetails()).containsEntry("clusterState", "unknown");
        assertThat(health.getDetails()).containsEntry("memberCount", -1);
        assertThat(health.getDetails()).containsEntry("connected", false);
    }

    @Test
    void reportsDownWhenLifecycleIsStopped() {
        Health health = new HazelcastToolkitHealthIndicator(hazelcastInstance(false, 1, false)).health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("lifecycleRunning", false);
        assertThat(health.getDetails()).containsEntry("memberCount", 1);
    }

    @Test
    void reportsDownWhenNoMembersAreVisible() {
        Health health = new HazelcastToolkitHealthIndicator(hazelcastInstance(true, 0, false)).health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("lifecycleRunning", true);
        assertThat(health.getDetails()).containsEntry("memberCount", 0);
    }

    @Test
    void reportsDownWhenClusterInspectionFails() {
        Health health = new HazelcastToolkitHealthIndicator(hazelcastInstance(true, 1, true)).health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("instanceName", "test-hazelcast");
        assertThat(health.getDetails()).containsEntry("clusterState", "unknown");
        assertThat(health.getDetails()).containsEntry("memberCount", -1);
    }

    private static HazelcastInstance hazelcastInstance(boolean running, int memberCount, boolean failCluster) {
        return hazelcastInstance(running, memberCount, failCluster, true);
    }

    private static HazelcastInstance hazelcastInstance(boolean running, int memberCount, boolean failCluster, boolean memberMode) {
        Member member = member(false);
        return hazelcastInstance(running, memberMode ? member : null,
                failCluster ? null : () -> memberCount > 0 ? Set.of(member) : Set.of());
    }

    private static HazelcastInstance hazelcastInstance(boolean running, Endpoint local, Supplier<Set<Member>> members) {
        LifecycleService lifecycleService = proxy(LifecycleService.class, (proxy, method, args) -> {
            if ("isRunning".equals(method.getName())) {
                return running;
            }
            return defaultValue(method.getReturnType());
        });
        Cluster cluster = proxy(Cluster.class, (proxy, method, args) -> {
            if ("getMembers".equals(method.getName())) {
                return members.get();
            }
            if ("getClusterState".equals(method.getName())) {
                return ClusterState.ACTIVE;
            }
            return defaultValue(method.getReturnType());
        });
        return proxy(HazelcastInstance.class, (proxy, method, args) -> {
            if ("getName".equals(method.getName())) {
                return "test-hazelcast";
            }
            if ("getLifecycleService".equals(method.getName())) {
                return lifecycleService;
            }
            if ("getCluster".equals(method.getName())) {
                if (members == null) {
                    throw new IllegalStateException("cluster unavailable");
                }
                return cluster;
            }
            if ("getMap".equals(method.getName())) {
                throw new AssertionError("Health must not access maps");
            }
            if ("getConfig".equals(method.getName())) {
                Config config = new Config();
                config.setClusterName("test-cluster");
                return config;
            }
            if ("getLocalEndpoint".equals(method.getName())) {
                return local != null ? local : proxy(method.getReturnType(), (endpointProxy, endpointMethod, endpointArgs) ->
                        defaultValue(endpointMethod.getReturnType()));
            }
            return defaultValue(method.getReturnType());
        });
    }

    private static Member member(boolean lite) {
        return proxy(Member.class, (proxy, method, args) ->
                "isLiteMember".equals(method.getName()) ? lite : defaultValue(method.getReturnType()));
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }

    private static Object defaultValue(Class<?> returnType) {
        return switch (returnType.getName()) {
            case "boolean" -> false;
            case "int" -> 0;
            case "long" -> 0L;
            default -> null;
        };
    }
}
