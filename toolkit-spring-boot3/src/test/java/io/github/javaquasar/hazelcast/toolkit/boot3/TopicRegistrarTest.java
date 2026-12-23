package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.topic.ITopic;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import com.hazelcast.topic.ReliableMessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzReliableTopicListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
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
        register(normalTopic, foreign);
        normalTopic.addMessageListener(foreign);
        when(normalTopic.removeMessageListener(normalId)).thenThrow(new IllegalStateException("stopping"));
        HzListenersAutoRegistrar registrar = registrar(Map.of("ordinary", ordinary, "second", second, "reliable", reliable));

        registrar.afterSingletonsInstantiated();
        registrar.destroy();

        verify(normalTopic).addMessageListener(ordinary);
        verify(normalTopic).addMessageListener(second);
        verify(normalTopic).addMessageListener(foreign);
        verify(reliableTopic).addMessageListener(reliable);
        verify(normalTopic).removeMessageListener(normalId);
        verify(normalTopic).removeMessageListener(secondId);
        verify(reliableTopic).removeMessageListener(reliableId);
        verifyNoMoreInteractions(normalTopic, reliableTopic);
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

    @HzTopicListener(topic = " orders ")
    static class Ordinary implements MessageListener<Object>, Runnable {
        @Override public void onMessage(Message<Object> message) { }
        @Override public void run() { }
    }

    @HzReliableTopicListener(topic = " orders ")
    static class Reliable implements ReliableMessageListener<Object> {
        @Override public void onMessage(Message<Object> message) { }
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
