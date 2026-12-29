package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.EntryEventType;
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
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class TopicRegistrarTest {

    private final HazelcastInstance hazelcast = mock(HazelcastInstance.class);

    @Test
    void discoversInterfaceProxiesOnceAndPreservesReliableCallbacks() {
        List<String> calls = new ArrayList<>();
        MessageListener<Object> ordinary = advised(new Ordinary(), MessageListener.class, calls);
        ReliableMessageListener<Object> reliable = advised(new Reliable(), ReliableMessageListener.class, calls);
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        // The declared type does not carry the concrete class annotation.
        beans.registerBeanDefinition("reliable", new RootBeanDefinition(ReliableMessageListener.class, () -> reliable));
        beans.getBean("reliable");
        beans.registerSingleton("ordinary", ordinary);
        beans.registerSingleton("duplicateOrdinary", ordinary);
        ITopic<Object> normalTopic = topic(false);
        ITopic<Object> reliableTopic = topic(true);
        UUID normalId = register(normalTopic, ordinary);
        UUID reliableId = register(reliableTopic, reliable);
        HzListenersAutoRegistrar registrar = new HzListenersAutoRegistrar(hazelcast, beans);

        registrar.afterSingletonsInstantiated();
        registrar.afterSingletonsInstantiated();

        verify(normalTopic).addMessageListener(ordinary);
        verify(reliableTopic).addMessageListener(reliable);
        assertEquals(Map.of("map", 0, "topic", 1, "reliableTopic", 1), registrar.registrationCounts());
        ordinary.onMessage(null);
        assertEquals(42L, reliable.retrieveInitialSequence());
        reliable.storeSequence(43L);
        assertTrue(reliable.isLossTolerant());
        assertTrue(reliable.isTerminal(new IllegalStateException()));
        assertEquals(List.of("onMessage", "retrieveInitialSequence", "storeSequence",
                "isLossTolerant", "isTerminal"), calls);

        registrar.destroy();
        registrar.destroy();
        assertEquals(Map.of("map", 0, "topic", 0, "reliableTopic", 0), registrar.registrationCounts());
        verify(normalTopic).removeMessageListener(normalId);
        verify(reliableTopic).removeMessageListener(reliableId);
        verifyNoMoreInteractions(normalTopic, reliableTopic);
    }

    @Test
    void rejectsInvalidListenerTypesNamesAndProxyInterfaces() {
        assertInvalid(new WrongOrdinaryType(), "MessageListener");
        assertInvalid(new WrongReliableType(), "ReliableMessageListener");
        assertInvalid(new BlankName(), "topic");
        assertInvalid(new PlaceholderName(), "topic");
        assertInvalid(new ExpressionName(), "topic");
        assertInvalid(advised(new Reliable(), MessageListener.class, new ArrayList<>()), "ReliableMessageListener");
        assertInvalid(advised(new Ordinary(), Runnable.class, new ArrayList<>()), "MessageListener");
        verifyNoInteractions(hazelcast);
    }

    @Test
    void teardownContinuesAfterRemovalErrorAndOnlyRemovesOwnedIds() {
        Ordinary ordinary = new Ordinary();
        Ordinary second = new Ordinary();
        Reliable reliable = new Reliable();
        ITopic<Object> normalTopic = topic(false);
        ITopic<Object> reliableTopic = topic(true);
        UUID normalId = register(normalTopic, ordinary);
        UUID secondId = register(normalTopic, second);
        UUID reliableId = register(reliableTopic, reliable);
        MessageListener<Object> foreign = message -> { };
        UUID foreignId = register(normalTopic, foreign);
        normalTopic.addMessageListener(foreign);
        when(normalTopic.removeMessageListener(normalId)).thenThrow(new IllegalStateException("stopping"));
        HzListenersAutoRegistrar registrar = registrar(Map.of("ordinary", ordinary, "second", second, "reliable", reliable));

        registrar.afterSingletonsInstantiated();
        registrar.destroy();

        verify(normalTopic).addMessageListener(ordinary);
        verify(normalTopic).addMessageListener(second);
        verify(normalTopic).addMessageListener(foreign);
        verify(reliableTopic).addMessageListener(reliable);
        verify(normalTopic, times(2)).removeMessageListener(normalId);
        verify(normalTopic).removeMessageListener(secondId);
        verify(reliableTopic).removeMessageListener(reliableId);
        verify(normalTopic, never()).removeMessageListener(foreignId);
        verifyNoMoreInteractions(normalTopic, reliableTopic);
        assertEquals(counts(0, 1, 0), registrar.registrationCounts());
    }

    @Test
    void oneDestroyRetriesNewFailuresInRegistrationOrderAndStopsOwnedDelivery() {
        var mapListener = new RecordingMapListener();
        var ordinary = new Ordinary();
        var alreadyAbsent = new Ordinary();
        var reliable = new Reliable();
        var registrar = new HzListenersAutoRegistrar(hazelcast,
                orderedBeans(mapListener, ordinary, alreadyAbsent, reliable));
        @SuppressWarnings("unchecked")
        IMap<Object, Object> map = mock(IMap.class);
        when(hazelcast.getMap("orders")).thenReturn(map);
        ITopic<Object> normalTopic = topic(false);
        ITopic<Object> reliableTopic = topic(true);
        Map<UUID, EntryAddedListener<Object, Object>> mapSubscribers = new LinkedHashMap<>();
        Map<UUID, MessageListener<Object>> ordinarySubscribers = new LinkedHashMap<>();
        Map<UUID, MessageListener<Object>> reliableSubscribers = new LinkedHashMap<>();
        List<Message<Object>> foreignMessages = new ArrayList<>();
        MessageListener<Object> foreign = foreignMessages::add;
        UUID mapId = UUID.randomUUID();
        UUID ordinaryId = UUID.randomUUID();
        UUID absentId = UUID.randomUUID();
        UUID reliableId = UUID.randomUUID();
        UUID foreignId = UUID.randomUUID();
        when(map.addEntryListener(mapListener, true))
                .thenAnswer(call -> subscribe(mapSubscribers, mapId, call.getArgument(0)));
        when(normalTopic.addMessageListener(ordinary))
                .thenAnswer(call -> subscribe(ordinarySubscribers, ordinaryId, call.getArgument(0)));
        when(normalTopic.addMessageListener(alreadyAbsent))
                .thenAnswer(call -> subscribe(ordinarySubscribers, absentId, call.getArgument(0)));
        when(normalTopic.addMessageListener(foreign))
                .thenAnswer(call -> subscribe(ordinarySubscribers, foreignId, call.getArgument(0)));
        when(reliableTopic.addMessageListener(reliable))
                .thenAnswer(call -> subscribe(reliableSubscribers, reliableId, call.getArgument(0)));
        assertEquals(foreignId, normalTopic.addMessageListener(foreign));

        List<Removal> attempts = new ArrayList<>();
        when(map.removeEntryListener(any(UUID.class))).thenAnswer(call -> {
            UUID id = call.getArgument(0);
            boolean first = attempts.stream().noneMatch(attempt -> attempt.id().equals(id));
            attempts.add(new Removal(id, registrar.registrationCounts()));
            if (first) {
                throw new IllegalStateException("remove failed before delegation");
            }
            registrar.destroy();
            CompletableFuture.runAsync(registrar::destroy).get(5, TimeUnit.SECONDS);
            return mapSubscribers.remove(id) != null;
        });
        when(normalTopic.removeMessageListener(any(UUID.class))).thenAnswer(call -> {
            UUID id = call.getArgument(0);
            attempts.add(new Removal(id, registrar.registrationCounts()));
            return ordinarySubscribers.remove(id) != null;
        });
        when(reliableTopic.removeMessageListener(any(UUID.class))).thenAnswer(call -> {
            UUID id = call.getArgument(0);
            attempts.add(new Removal(id, registrar.registrationCounts()));
            if (reliableSubscribers.remove(id) != null) {
                throw new IllegalStateException("remove failed after delegation");
            }
            return false;
        });

        registrar.afterSingletonsInstantiated();
        assertEquals(counts(1, 2, 1), registrar.registrationCounts());
        var beforeEntry = new EntryEvent<Object, Object>("orders", null, EntryEventType.ADDED.getType(),
                "before", "before");
        var beforeMessage = new Message<Object>("orders", "before", 0L, null);
        mapSubscribers.values().forEach(listener -> listener.entryAdded(beforeEntry));
        ordinarySubscribers.values().forEach(listener -> listener.onMessage(beforeMessage));
        reliableSubscribers.values().forEach(listener -> listener.onMessage(beforeMessage));
        assertEquals(List.of(beforeEntry), mapListener.events);
        assertEquals(List.of(beforeMessage), ordinary.messages);
        assertEquals(List.of(beforeMessage), alreadyAbsent.messages);
        assertEquals(List.of(beforeMessage), reliable.messages);
        assertEquals(List.of(beforeMessage), foreignMessages);
        assertSame(alreadyAbsent, ordinarySubscribers.remove(absentId));

        registrar.destroy();

        var freshEntry = new EntryEvent<Object, Object>("orders", null, EntryEventType.ADDED.getType(), "fresh", "fresh");
        var freshMessage = new Message<Object>("orders", "fresh", 0L, null);
        mapSubscribers.values().forEach(listener -> listener.entryAdded(freshEntry));
        ordinarySubscribers.values().forEach(listener -> listener.onMessage(freshMessage));
        reliableSubscribers.values().forEach(listener -> listener.onMessage(freshMessage));
        var expectedAttempts = List.of(
                new Removal(mapId, counts(1, 2, 1)),
                new Removal(ordinaryId, counts(1, 2, 1)),
                new Removal(absentId, counts(1, 1, 1)),
                new Removal(reliableId, counts(1, 0, 1)),
                new Removal(mapId, counts(1, 0, 1)),
                new Removal(reliableId, counts(0, 0, 1)));
        assertAll(
                () -> assertEquals(List.of(beforeEntry), mapListener.events, "closed map listener received fresh delivery"),
                () -> assertEquals(List.of(beforeMessage), ordinary.messages),
                () -> assertEquals(List.of(beforeMessage), alreadyAbsent.messages),
                () -> assertEquals(List.of(beforeMessage), reliable.messages),
                () -> assertEquals(List.of(beforeMessage, freshMessage), foreignMessages),
                () -> assertEquals(expectedAttempts, attempts),
                () -> assertEquals(counts(0, 0, 0), registrar.registrationCounts()));

        registrar.destroy();
        registrar.afterSingletonsInstantiated();
        assertEquals(expectedAttempts, attempts);
        assertEquals(counts(0, 0, 0), registrar.registrationCounts());
        verify(hazelcast).getMap("orders");
        verify(hazelcast, times(2)).getTopic("orders");
        verify(hazelcast).getReliableTopic("orders");
        verifyNoMoreInteractions(hazelcast);
    }

    @Test
    void registrationFailureRollsBackWithoutWaitingForContextShutdown() {
        Ordinary ordinary = new Ordinary();
        Reliable reliable = new Reliable();
        ITopic<Object> normalTopic = topic(false);
        ITopic<Object> reliableTopic = topic(true);
        UUID id = register(normalTopic, ordinary);
        IllegalStateException failure = new IllegalStateException("add failed");
        when(reliableTopic.addMessageListener(reliable)).thenThrow(failure);
        HzListenersAutoRegistrar registrar = registrar(Map.of("ordinary", ordinary, "reliable", reliable));

        assertSame(failure, assertThrows(IllegalStateException.class, registrar::afterSingletonsInstantiated));
        verify(normalTopic).removeMessageListener(id);
        registrar.destroy();
        verify(normalTopic).addMessageListener(ordinary);
        verifyNoMoreInteractions(normalTopic);
    }

    @Test
    void shutdownWhileAcquiringTopicPreventsLateSubscription() throws Exception {
        var registrar = registrar(Map.of("ordinary", new Ordinary()));
        ITopic<Object> topic = topic(false);
        var acquiring = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(hazelcast.getTopic("orders")).thenAnswer(invocation -> {
            acquiring.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return topic;
        });
        var startup = CompletableFuture.runAsync(registrar::afterSingletonsInstantiated);
        try {
            assertTrue(acquiring.await(5, TimeUnit.SECONDS));
            registrar.destroy();
        } finally {
            release.countDown();
        }
        startup.get(5, TimeUnit.SECONDS);
        verifyNoInteractions(topic);
    }

    @Test
    void shutdownWhileAddingRetriesRemovalOfTheLateIdWithoutStartingTheNextAdd() throws Exception {
        var ordinary = new Ordinary();
        var reliable = new Reliable();
        var registrar = new HzListenersAutoRegistrar(hazelcast, orderedBeans(ordinary, reliable));
        ITopic<Object> normalTopic = topic(false);
        ITopic<Object> reliableTopic = topic(true);
        UUID id = UUID.randomUUID();
        var adding = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(normalTopic.addMessageListener(ordinary)).thenAnswer(call -> {
            adding.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return id;
        });
        when(normalTopic.removeMessageListener(id))
                .thenThrow(new IllegalStateException("remove failed before delegation"))
                .thenAnswer(call -> {
                    assertEquals(counts(0, 1, 0), registrar.registrationCounts());
                    return true;
                });

        var startup = CompletableFuture.runAsync(registrar::afterSingletonsInstantiated);
        try {
            assertTrue(adding.await(5, TimeUnit.SECONDS));
            CompletableFuture.runAsync(registrar::destroy).get(5, TimeUnit.SECONDS);
            assertEquals(counts(0, 0, 0), registrar.registrationCounts());
        } finally {
            release.countDown();
        }
        startup.get(5, TimeUnit.SECONDS);

        assertEquals(counts(0, 0, 0), registrar.registrationCounts());
        verify(normalTopic, times(2)).removeMessageListener(id);
        registrar.destroy();
        registrar.afterSingletonsInstantiated();
        verify(normalTopic).addMessageListener(ordinary);
        verifyNoMoreInteractions(normalTopic);
        verifyNoInteractions(reliableTopic);
    }

    @Test
    void cancellationCanCloseTheRegistrarFromAnotherThread() {
        Reliable reliable = new Reliable();
        ITopic<Object> topic = topic(true);
        UUID id = register(topic, reliable);
        var registrar = registrar(Map.of("reliable", reliable));
        registrar.afterSingletonsInstantiated();
        when(topic.removeMessageListener(id)).thenAnswer(invocation -> {
            CompletableFuture.runAsync(registrar::destroy).get(5, TimeUnit.SECONDS);
            return true;
        });
        registrar.destroy();
        verify(topic).removeMessageListener(id);
    }

    @Test
    void retriesFailedRollbackOnDestroyAndHandlesReentrantCancellation() {
        Ordinary ordinary = new Ordinary();
        Reliable reliable = new Reliable();
        ITopic<Object> normalTopic = topic(false);
        ITopic<Object> reliableTopic = topic(true);
        UUID id = register(normalTopic, ordinary);
        IllegalStateException failure = new IllegalStateException("add failed");
        IllegalStateException cleanupFailure = new IllegalStateException("remove failed");
        HzListenersAutoRegistrar registrar = registrar(Map.of("ordinary", ordinary, "reliable", reliable));
        when(reliableTopic.addMessageListener(reliable)).thenThrow(failure);
        when(normalTopic.removeMessageListener(id)).thenThrow(cleanupFailure).thenAnswer(invocation -> {
            registrar.destroy();
            return true;
        });

        assertSame(failure, assertThrows(IllegalStateException.class, registrar::afterSingletonsInstantiated));
        assertEquals(List.of(cleanupFailure), List.of(failure.getSuppressed()));
        registrar.destroy();
        registrar.afterSingletonsInstantiated();
        verify(normalTopic, times(2)).removeMessageListener(id);
        verify(normalTopic).addMessageListener(ordinary);
    }

    @Test
    void rollbackSurvivorsGetOneAttemptWhileNewIdsCanRetryInThatSameDestroy() {
        var old = new Ordinary();
        var selfSuppressing = new Ordinary();
        var reliable = new Reliable();
        var beans = orderedBeans(old, selfSuppressing, reliable);
        var registrar = new HzListenersAutoRegistrar(hazelcast, beans);
        ITopic<Object> normalTopic = topic(false);
        ITopic<Object> reliableTopic = topic(true);
        UUID oldId = register(normalTopic, old);
        UUID selfSuppressingId = register(normalTopic, selfSuppressing);
        UUID reliableId = UUID.randomUUID();
        var failure = new IllegalStateException("add failed");
        var cleanupFailure = new IllegalStateException("rollback failed");
        var persistentFailure = new IllegalStateException("destroy failed");
        var nextFailure = new IllegalStateException("second initialization failed");
        when(reliableTopic.addMessageListener(reliable)).thenThrow(failure, nextFailure).thenReturn(reliableId);
        var fresh = new Ordinary();
        UUID freshId = register(normalTopic, fresh);
        List<UUID> attempts = new ArrayList<>();
        when(normalTopic.removeMessageListener(any(UUID.class))).thenAnswer(call -> {
            UUID id = call.getArgument(0);
            attempts.add(id);
            int attempt = Collections.frequency(attempts, id);
            if (id.equals(oldId)) {
                if (attempt < 3) {
                    throw cleanupFailure;
                }
                return true;
            }
            if (id.equals(selfSuppressingId)) {
                if (attempt == 1) {
                    throw failure;
                }
                return true;
            }
            if (id.equals(freshId)) {
                if (attempt < 4) {
                    throw persistentFailure;
                }
                return true;
            }
            throw new AssertionError("Unexpected removal: " + id);
        });
        when(reliableTopic.removeMessageListener(any(UUID.class))).thenAnswer(call -> {
            UUID id = call.getArgument(0);
            assertEquals(reliableId, id);
            attempts.add(id);
            return true;
        });

        assertSame(failure, assertThrows(IllegalStateException.class, registrar::afterSingletonsInstantiated));
        assertEquals(List.of(cleanupFailure), List.of(failure.getSuppressed()));
        assertEquals(List.of(oldId, selfSuppressingId), attempts);
        assertEquals(counts(0, 2, 0), registrar.registrationCounts());

        assertSame(nextFailure, assertThrows(IllegalStateException.class, registrar::afterSingletonsInstantiated));
        assertEquals(0, nextFailure.getSuppressed().length);
        assertEquals(List.of(oldId, selfSuppressingId), attempts);
        assertEquals(counts(0, 2, 0), registrar.registrationCounts());

        beans.registerSingleton("fresh", fresh);
        registrar.afterSingletonsInstantiated();
        assertEquals(counts(0, 3, 1), registrar.registrationCounts());
        registrar.destroy();

        assertEquals(List.of(oldId, selfSuppressingId, oldId, selfSuppressingId, freshId, reliableId, freshId), attempts);
        assertEquals(counts(0, 2, 0), registrar.registrationCounts());
        assertEquals(List.of(cleanupFailure), List.of(failure.getSuppressed()));

        registrar.destroy();
        assertEquals(List.of(oldId, selfSuppressingId, oldId, selfSuppressingId, freshId, reliableId, freshId,
                oldId, freshId), attempts);
        assertEquals(counts(0, 1, 0), registrar.registrationCounts());

        registrar.destroy();
        var expectedAttempts = List.of(oldId, selfSuppressingId, oldId, selfSuppressingId, freshId, reliableId, freshId,
                oldId, freshId, freshId);
        assertEquals(expectedAttempts, attempts);
        assertEquals(counts(0, 0, 0), registrar.registrationCounts());
        registrar.destroy();
        registrar.afterSingletonsInstantiated();
        assertEquals(expectedAttempts, attempts);
        assertEquals(counts(0, 0, 0), registrar.registrationCounts());
        verify(normalTopic).addMessageListener(old);
        verify(normalTopic).addMessageListener(selfSuppressing);
        verify(normalTopic).addMessageListener(fresh);
        verify(reliableTopic, times(3)).addMessageListener(reliable);
    }

    private void assertInvalid(Object bean, String diagnostic) {
        HzListenersAutoRegistrar registrar = registrar(Map.of("invalidBean", bean));
        IllegalStateException failure = assertThrows(IllegalStateException.class, registrar::afterSingletonsInstantiated);
        assertTrue(failure.getMessage().contains("invalidBean"), failure::getMessage);
        assertTrue(failure.getMessage().contains(diagnostic), failure::getMessage);
    }

    private HzListenersAutoRegistrar registrar(Map<String, Object> listeners) {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        listeners.forEach(beans::registerSingleton);
        return new HzListenersAutoRegistrar(hazelcast, beans);
    }

    private static DefaultListableBeanFactory orderedBeans(Object... listeners) {
        var beans = new DefaultListableBeanFactory();
        for (int i = 0; i < listeners.length; i++) {
            beans.registerSingleton("listener" + i, listeners[i]);
        }
        return beans;
    }

    private static Map<String, Integer> counts(int map, int topic, int reliableTopic) {
        return Map.of("map", map, "topic", topic, "reliableTopic", reliableTopic);
    }

    private static <L> UUID subscribe(Map<UUID, L> subscribers, UUID id, L listener) {
        subscribers.put(id, listener);
        return id;
    }

    private record Removal(UUID id, Map<String, Integer> counts) { }

    @SuppressWarnings("unchecked")
    private ITopic<Object> topic(boolean reliable) {
        ITopic<Object> topic = mock(ITopic.class);
        if (reliable) {
            when(hazelcast.getReliableTopic("orders")).thenReturn(topic);
        } else {
            when(hazelcast.getTopic("orders")).thenReturn(topic);
        }
        return topic;
    }

    private static UUID register(ITopic<Object> topic, MessageListener<Object> listener) {
        UUID id = UUID.randomUUID();
        when(topic.addMessageListener(listener)).thenReturn(id);
        return id;
    }

    @SuppressWarnings("unchecked")
    private static <T> T advised(Object target, Class<?> listenerInterface, List<String> calls) {
        ProxyFactory factory = new ProxyFactory();
        factory.setTarget(target);
        factory.setInterfaces(listenerInterface);
        factory.addAdvice((MethodInterceptor) invocation -> {
            calls.add(invocation.getMethod().getName());
            return invocation.proceed();
        });
        return (T) factory.getProxy();
    }

    @HzIMapListener(map = "orders")
    static class RecordingMapListener implements EntryAddedListener<Object, Object> {
        private final List<EntryEvent<Object, Object>> events = new ArrayList<>();
        @Override public void entryAdded(EntryEvent<Object, Object> event) { events.add(event); }
    }

    @HzTopicListener(topic = " orders ")
    static class Ordinary implements MessageListener<Object>, Runnable {
        private final List<Message<Object>> messages = new ArrayList<>();
        @Override public void onMessage(Message<Object> message) { messages.add(message); }
        @Override public void run() { }
    }

    @HzReliableTopicListener(topic = " orders ")
    static class Reliable implements ReliableMessageListener<Object> {
        private final List<Message<Object>> messages = new ArrayList<>();
        @Override public void onMessage(Message<Object> message) { messages.add(message); }
        @Override public long retrieveInitialSequence() { return 42L; }
        @Override public void storeSequence(long sequence) { }
        @Override public boolean isLossTolerant() { return true; }
        @Override public boolean isTerminal(Throwable failure) { return failure instanceof IllegalStateException; }
    }

    @HzTopicListener(topic = "orders")
    static class WrongOrdinaryType { }

    @HzReliableTopicListener(topic = "orders")
    static class WrongReliableType implements MessageListener<Object> {
        @Override public void onMessage(Message<Object> message) { }
    }

    @HzTopicListener(topic = " \t ")
    static class BlankName extends Ordinary { }

    @HzTopicListener(topic = "${orders.topic}")
    static class PlaceholderName extends Ordinary { }

    @HzTopicListener(topic = "#{'orders'}")
    static class ExpressionName extends Ordinary { }
}
