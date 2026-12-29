package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HazelcastNearCacheMetricsBinder;
import io.github.javaquasar.hazelcast.toolkit.spring.cache.HazelcastJCacheManagerFactory;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import javax.cache.CacheManager;
import javax.cache.configuration.MutableConfiguration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(90)
class Boot3MultiClusterOwnershipTest {
    @Test
    void lateMemberCannotEscapeCleanupWhenStartupIgnoresInterruption() throws Exception {
        var before = Set.copyOf(Hazelcast.getAllHazelcastInstances());
        var started = new CountDownLatch(1);
        var release = new CompletableFuture<Void>();
        var interrupted = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try (var f = new MultiClusterFixture(false, config -> {
            var instance = Hazelcast.newHazelcastInstance(config);
            started.countDown();
            try {
                interrupted.await(10, SECONDS);
            } catch (InterruptedException ignored) {
                interrupted.countDown();
            }
            release.completeOnTimeout(null, 10, SECONDS).join();
            return instance;
        })) {
            var startup = executor.submit(() -> f.restart("orders"));
            assertThat(started.await(10, SECONDS)).isTrue();
            assertThat(startup.cancel(true)).isTrue();
            assertThat(interrupted.await(5, SECONDS)).isTrue();
            f.close();
            release.complete(null);
            executor.shutdown();
            assertThat(executor.awaitTermination(10, SECONDS)).isTrue();
            assertThat(Hazelcast.getAllHazelcastInstances()).containsExactlyInAnyOrderElementsOf(before);
        } finally {
            release.complete(null);
            executor.shutdownNow();
        }
    }

    @Test
    void borrowedClientOutlivesItsOwnedManagerAndRejectsAnUnrelatedManager() {
        try (var f = new MultiClusterFixture()) {
            var external = f.createClient("catalog");
            try {
                f.borrow("catalog", external, null);
                var context = f.open("orders");
                assertThatThrownBy(() -> f.borrow("catalog", external, f.manager("orders")))
                        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("do not match");
                var owned = f.manager("catalog");
                context.close();
                assertThat(owned.isClosed()).isTrue();
                external.getMap("live").put("probe", "alive");
                assertThat(f.member("catalog").getMap("live").get("probe")).isEqualTo("alive");
            } finally {
                external.shutdown();
            }
        }
    }

    @Test
    void failureDuringSecondConnectionRollsBackTheFirst() {
        var before = Set.copyOf(HazelcastClient.getAllHazelcastClients());
        try (var f = new MultiClusterFixture(); var app = new AnnotationConfigApplicationContext()) {
            f.configure(app, "orders");
            var owned = new AtomicReference<HazelcastInstance>();
            var manager = new AtomicReference<CacheManager>();
            ((org.springframework.beans.factory.support.AbstractBeanDefinition)
                    app.getBeanFactory().getBeanDefinition("catalog")).setInstanceSupplier(() -> {
                owned.set(f.client("orders"));
                manager.set(f.manager("orders"));
                throw new IllegalStateException("second connection failed");
            });
            assertThatThrownBy(app::refresh).hasRootCauseMessage("second connection failed");
            assertThat(owned.get().getLifecycleService().isRunning()).isFalse();
            assertThat(manager.get().isClosed()).isTrue();
            assertThat(HazelcastClient.getAllHazelcastClients()).containsExactlyInAnyOrderElementsOf(before);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void borrowedResourcesSurviveNormalCloseAndFailureAfterRegistration(boolean fail) throws Exception {
        var before = Set.copyOf(HazelcastClient.getAllHazelcastClients());
        try (var f = new MultiClusterFixture()) {
            var external = f.createClient("catalog");
            var registry = new SimpleMeterRegistry();
            try (var supplied = HazelcastJCacheManagerFactory.create(external, Mode.CLIENT);
                 var app = new AnnotationConfigApplicationContext()) {
                var unrelated = registry.counter("unrelated");
                var cache = supplied.createCache("external", new MutableConfiguration<String, String>());
                var events = new RecordingListener();
                var peer = new RecordingListener();
                var control = new LinkedBlockingQueue<String>();
                var topic = external.<String>getTopic("owned-events");
                var controlId = topic.addMessageListener(event -> control.add(event.getMessageObject()));
                f.borrow("catalog", external, supplied);
                f.listen("catalog", events);
                f.listen("orders", peer);
                f.configure(app, "orders");
                var manager = new AtomicReference<CacheManager>();
                var client = new AtomicReference<HazelcastInstance>();
                app.registerBean("binder", HazelcastNearCacheMetricsBinder.class, () -> {
                    external.getMap("shared-map");
                    var binder = new HazelcastNearCacheMetricsBinder(supplied, external, List.of("shared-map"), List.of());
                    binder.bindTo(registry);
                    return binder;
                });
                app.registerBean("probe", SmartInitializingSingleton.class, () -> () -> {
                    manager.set(f.manager("orders"));
                    client.set(f.client("orders"));
                    assertThat(f.manager("catalog")).isSameAs(supplied);
                    assertThat(app.getBean("catalogRegistrar", HzListenersAutoRegistrar.class).registrationCounts())
                            .containsEntry("topic", 1);
                    assertThat(registry.getMeters()).hasSize(9);
                    topic.publish("before");
                    client.get().getTopic("owned-events").publish("peer");
                    try {
                        assertThat(peer.messages.poll(5, SECONDS)).isEqualTo("peer");
                        assertThat(events.messages.poll(5, SECONDS)).isEqualTo("before");
                        assertThat(control.poll(5, SECONDS)).isEqualTo("before");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(interrupted);
                    }
                    if (fail) throw new IllegalStateException("after registration");
                });
                if (fail) {
                    assertThatThrownBy(app::refresh).hasMessageContaining("after registration");
                } else {
                    app.refresh();
                }
                app.close();
                app.close();
                assertThat(manager.get().isClosed()).isTrue();
                assertThat(client.get().getLifecycleService().isRunning()).isFalse();
                assertThat(registry.getMeters()).containsExactly(unrelated);
                cache.put("key", "alive");
                assertThat(cache.get("key")).isEqualTo("alive");
                topic.publish("after");
                assertThat(control.poll(5, SECONDS)).isEqualTo("after");
                assertThat(events.messages.poll(500, MILLISECONDS)).isNull();
                assertThat(peer.messages).isEmpty();
                topic.removeMessageListener(controlId);
            } finally {
                registry.close();
                external.shutdown();
            }
        }
        assertThat(HazelcastClient.getAllHazelcastClients()).containsExactlyInAnyOrderElementsOf(before);
    }

    @HzTopicListener(topic = "owned-events")
    static class RecordingListener implements MessageListener<String> {
        final LinkedBlockingQueue<String> messages = new LinkedBlockingQueue<>();

        @Override
        public void onMessage(Message<String> message) {
            messages.add(message.getMessageObject());
        }
    }
}
