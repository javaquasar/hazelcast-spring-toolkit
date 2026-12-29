package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.client.Client;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.HazelcastClientOfflineException;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent.LifecycleState;
import com.hazelcast.map.IMap;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import sample.books.BoundedBookRead;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeoutException;

import static io.github.javaquasar.hazelcast.toolkit.boot3.Boot3ClientResilienceIntegrationTest.contextRunner;
import static io.github.javaquasar.hazelcast.toolkit.boot3.Boot3ClientResilienceIntegrationTest.eventually;
import static io.github.javaquasar.hazelcast.toolkit.boot3.Boot3ClientResilienceIntegrationTest.newClients;
import static io.github.javaquasar.hazelcast.toolkit.boot3.Boot3ClientResilienceIntegrationTest.portOf;
import static io.github.javaquasar.hazelcast.toolkit.boot3.Boot3ClientResilienceIntegrationTest.startMember;
import static io.github.javaquasar.hazelcast.toolkit.boot3.Boot3ClientResilienceIntegrationTest.trackLifecycle;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;

@Timeout(75)
class OperationBudgetIntegrationTest {

    private static final Duration READ_BUDGET = Duration.ofSeconds(1);
    // Allow scheduling slack while staying below the fixture's five-second invocation timeout.
    private static final Duration READ_WATCHDOG = Duration.ofSeconds(4);
    private static final Duration RECOVERY_BUDGET = Duration.ofSeconds(10);

    @RepeatedTest(3)
    void reconnectOnTimesOutThenReadsFreshDataOnTheSameClient() {
        verifyRecovery(ReconnectMode.ON);
    }

    @RepeatedTest(3)
    void reconnectAsyncPropagatesOfflineThenReadsFreshDataOnTheSameClient() {
        verifyRecovery(ReconnectMode.ASYNC);
    }

    @RepeatedTest(3)
    void rawSyncReadOutlivesTheBudgetAndOwnerClosesDuringReconnect() {
        try (var fixture = new OutageFixture()) {
            fixture.runner(ReconnectMode.ON).run(context -> {
                assertThat(context).hasSingleBean(HazelcastInstance.class);
                var client = context.getBean(HazelcastInstance.class);
                var map = fixture.warmProxy(client);
                var transitions = trackLifecycle(client);
                ThreadPoolExecutor executor = BoundedBookRead.newExecutor(1, 1);
                try {
                    var reader = new BoundedBookRead(client, executor, 1);
                    fixture.disconnect(client, transitions);
                    assertOnTimeout(reader);
                } finally {
                    stopExecutor(executor);
                }
                fixture.assertDisconnected(client, transitions);

                var raw = new FutureTask<>(() -> map.get("uncached-raw"));
                var rawCaller = new Thread(raw, fixture.clusterName + "-raw-caller");
                rawCaller.start();
                try {
                    eventually("raw caller entered Hazelcast or completed").until(() -> {
                        Thread.State state = rawCaller.getState();
                        return state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING || raw.isDone();
                    });
                    assertThrows(TimeoutException.class, () -> raw.get(READ_BUDGET.toNanos(), NANOSECONDS));
                    fixture.assertDisconnected(client, transitions);
                } finally {
                    try {
                        assertTimeout(Duration.ofSeconds(10), context::close);
                    } finally {
                        rawCaller.join(5_000);
                        assertThat(rawCaller.isAlive()).as("raw caller stopped after client shutdown").isFalse();
                    }
                }

                assertThat(client.getLifecycleService().isRunning()).isFalse();
                assertThat(transitions).containsExactly(LifecycleState.CLIENT_DISCONNECTED,
                        LifecycleState.SHUTTING_DOWN, LifecycleState.SHUTDOWN);
                var replacement = fixture.restore();
                eventually("closed context does not reconnect").during(Duration.ofSeconds(1)).untilAsserted(() -> {
                    assertThat(replacement.getClientService().getConnectedClients()).isEmpty();
                    assertThat(newClients(fixture.existingClients)).isEmpty();
                });
            });
        }
    }

