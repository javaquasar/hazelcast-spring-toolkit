package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.client.Client;
import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.RoutingMode;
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
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration;
import org.aopalliance.intercept.MethodInterceptor;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import sample.orders.OrderListeners;
import sample.orders.OrderPlaced;
import sample.orders.OrderProjection;
import sample.orders.OrderPublishers;
import sample.orders.OrderService;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static sample.orders.OrderEventPublisher.TOPIC;

class Boot3TopicListenerIntegrationTest {

    private static final String STRING_TOPIC = "boot3-topic-events";
    private static final String RELIABLE_TOPIC = "boot3-reliable-topic-events";
    private static final String PROBE_PREFIX = "probe-";
    private static final String CALLBACK_FAILURE = "fail-in-callback";
    private static final Duration QUIET = Duration.ofSeconds(1);

    @Test
    @Timeout(75)
    void contextRestartReplacesOnlyItsOwnTopicRegistrations() {
        HazelcastInstance member = startMember("boot3-topic-restart-" + UUID.randomUUID(), 0, 0);
        try {
            List<String> externalTopic = new CopyOnWriteArrayList<>();
            List<String> externalReliable = new CopyOnWriteArrayList<>();
            member.<String>getTopic(STRING_TOPIC)
                    .addMessageListener(message -> externalTopic.add(message.getMessageObject()));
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
    void typedTopicsStayIsolatedAndReplaceOnlyContextOwnedListeners() {
        HazelcastInstance member = startMember("boot3-typed-topics-" + UUID.randomUUID(), 0, 0);
        try {
            HazelcastInstance receiver = topicClient(member, "receiver");
            try {
                HazelcastInstance sender = topicClient(member, "sender");
                try {
                    var foreign = new OrderTopicReceivers();
                    receiver.<OrderPlaced>getTopic(TOPIC).addMessageListener(foreign.ordinaryListener());
                    receiver.<OrderPlaced>getReliableTopic(TOPIC).addMessageListener(foreign.reliableListener());
                    orderContext(member).run(memberPublisher ->
                            orderContext(sender).run(clientPublisher ->
                                    verifyTypedTopicReplacement(receiver, foreign, memberPublisher, clientPublisher)));
                } finally {
                    sender.shutdown();
                }
            } finally {
                receiver.shutdown();
            }
        } finally {
            member.shutdown();
        }
    }

    private static void verifyTypedTopicReplacement(HazelcastInstance receiver, OrderTopicReceivers foreign,
                                                    AssertableApplicationContext memberPublisher,
                                                    AssertableApplicationContext clientPublisher) {
        assertThat(memberPublisher).hasNotFailed();
        assertThat(clientPublisher).hasNotFailed();
        var memberOrders = memberPublisher.getBean("orders", OrderService.class);
        var memberReliableOrders = memberPublisher.getBean("reliableOrders", OrderService.class);
        var missed = order("ordinary-before-registration", 0);
        var ordinary1 = order("ordinary-member-1", 1);
        var ordinary2 = order("ordinary-member-2", 2);
        var reliable1 = order("reliable-member-1", 1);
        var reliable2 = order("reliable-member-2", 2);
        var clientOrdinary = order("ordinary-client", 3);
        var clientReliable = order("reliable-client", 3);
        var detachedOrdinary = order("ordinary-between-contexts", 4);
        var detachedReliable = order("reliable-between-contexts", 4);
        var replacementOrdinary = order("ordinary-replacement", 5);
        var replacementReliable = order("reliable-replacement", 5);
        var first = new OrderTopicReceivers();
        var replacement = new OrderTopicReceivers();

        memberOrders.place(missed);
        eventually("foreign listener observed the ordinary event before registration")
                .untilAsserted(() -> foreign.assertDeliveries(List.of(missed), List.of()));
        first.register(borrowedContext(receiver)).run(context -> {
            assertThat(context).hasNotFailed();
            assertRegistrations(context.getBean(HzListenersAutoRegistrar.class), 1);

            memberOrders.place(ordinary1);
            memberOrders.place(ordinary2);
            memberReliableOrders.place(reliable1);
            memberReliableOrders.place(reliable2);
            eventually("one publishing member delivers each transport in order without replay")
                    .untilAsserted(() -> {
                        first.assertDeliveries(List.of(ordinary1, ordinary2), List.of(reliable1, reliable2));
                        foreign.assertDeliveries(List.of(missed, ordinary1, ordinary2), List.of(reliable1, reliable2));
                    });

            clientPublisher.getBean("orders", OrderService.class).place(clientOrdinary);
            clientPublisher.getBean("reliableOrders", OrderService.class).place(clientReliable);
            eventually("client-issued orders reach only their transport").during(QUIET).untilAsserted(() -> {
                first.assertDeliveries(List.of(ordinary1, ordinary2, clientOrdinary),
                        List.of(reliable1, reliable2, clientReliable));
                foreign.assertDeliveries(List.of(missed, ordinary1, ordinary2, clientOrdinary),
                        List.of(reliable1, reliable2, clientReliable));
            });
        });

        assertThat(receiver.getLifecycleService().isRunning()).isTrue();
        memberOrders.place(detachedOrdinary);
        memberReliableOrders.place(detachedReliable);
        eventually("fresh sends after close reach the foreign listeners only").during(QUIET).untilAsserted(() -> {
            first.assertDeliveries(List.of(ordinary1, ordinary2, clientOrdinary),
                    List.of(reliable1, reliable2, clientReliable));
            foreign.assertDeliveries(List.of(missed, ordinary1, ordinary2, clientOrdinary, detachedOrdinary),
                    List.of(reliable1, reliable2, clientReliable, detachedReliable));
        });

        replacement.register(borrowedContext(receiver)).run(context -> {
            assertThat(context).hasNotFailed();
            assertRegistrations(context.getBean(HzListenersAutoRegistrar.class), 1);
            memberOrders.place(replacementOrdinary);
            memberReliableOrders.place(replacementReliable);
            eventually("the replacement and foreign listeners receive each fresh order once")
                    .during(QUIET).untilAsserted(() -> {
                        replacement.assertDeliveries(List.of(replacementOrdinary), List.of(replacementReliable));
                        first.assertDeliveries(List.of(ordinary1, ordinary2, clientOrdinary),
                                List.of(reliable1, reliable2, clientReliable));
                        foreign.assertDeliveries(
                                List.of(missed, ordinary1, ordinary2, clientOrdinary, detachedOrdinary, replacementOrdinary),
                                List.of(reliable1, reliable2, clientReliable, detachedReliable, replacementReliable));
                    });
        });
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
                var ordersReceived = new OrderTopicReceivers();
                ordersReceived.register(clientContext(clusterName, portOf(first), portOf(second)))
                        .withUserConfiguration(OrderPublishers.class)
                        .withInitializer(context -> context.getBeanFactory().registerAlias(
                                "hazelcastInstance", "ordersClient"))
                        .withBean(RecordingTopicListener.class, RecordingTopicListener::new)
                        .withBean(RecordingReliableListener.class, () -> new RecordingReliableListener(-1, false))
                        .run(context -> {
                            assertThat(context).hasSingleBean(HazelcastInstance.class);
                            var client = context.getBean(HazelcastInstance.class);
                            var topic = context.getBean(RecordingTopicListener.class);
                            var reliable = context.getBean(RecordingReliableListener.class);
                            var orders = context.getBean("orders", OrderService.class);
                            var reliableOrders = context.getBean("reliableOrders", OrderService.class);
                            var registrar = context.getBean(HzListenersAutoRegistrar.class);
                            assertThat(orders.publisher()).isSameAs(context.getBean("orderPublisher"));
                            assertThat(reliableOrders.publisher()).isSameAs(context.getBean("reliableOrderPublisher"));
                            assertRegistrations(registrar, 2);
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
                            var ordinaryBefore = order("ordinary-before-reconnect", 1);
                            var reliableBefore = order("reliable-before-reconnect", 1);
                            orders.place(ordinaryBefore);
                            reliableOrders.place(reliableBefore);
                            eventually("both topics deliver before disconnect").untilAsserted(() -> {
                                assertThat(topic.messages).containsExactly("before-reconnect");
                                assertThat(reliable.messages).containsExactly("before-reconnect");
                                ordersReceived.assertDeliveries(List.of(ordinaryBefore), List.of(reliableBefore));
                            });

                            connected.shutdown();
                            eventually("same client reconnects to the survivor").untilAsserted(() -> {
                                assertThat(transitions).containsExactly(
                                        LifecycleState.CLIENT_DISCONNECTED, LifecycleState.CLIENT_CONNECTED);
                                assertThat(hasClient(survivor, clientId)).isTrue();
                            });
                            // The ordinary topic subscription may be restored asynchronously after CLIENT_CONNECTED.
                            eventually("ordinary topic subscription is restored").until(() -> {
                                survivor.<String>getTopic(STRING_TOPIC).publish(PROBE_PREFIX + UUID.randomUUID());
                                return topic.probeReceived;
                            });
                            ordersReceived.awaitRestoredOn(survivor);
                            publishBoth(survivor, "after-reconnect");
                            var ordinaryAfter = order("ordinary-after-reconnect", 2);
                            var reliableAfter = order("reliable-after-reconnect", 2);
                            orders.place(ordinaryAfter);
                            reliableOrders.place(reliableAfter);
                            eventually("both topics deliver once after reconnect").during(QUIET)
                                    .untilAsserted(() -> {
                                        assertThat(topic.messages).containsExactly("before-reconnect", "after-reconnect");
                                        assertThat(reliable.messages).containsExactly("before-reconnect", "after-reconnect");
                                        assertThat(reliable.sequences).containsExactly(0L, 1L);
                                        ordersReceived.assertDeliveries(List.of(ordinaryBefore, ordinaryAfter),
                                                List.of(reliableBefore, reliableAfter));
                                        assertRegistrations(registrar, 2);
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

    private static ApplicationContextRunner orderContext(HazelcastInstance instance) {
        return borrowedContext(instance).withUserConfiguration(OrderPublishers.class);
    }

    private static ApplicationContextRunner borrowedContext(HazelcastInstance instance) {
        return contextRunner().withBean("ordersClient", HazelcastInstance.class, () -> instance,
                bean -> bean.setDestroyMethodName(""));
    }

    static HazelcastInstance topicClient(HazelcastInstance member, String role) {
        String clusterName = member.getConfig().getClusterName();
        var config = new ClientConfig().setClusterName(clusterName).setInstanceName(clusterName + "-" + role);
        config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
        config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
        config.getNetworkConfig().addAddress(address(portOf(member))).setConnectionTimeout(1_000);
        config.getNetworkConfig().getClusterRoutingConfig().setRoutingMode(RoutingMode.SINGLE_MEMBER);
        config.getSerializationConfig().getCompactSerializationConfig().addSerializer(new OrderPlaced.Serializer());
        return HazelcastClient.newHazelcastClient(config);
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
                    config.getSerializationConfig().getCompactSerializationConfig()
                            .addSerializer(new OrderPlaced.Serializer());
                });
    }

    private static HazelcastInstance startMember(String clusterName, int seedPort, int ringbufferCapacity) {
        Config config = new Config().setClusterName(clusterName).setInstanceName(clusterName + "-" + UUID.randomUUID());
        config.getSerializationConfig().getCompactSerializationConfig().addSerializer(new OrderPlaced.Serializer());
        config.setProperty("hazelcast.shutdownhook.enabled", "false");
        config.setProperty("hazelcast.socket.server.bind.any", "false");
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
        publisher.<String>getTopic(STRING_TOPIC).publish(payload);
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

    private static void assertRegistrations(HzListenersAutoRegistrar registrar, int registrationsPerTransport) {
        assertThat(registrar.registrationCounts())
                .isEqualTo(Map.of("map", 0, "topic", registrationsPerTransport, "reliableTopic", registrationsPerTransport));
    }

    static OrderPlaced order(String id, int ordinal) {
        return new OrderPlaced(id, "boot3-order", ordinal, null);
    }

    static final class OrderTopicReceivers {
        private final OrderProjection ordinary = new OrderProjection();
        private final OrderProjection reliable = new OrderProjection();
        private final List<Throwable> callbackFailures = new CopyOnWriteArrayList<>();

        ApplicationContextRunner register(ApplicationContextRunner runner) {
            return runner.withBean("ordinaryOrderListener", MessageListener.class, this::ordinaryListener)
                    .withBean("reliableOrderListener", ReliableMessageListener.class, this::reliableListener);
        }

        @SuppressWarnings("unchecked")
        MessageListener<OrderPlaced> ordinaryListener() {
            return (MessageListener<OrderPlaced>) trackFailures(new OrderListeners.Ordinary(ordinary));
        }

        @SuppressWarnings("unchecked")
        private ReliableMessageListener<OrderPlaced> reliableListener() {
            return (ReliableMessageListener<OrderPlaced>) trackFailures(new OrderListeners.Reliable(reliable));
        }

        private Object trackFailures(Object target) {
            var proxy = new ProxyFactory(target);
            proxy.addAdvice((MethodInterceptor) invocation -> {
                try {
                    return invocation.proceed();
                } catch (Throwable failure) {
                    callbackFailures.add(failure);
                    throw failure;
                }
            });
            return proxy.getProxy();
        }

        void assertDeliveries(List<OrderPlaced> expectedOrdinary, List<OrderPlaced> expectedReliable) {
            assertThat(callbackFailures).isEmpty();
            assertThat(ordersOnly(ordinary)).containsExactlyElementsOf(expectedOrdinary);
            assertThat(ordersOnly(reliable)).containsExactlyElementsOf(expectedReliable);
        }

        private void awaitRestoredOn(HazelcastInstance member) {
            var ordinaryProbes = new HashSet<OrderPlaced>();
            var reliableProbes = new HashSet<OrderPlaced>();
            eventually("typed subscriptions receive independent reconnect probes").until(() -> {
                assertThat(callbackFailures).isEmpty();
                boolean ordinaryReady = ordinary.deliveries().stream().anyMatch(ordinaryProbes::contains);
                boolean reliableReady = reliable.deliveries().stream().anyMatch(reliableProbes::contains);
                if (!ordinaryReady) {
                    var probe = order(PROBE_PREFIX + UUID.randomUUID(), 0);
                    ordinaryProbes.add(probe);
                    member.<OrderPlaced>getTopic(TOPIC).publish(probe);
                }
                if (!reliableReady) {
                    var probe = order(PROBE_PREFIX + UUID.randomUUID(), 0);
                    reliableProbes.add(probe);
                    member.<OrderPlaced>getReliableTopic(TOPIC).publish(probe);
                }
                return ordinaryReady && reliableReady;
            });
        }

        private static List<OrderPlaced> ordersOnly(OrderProjection projection) {
            return projection.deliveries().stream().filter(order -> !order.eventId().startsWith(PROBE_PREFIX)).toList();
        }
    }

    @HzTopicListener(topic = " " + STRING_TOPIC + " ")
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
