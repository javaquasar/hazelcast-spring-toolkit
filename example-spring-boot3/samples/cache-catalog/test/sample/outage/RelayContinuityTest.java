package sample.outage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.Socket;
import java.net.ServerSocket;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.core.LifecycleEvent.LifecycleState;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@Timeout(25)
class RelayContinuityTest {
    @Test
    void restoredReaderDoesNotProveContinuity() throws Exception {
        var window = LocalExpiryScenario.runCase("replaced", 0, true, false,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(20), relay -> {});
        assertThat(window.current()).isGreaterThan(window.original());
        assertThatThrownBy(() -> window.verify(false)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("inconclusive");
    }

    @Test
    void lateCallbacksBeforeShutdownInvalidateEitherRoute() throws Exception {
        try (var relay = new LoopbackRelay(1)) {
            for (String route : new String[]{"reader", "direct"}) {
                var log = new LocalExpiryScenario.Log("late", UUID.randomUUID(), System.nanoTime());
                var events = new LocalExpiryScenario.Events(log, route, new ClientConfig(), relay);
                var release = new CountDownLatch(1);
                var callback = new Thread(() -> {
                    try {
                        release.await();
                        events.add(LifecycleState.CLIENT_DISCONNECTED);
                        events.add(LifecycleState.CLIENT_CONNECTED);
                        events.add(LifecycleState.SHUTTING_DOWN);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
                callback.start();
                try {
                    events.requireQuiet();
                    events.beginShutdown();
                    release.countDown();
                    assertThatThrownBy(events::requireDrained).isInstanceOf(AssertionError.class)
                            .hasMessageContaining("unexpected " + route);
                } finally {
                    release.countDown();
                    callback.join(2000);
                    assertThat(callback.isAlive()).isFalse();
                }
            }
        }
    }

    @Test
    void prematureOrRepeatedShutdownIsNotAnObservationBoundary() throws Exception {
        try (var relay = new LoopbackRelay(1)) {
            for (boolean premature : new boolean[]{true, false}) {
                var events = new LocalExpiryScenario.Events(new LocalExpiryScenario.Log("stop", UUID.randomUUID(),
                        System.nanoTime()), "reader", new ClientConfig(), relay);
                if (premature) events.add(LifecycleState.SHUTTING_DOWN);
                events.beginShutdown();
                events.add(LifecycleState.SHUTTING_DOWN);
                if (!premature) events.add(LifecycleState.SHUTTING_DOWN);
                assertThatThrownBy(events::requireDrained).isInstanceOf(AssertionError.class);
            }
        }
    }

    @Test
    void cannotBlockAnAlreadyLostPairOrGuessTheReader() throws Exception {
        try (var target = new ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"));
             var relay = new LoopbackRelay(target.getLocalPort())) {
            var unknown = new InetSocketAddress("127.0.0.1", 1);
            assertThatThrownBy(() -> relay.checkpoint("BASE", unknown)).isInstanceOf(AssertionError.class);
            target.setSoTimeout(2000);
            int port = Integer.parseInt(relay.address().split(":")[1]);
            long original;
            try (var first = new Socket("127.0.0.1", port); var upstream = target.accept()) {
                var endpoint = (InetSocketAddress) upstream.getRemoteSocketAddress();
                assertThatThrownBy(() -> relay.checkpoint("BASE", unknown)).isInstanceOf(AssertionError.class);
                original = relay.checkpoint("BASE", endpoint);
                try (var extra = new Socket("127.0.0.1", port); var other = target.accept()) {
                    assertThatThrownBy(() -> relay.checkpoint("END", endpoint)).isInstanceOf(AssertionError.class);
                }
            }
            await().atMost(2, TimeUnit.SECONDS).until(() -> relay.history().stream()
                    .filter(line -> line.contains(" CLOSE ")).count() == 2);
            assertThatThrownBy(() -> relay.block(original)).isInstanceOf(AssertionError.class);
        }
    }

    @Test
    void extraSocketIsNotADisconnect() throws Exception {
        LocalExpiryScenario.runCase("extra", 0, false, false, System.nanoTime() + TimeUnit.SECONDS.toNanos(20), relay -> {
            long opened = relay.openedConnections();
            int port;
            try (var extra = new Socket("127.0.0.1", Integer.parseInt(relay.address().split(":")[1]))) {
                port = extra.getLocalPort();
                await().atMost(2, TimeUnit.SECONDS).until(() -> relay.hasDownstream(port));
            }
            await().atMost(2, TimeUnit.SECONDS).until(() -> !relay.hasDownstream(port));
            assertThat(relay.openedConnections()).isGreaterThan(opened);
        });
    }
}