    private static void verifyRecovery(ReconnectMode mode) {
        try (var fixture = new OutageFixture()) {
            fixture.runner(mode).run(context -> {
                assertThat(context).hasSingleBean(HazelcastInstance.class);
                var client = context.getBean(HazelcastInstance.class);
                UUID clientId = client.getLocalEndpoint().getUuid();
                var map = fixture.warmProxy(client);
                var transitions = trackLifecycle(client);

                ThreadPoolExecutor executor = BoundedBookRead.newExecutor(1, 1);
                IMap<String, String> replacementMap;
                try {
                    // The original ON invocation may still occupy a slot when the sentinel is read.
                    var reader = new BoundedBookRead(client, executor, 2);
                    fixture.disconnect(client, transitions);
                    if (mode == ReconnectMode.ON) {
                        assertOnTimeout(reader);
                    } else {
                        assertTimeout(READ_WATCHDOG, () -> {
                            assertThrows(HazelcastClientOfflineException.class, () ->
                                    reader.find("uncached-bounded", READ_BUDGET));
                        });
                    }
                    fixture.assertDisconnected(client, transitions);

                    var replacement = fixture.restore();
                    eventually("original client reconnects to replacement").untilAsserted(() -> {
                        assertThat(transitions).containsExactly(LifecycleState.CLIENT_DISCONNECTED,
                                LifecycleState.CLIENT_CONNECTED);
                        assertThat(newClients(fixture.existingClients)).containsExactly(client);
                        assertThat(replacement.getClientService().getConnectedClients())
                                .extracting(Client::getUuid).containsExactly(clientId);
                    });
                    replacementMap = replacement.getMap(BoundedBookRead.MAP);
                    replacementMap.set("recovery-sentinel", "replacement title");
                    assertThat(reader.find("recovery-sentinel", RECOVERY_BUDGET)).contains("replacement title");
                } finally {
                    stopExecutor(executor);
                }

                assertThat(client.getLifecycleService().isRunning()).isTrue();
                assertThat(newClients(fixture.existingClients)).containsExactly(client);
                replacementMap.set("borrowed-client-sentinel", "still usable");
                assertThat(map.getAsync("borrowed-client-sentinel").toCompletableFuture().get(10, SECONDS))
                        .isEqualTo("still usable");
            });
            assertThat(newClients(fixture.existingClients)).isEmpty();
        }
    }

    private static void assertOnTimeout(BoundedBookRead reader) {
        assertTimeout(READ_WATCHDOG, () -> {
            assertThrows(TimeoutException.class, () -> reader.find("uncached-bounded", READ_BUDGET));
        });
    }

    private static void stopExecutor(ThreadPoolExecutor executor) throws InterruptedException {
        executor.shutdownNow();
        assertThat(executor.awaitTermination(5, SECONDS)).as("owned read executor terminated").isTrue();
    }

    private static final class OutageFixture implements AutoCloseable {

        private final Set<HazelcastInstance> existingClients = Set.copyOf(HazelcastClient.getAllHazelcastClients());
        private final String clusterName = "boot3-operation-budget-" + UUID.randomUUID();
        private final HazelcastInstance member = startMember(clusterName, 0, 0);
        private final int port = portOf(member);
        private HazelcastInstance replacement;

        private ApplicationContextRunner runner(ReconnectMode mode) {
            return contextRunner(clusterName, port, mode);
        }

        private IMap<String, String> warmProxy(HazelcastInstance client) {
            member.<String, String>getMap(BoundedBookRead.MAP).set("warm", "initial title");
            IMap<String, String> proxy = client.getMap(BoundedBookRead.MAP);
            assertThat(proxy.get("warm")).isEqualTo("initial title");
            return proxy;
        }

        private void disconnect(HazelcastInstance client, List<LifecycleState> transitions) {
            member.shutdown();
            eventually("client disconnected before the outage read").untilAsserted(() ->
                    assertDisconnected(client, transitions));
        }

        private void assertDisconnected(HazelcastInstance client, List<LifecycleState> transitions) {
            assertThat(transitions).containsExactly(LifecycleState.CLIENT_DISCONNECTED);
            assertThat(client.getLifecycleService().isRunning()).isTrue();
            assertThat(newClients(existingClients)).containsExactly(client);
        }

        private HazelcastInstance restore() {
            replacement = startMember(clusterName, port, 0);
            return replacement;
        }

        @Override
        public void close() {
            try {
                if (replacement != null) {
                    replacement.shutdown();
                }
            } finally {
                member.shutdown();
            }
        }
    }
}
