package io.github.javaquasar.hazelcast.toolkit.consumer;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.EntryAddedListener;
import com.hazelcast.topic.ITopic;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import com.hazelcast.topic.ReliableMessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzReliableTopicListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.util.ClassUtils;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class ListenerCleanupCompatibilityTest {
    private static final String DESTINATION = "cleanup-orders";
    private static final String REGISTRAR = "hzListenersAutoRegistrar";
    private static final Map<String, Integer> EMPTY_COUNTS = Map.of("map", 0, "topic", 0, "reliableTopic", 0);

    private HazelcastInstance member;
    private HazelcastInstance client;

    @BeforeAll
    static void reportRun() {
        System.out.println("LISTENER_CLEANUP_RUN=" + System.getProperty("listener.cleanup.run"));
    }

    @BeforeEach
    void startCluster() {
        String cluster = "consumer-cleanup-" + UUID.randomUUID();
        var config = new Config().setClusterName(cluster).setInstanceName(cluster + "-member");
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        config.setProperty("hazelcast.operation.call.timeout.millis", "10000");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        member = Hazelcast.newHazelcastInstance(config);

        var clientConfig = new ClientConfig().setClusterName(cluster).setInstanceName(cluster + "-client");
        int port = member.getCluster().getLocalMember().getAddress().getPort();
        clientConfig.getNetworkConfig().addAddress("127.0.0.1:" + port);
        clientConfig.getNetworkConfig().getAutoDetectionConfig().setEnabled(false);
        clientConfig.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
        clientConfig.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
        client = HazelcastClient.newHazelcastClient(clientConfig);
    }

    @AfterEach
    void stopCluster() {
        try {
            if (client != null) {
                client.shutdown();
            }
        } finally {
            if (member != null) {
                member.shutdown();
            }
        }
    }

    @Test
    void mapCloseRetriesBeforeRemoval() throws Exception {
        closeAndCheck(Transport.MAP, Fault.BEFORE_REMOVE, List.of(true));
    }

    @Test
    void topicCloseHandlesLostConfirmation() throws Exception {
        closeAndCheck(Transport.TOPIC, Fault.AFTER_REMOVE, List.of(true, false));
    }

    @Test
    void reliableCloseRetainsForeignListener() throws Exception {
        closeAndCheck(Transport.RELIABLE, Fault.BEFORE_REMOVE, List.of(true));
    }

    @Test
    void failedRefreshAllowsReplacement() throws Exception {
        var transport = Transport.MAP;
        var foreign = events();
        UUID foreignId = transport.addForeign(client, foreign);
        try {
            var old = events();
            var failed = new RemovalProbe(transport, Fault.BEFORE_REMOVE);
            HzListenersAutoRegistrar[] failedRegistrar = new HzListenersAutoRegistrar[1];
            // A BeansException also triggers refresh cancellation on Spring 5.
            var sentinel = new BeanCreationException("intentional late refresh failure");
            try (var context = application(failed, old)) {
                // Append the callback after auto-configuration contributes the registrar definition.
                context.addBeanFactoryPostProcessor(beans -> context.registerBean("lateFailure",
                        SmartInitializingSingleton.class, () -> () -> {
                            failedRegistrar[0] = registrar(context, failed, foreignId);
                            assertEquals(List.of(), failed.attempts);
                            transport.send(member, "before-refresh-failure");
                            assertDoesNotThrow(() -> receiveBoth("before-refresh-failure", old, foreign));
                            throw sentinel;
                        }));
                assertSame(sentinel, assertThrows(BeanCreationException.class, context::refresh));
                assertTrue(client.getLifecycleService().isRunning(), "failed refresh stopped the borrowed client");

                var replacementEvents = events();
                var replacement = new RemovalProbe(transport, Fault.NONE);
                HzListenersAutoRegistrar replacementRegistrar;
                try (var next = application(replacement, replacementEvents)) {
                    next.refresh();
                    replacementRegistrar = registrar(next, replacement, foreignId);
                    assertNotEquals(failed.added.get(0), replacement.added.get(0));
                    transport.send(member, "after-replacement");
                    receiveBoth("after-replacement", replacementEvents, foreign);
                    assertAll(
                            () -> assertNull(old.poll(1, SECONDS), "failed listener received a fresh event"),
                            () -> assertCleanup(failedRegistrar[0], failed, 2, List.of(true)));
                }
                assertCleanup(replacementRegistrar, replacement, 1, List.of(true));
                assertTrue(client.getLifecycleService().isRunning(), "replacement close stopped the borrowed client");
            }
        } finally {
            transport.removeForeign(client, foreignId);
        }
    }

    private void closeAndCheck(Transport transport, Fault fault, List<Boolean> results) throws InterruptedException {
        var foreign = events();
        UUID foreignId = transport.addForeign(client, foreign);
        try {
            var owned = events();
            var probe = new RemovalProbe(transport, fault);
            HzListenersAutoRegistrar registrar;
            try (var context = application(probe, owned)) {
                context.refresh();
                registrar = registrar(context, probe, foreignId);
                transport.send(member, "before-close");
                receiveBoth("before-close", owned, foreign);
            }
            assertTrue(client.getLifecycleService().isRunning(), "close stopped the borrowed client");
            transport.send(member, "after-close");
            assertEquals("after-close", foreign.poll(5, SECONDS), "foreign delivery after close");
            assertAll(
                    () -> assertNull(owned.poll(1, SECONDS), "closed listener delivered or replayed an event"),
                    () -> assertNull(foreign.poll(), "unexpected extra foreign delivery"),
                    () -> assertCleanup(registrar, probe, 2, results));
        } finally {
            transport.removeForeign(client, foreignId);
        }
    }

    private AnnotationConfigApplicationContext application(RemovalProbe probe, BlockingQueue<String> deliveries) {
        var context = new AnnotationConfigApplicationContext();
        context.getBeanFactory().registerSingleton("borrowedClient", probe.wrap(client));
        context.getBeanFactory().registerSingleton("ordersListener", probe.transport.listener(deliveries));
        // Use the packaged starter without optional JPA/JCache integrations that require a concrete client.
        context.register(ConfigurationPropertiesAutoConfiguration.class,
                ClassUtils.resolveClassName(starterName(), context.getClassLoader()));
        return context;
    }

    private static String starterName() {
        return "io.github.javaquasar.hazelcast.toolkit.springboot" + System.getProperty("origin.boot")
                + ".config.HazelcastToolkitAutoConfiguration";
    }

    private static HzListenersAutoRegistrar registrar(AnnotationConfigApplicationContext context,
                                                       RemovalProbe probe, UUID foreignId) {
        assertEquals(List.of(REGISTRAR), List.of(context.getBeanNamesForType(HzListenersAutoRegistrar.class)));
        var registrar = context.getBean(REGISTRAR, HzListenersAutoRegistrar.class);
        assertSame(HzListenersAutoRegistrar.class, registrar.getClass());
        var definition = context.getBeanFactory().getBeanDefinition(REGISTRAR);
        assertEquals(starterName(), ClassUtils.getUserClass(context.getType(definition.getFactoryBeanName())).getName());
        assertEquals(1, probe.added.size(), "exactly one owned listener ID");
        assertNotEquals(foreignId, probe.added.get(0));
        assertEquals(1, registrar.registrationCounts().get(probe.transport.countKey));
        return registrar;
    }

    private static void assertCleanup(HzListenersAutoRegistrar registrar, RemovalProbe probe,
                                      int calls, List<Boolean> results) {
        assertAll(
                () -> assertEquals(java.util.Collections.nCopies(calls, probe.added.get(0)), probe.attempts,
                        "removals must target the same owned ID only"),
                () -> assertEquals(results, probe.results, "actual Hazelcast removal results"),
                () -> assertEquals(EMPTY_COUNTS, registrar.registrationCounts()));
    }

    private static BlockingQueue<String> events() {
        return new ArrayBlockingQueue<>(8);
    }

    private static void receiveBoth(String event, BlockingQueue<String> owned,
                                    BlockingQueue<String> foreign) throws InterruptedException {
        assertEquals(event, foreign.poll(5, SECONDS), "foreign delivery");
        assertEquals(event, owned.poll(5, SECONDS), "owned delivery");
    }

    private enum Transport {
        MAP("getMap", "map"), TOPIC("getTopic", "topic"), RELIABLE("getReliableTopic", "reliableTopic");

        private final String getter;
        private final String countKey;

        Transport(String getter, String countKey) {
            this.getter = getter;
            this.countKey = countKey;
        }

        Object listener(BlockingQueue<String> events) {
            return switch (this) {
                case MAP -> new MapListener(events);
                case TOPIC -> new TopicListener(events);
                case RELIABLE -> new ReliableListener(events);
            };
        }

        UUID addForeign(HazelcastInstance client, BlockingQueue<String> events) {
            if (this == MAP) {
                return client.<String, String>getMap(DESTINATION).addEntryListener(
                        (EntryAddedListener<String, String>) event -> events.add(event.getKey()), false);
            }
            return topic(client).addMessageListener(message -> events.add(message.getMessageObject()));
        }

        void removeForeign(HazelcastInstance client, UUID id) {
            if (this == MAP) {
                client.getMap(DESTINATION).removeEntryListener(id);
            } else {
                topic(client).removeMessageListener(id);
            }
        }

        void send(HazelcastInstance member, String event) {
            if (this == MAP) {
                member.<String, String>getMap(DESTINATION).put(event, event);
            } else {
                topic(member).publish(event);
            }
        }

        private ITopic<String> topic(HazelcastInstance instance) {
            return this == RELIABLE ? instance.getReliableTopic(DESTINATION) : instance.getTopic(DESTINATION);
        }
    }

    private enum Fault { NONE, BEFORE_REMOVE, AFTER_REMOVE }

    private static final class RemovalProbe {
        private final Transport transport;
        private final Fault fault;
        private final List<UUID> added = new ArrayList<>();
        private final List<UUID> attempts = new ArrayList<>();
        private final List<Boolean> results = new ArrayList<>();

        RemovalProbe(Transport transport, Fault fault) {
            this.transport = transport;
            this.fault = fault;
        }

        HazelcastInstance wrap(HazelcastInstance client) {
            return (HazelcastInstance) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{HazelcastInstance.class}, (proxy, method, args) -> {
                        Object result = invoke(client, method, args);
                        if (!method.getName().equals(transport.getter) || !DESTINATION.equals(args[0])) {
                            return result;
                        }
                        Class<?> type = transport == Transport.MAP ? IMap.class : ITopic.class;
                        return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{type},
                                (object, operation, arguments) -> observe(result, operation, arguments));
                    });
        }

        private Object observe(Object target, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "addEntryListener", "addMessageListener" -> {
                    UUID id = (UUID) invoke(target, method, args);
                    added.add(id);
                    return id;
                }
                case "removeEntryListener", "removeMessageListener" -> {
                    attempts.add((UUID) args[0]);
                    boolean first = attempts.size() == 1;
                    if (first && fault == Fault.BEFORE_REMOVE) {
                        throw new IllegalStateException("injected removal failure before delegation");
                    }
                    boolean removed = (boolean) invoke(target, method, args);
                    results.add(removed);
                    if (first && fault == Fault.AFTER_REMOVE) {
                        throw new IllegalStateException("injected removal failure after delegation");
                    }
                    return removed;
                }
                default -> {
                    return invoke(target, method, args);
                }
            }
        }

        private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        }
    }

    @HzIMapListener(map = DESTINATION, includeValue = false)
    private record MapListener(BlockingQueue<String> events) implements EntryAddedListener<String, String> {
        @Override public void entryAdded(EntryEvent<String, String> event) { events.add(event.getKey()); }
    }

    @HzTopicListener(topic = DESTINATION)
    private record TopicListener(BlockingQueue<String> events) implements MessageListener<String> {
        @Override public void onMessage(Message<String> message) { events.add(message.getMessageObject()); }
    }

    @HzReliableTopicListener(topic = DESTINATION)
    private record ReliableListener(BlockingQueue<String> events) implements ReliableMessageListener<String> {
        @Override public void onMessage(Message<String> message) { events.add(message.getMessageObject()); }
        @Override public long retrieveInitialSequence() { return -1; }
        @Override public void storeSequence(long sequence) { }
        @Override public boolean isLossTolerant() { return false; }
        @Override public boolean isTerminal(Throwable failure) { return true; }
    }

}
