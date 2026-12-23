package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.client.Client;
import com.hazelcast.config.Config;
import com.hazelcast.config.ReliableTopicConfig;
import com.hazelcast.config.RingbufferConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent.LifecycleState;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import com.hazelcast.topic.ReliableMessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzReliableTopicListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class Boot3TopicListenerIntegrationTest {

    private static final String TOPIC = "boot3-topic-events";
    private static final String RELIABLE_TOPIC = "boot3-reliable-topic-events";
    private static final String PROBE_PREFIX = "probe-";
    private static final String CALLBACK_FAILURE = "fail-in-callback";

    @Test
    @Timeout(75)
    void contextRestartReplacesOnlyItsOwnTopicRegistrations() {
        HazelcastInstance member = startMember("boot3-topic-restart-" + UUID.randomUUID(), 0, 0);
        try {
            List<String> externalTopic = new CopyOnWriteArrayList<>();
            List<String> externalReliable = new CopyOnWriteArrayList<>();
            member.<String>getTopic(TOPIC).addMessageListener(message -> externalTopic.add(message.getMessageObject()));
            member.<String>getReliableTopic(RELIABLE_TOPIC)
                    .addMessageListener(message -> externalReliable.add(message.getMessageObject()));
            var firstTopic = new RecordingTopicListener();
            var firstReliable = new RecordingReliableListener(-1, false);

            externalMemberContext(member)
                    .withBean(RecordingTopicListener.class, () -> firstTopic)
                    .withBean(RecordingReliableListener.class, () -> firstReliable)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        publishBoth(member, "first-context");
                        eventually("both listeners receive the first context's message").untilAsserted(() -> {
                            assertThat(firstTopic.messages).containsExactly("first-context");
                            assertThat(firstReliable.messages).containsExactly("first-context");
                        });
                    });

            assertThat(member.getLifecycleService().isRunning()).isTrue();
            publishBoth(member, "between-contexts");

            var secondTopic = new RecordingTopicListener();
            var secondReliable = new RecordingReliableListener(-1, false);
            externalMemberContext(member)
                    .withBean(RecordingTopicListener.class, () -> secondTopic)
                    .withBean(RecordingReliableListener.class, () -> secondReliable)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        publishBoth(member, "second-context");
                        eventually("new and external registrations receive messages, but closed context does not")
                                .during(Duration.ofSeconds(1)).untilAsserted(() -> {
                                    assertThat(secondTopic.messages).containsExactly("second-context");
                                    assertThat(secondReliable.messages).containsExactly("second-context");
                                    assertThat(externalTopic).containsExactly(
                                            "first-context", "between-contexts", "second-context");
                                    assertThat(externalReliable).containsExactly(
                                            "first-context", "between-contexts", "second-context");
                                    assertThat(firstTopic.messages).containsExactly("first-context");
                                    assertThat(firstReliable.messages).containsExactly("first-context");
                                });
                    });
        } finally {
            member.shutdown();
        }
    }

    @Test
    @Timeout(100)
    void clientReceivesBothTopicsAfterReconnectingToAnotherMember() {
        String clusterName = "boot3-topic-reconnect-" + UUID.randomUUID();
        HazelcastInstance first = startMember(clusterName, 0, 0);
        try {
            HazelcastInstance second = startMember(clusterName, portOf(first), 0);
            try {
                eventually("two members join and partitions are safe").untilAsserted(() -> {
                    assertThat(first.getCluster().getMembers()).hasSize(2);
                    assertThat(first.getPartitionService().isClusterSafe()).isTrue();
                });
                clientContext(clusterName, portOf(first), portOf(second))
                        .withBean(RecordingTopicListener.class, RecordingTopicListener::new)
                        .withBean(RecordingReliableListener.class, () -> new RecordingReliableListener(-1, false))
                        .run(context -> {
                            assertThat(context).hasSingleBean(HazelcastInstance.class);
                            var client = context.getBean(HazelcastInstance.class);
                            var topic = context.getBean(RecordingTopicListener.class);
                            var reliable = context.getBean(RecordingReliableListener.class);
                            UUID clientId = client.getLocalEndpoint().getUuid();
                            List<LifecycleState> transitions = new CopyOnWriteArrayList<>();
                            client.getLifecycleService().addLifecycleListener(event -> {
                                if (event.getState() == LifecycleState.CLIENT_DISCONNECTED
                                        || event.getState() == LifecycleState.CLIENT_CONNECTED) {
                                    transitions.add(event.getState());
                                }
                            });
                            List<HazelcastInstance> members = List.of(first, second);
                            eventually("client connects to exactly one member").untilAsserted(() ->
                                    assertThat(members.stream().filter(member -> hasClient(member, clientId)).toList())
                                            .hasSize(1));
                            HazelcastInstance connected = members.stream().filter(member -> hasClient(member, clientId))
                                    .findFirst().orElseThrow();
                            HazelcastInstance survivor = connected == first ? second : first;
                            publishBoth(survivor, "before-reconnect");
                            eventually("both topics deliver before disconnect").untilAsserted(() -> {
                                assertThat(topic.messages).containsExactly("before-reconnect");
                                assertThat(reliable.messages).containsExactly("before-reconnect");
                            });

                            connected.shutdown();
                            eventually("same client reconnects to the survivor").untilAsserted(() -> {
                                assertThat(transitions).containsExactly(
                                        LifecycleState.CLIENT_DISCONNECTED, LifecycleState.CLIENT_CONNECTED);
                                assertThat(hasClient(survivor, clientId)).isTrue();
                            });
                            // The ordinary topic subscription may be restored asynchronously after CLIENT_CONNECTED.
                            eventually("ordinary topic subscription is restored").until(() -> {
                                survivor.<String>getTopic(TOPIC).publish(PROBE_PREFIX + UUID.randomUUID());
                                return topic.probeReceived;
                            });
                            publishBoth(survivor, "after-reconnect");
                            eventually("both topics deliver once after reconnect").during(Duration.ofSeconds(1))
                                    .untilAsserted(() -> {
                                        assertThat(topic.messages).containsExactly("before-reconnect", "after-reconnect");
                                        assertThat(reliable.messages).containsExactly("before-reconnect", "after-reconnect");
                                        assertThat(reliable.sequences).containsExactly(0L, 1L);
                                    });
                        });
            } finally {
                second.shutdown();
            }
        } finally {
            first.shutdown();
        }
    }

    @Test
    @Timeout(60)
    void reliableListenerPolicyDeterminesWhetherAnEvictedSequenceCancelsDelivery() {
        HazelcastInstance member = startMember("boot3-topic-loss-" + UUID.randomUUID(), 0, 2);
        try {
            var topic = member.<String>getReliableTopic(RELIABLE_TOPIC);
            // Both listeners request sequence 0, which is already gone before either can start reading.
            topic.publish("evicted");
            topic.publish("retained-1");
            topic.publish("retained-2");
            var strict = new RecordingReliableListener(0, false);
            var tolerant = new RecordingReliableListener(0, true);

            externalMemberContext(member)
                    .withBean("strictListener", RecordingReliableListener.class, () -> strict)
                    .withBean("tolerantListener", RecordingReliableListener.class, () -> tolerant)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        eventually("strict listener cancels and tolerant listener resumes at the head")
                                .untilAsserted(() -> {
                                    assertThat(strict.lossPolicyConsulted).isTrue();
                                    assertThat(strict.cancelled).isTrue();
                                    assertThat(strict.sequences).isEmpty();
                                    assertThat(strict.messages).isEmpty();
                                    assertThat(tolerant.lossPolicyConsulted).isTrue();
                                    assertThat(tolerant.sequences).containsExactly(1L, 2L);
                                    assertThat(tolerant.messages).containsExactly("retained-1", "retained-2");
                                });

                        topic.publish(CALLBACK_FAILURE);
                        topic.publish("after-callback-failure");
                        eventually("nonterminal callback failure does not stop delivery").untilAsserted(() -> {
                            assertThat(tolerant.callbackError).isInstanceOf(IllegalStateException.class)
                                    .hasMessage(CALLBACK_FAILURE);
                            assertThat(tolerant.cancelled).isFalse();
                            assertThat(tolerant.sequences).containsExactly(1L, 2L, 3L, 4L);
                            assertThat(tolerant.messages).containsExactly(
                                    "retained-1", "retained-2", "after-callback-failure");
                            assertThat(strict.messages).isEmpty();
                        });
                    });
        } finally {
            member.shutdown();
        }
    }

    private static ApplicationContextRunner contextRunner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class));
    }

    private static ApplicationContextRunner externalMemberContext(HazelcastInstance member) {
        return contextRunner().withBean(HazelcastInstance.class, () -> member,
                definition -> definition.setDestroyMethodName(""));
    }

    private static ApplicationContextRunner clientContext(String clusterName, int firstPort, int secondPort) {
        return contextRunner().withPropertyValues(
                        "hazelcast.client.cluster-name=" + clusterName,
                        "hazelcast.client.instance-name=" + clusterName,
                        "hazelcast.client.network.cluster-members[0]=" + address(firstPort),
                        "hazelcast.client.network.cluster-members[1]=" + address(secondPort),
                        "hazelcast.client.network.smart-routing=false",
                        "hazelcast.toolkit.client.reconnect-mode=ON",
                        "hazelcast.toolkit.client.retry.cluster-connect-timeout-millis=30000",
                        "hazelcast.toolkit.client.retry.initial-backoff-millis=100",
                        "hazelcast.toolkit.client.retry.max-backoff-millis=250",
                        "hazelcast.toolkit.client.retry.jitter=0")
                .withBean(HazelcastClientConfigCustomizer.class, () -> config -> {
                    config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
                    config.getNetworkConfig().setConnectionTimeout(1_000);
                });
    }

    private static HazelcastInstance startMember(String clusterName, int seedPort, int ringbufferCapacity) {
        Config config = new Config().setClusterName(clusterName);
        config.setProperty("hazelcast.shutdownhook.enabled", "false");
        config.setProperty("hazelcast.graceful.shutdown.max.wait", "3");
        config.setProperty("hazelcast.wait.seconds.before.join", "0");
        if (ringbufferCapacity > 0) {
            config.addReliableTopicConfig(new ReliableTopicConfig(RELIABLE_TOPIC)
                    .setReadBatchSize(ringbufferCapacity));
            config.addRingBufferConfig(new RingbufferConfig(RELIABLE_TOPIC)
                    .setCapacity(ringbufferCapacity).setTimeToLiveSeconds(0));
        }
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(true);
        if (seedPort != 0) {
            join.getTcpIpConfig().addMember(address(seedPort));
        }
        return Hazelcast.newHazelcastInstance(config);
    }

    private static boolean hasClient(HazelcastInstance member, UUID clientId) {
        return member.getClientService().getConnectedClients().stream().map(Client::getUuid)
                .anyMatch(clientId::equals);
    }

    private static void publishBoth(HazelcastInstance publisher, String payload) {
        publisher.<String>getTopic(TOPIC).publish(payload);
        publisher.<String>getReliableTopic(RELIABLE_TOPIC).publish(payload);
    }

    private static int portOf(HazelcastInstance member) {
        return member.getCluster().getLocalMember().getAddress().getPort();
    }

    private static String address(int port) {
        return "127.0.0.1:" + port;
    }

    private static ConditionFactory eventually(String alias) {
        return await(alias).pollInterval(Duration.ofMillis(100)).atMost(Duration.ofSeconds(20));
    }

    @HzTopicListener(topic = " " + TOPIC + " ")
    static class RecordingTopicListener implements MessageListener<String> {
        private final List<String> messages = new CopyOnWriteArrayList<>();
        private volatile boolean probeReceived;

        @Override
        public void onMessage(Message<String> message) {
            String payload = message.getMessageObject();
            if (payload.startsWith(PROBE_PREFIX)) {
                probeReceived = true;
            } else {
                messages.add(payload);
            }
        }
    }

    @HzReliableTopicListener(topic = " " + RELIABLE_TOPIC + " ")
    static class RecordingReliableListener implements ReliableMessageListener<String> {
        private final long initialSequence;
        private final boolean lossTolerant;
        private final List<String> messages = new CopyOnWriteArrayList<>();
        private final List<Long> sequences = new CopyOnWriteArrayList<>();
        private volatile boolean lossPolicyConsulted;
        private volatile boolean cancelled;
        private volatile Throwable callbackError;

        RecordingReliableListener(long initialSequence, boolean lossTolerant) {
            this.initialSequence = initialSequence;
            this.lossTolerant = lossTolerant;
        }

        @Override
        public long retrieveInitialSequence() {
            return initialSequence;
        }

        @Override
        public void storeSequence(long sequence) {
            sequences.add(sequence);
        }

        @Override
        public boolean isLossTolerant() {
            lossPolicyConsulted = true;
            return lossTolerant;
        }

        @Override
        public boolean isTerminal(Throwable failure) {
            callbackError = failure;
            return !CALLBACK_FAILURE.equals(failure.getMessage());
        }

        @Override
        public void onCancel() {
            cancelled = true;
        }

        @Override
        public void onMessage(Message<String> message) {
            String payload = message.getMessageObject();
            if (CALLBACK_FAILURE.equals(payload)) {
                throw new IllegalStateException(payload);
            }
            messages.add(payload);
        }
    }
}
