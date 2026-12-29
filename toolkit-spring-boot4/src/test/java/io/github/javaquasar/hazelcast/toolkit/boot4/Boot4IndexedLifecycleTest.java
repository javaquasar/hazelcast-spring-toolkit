package io.github.javaquasar.hazelcast.toolkit.boot4;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.EntryAddedListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.github.javaquasar.hazelcast.toolkit.springboot4.config.HazelcastToolkitAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.DestructionAwareBeanPostProcessor;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class Boot4IndexedLifecycleTest {
    private static final String REGISTRAR = "hzListenersAutoRegistrar";
    private static final String ATTRIBUTE = "io.github.javaquasar.hazelcast.toolkit.listenerIndex.v1";
    private static final String INDEX = "META-INF/hazelcast-toolkit/listeners-v1.tsv";
    private static final String CLIENT = "borrowedClient";
    private static final String MAP = "events";
    private static final String FIRST = "first";
    private static final String SECOND = "second";

    @TempDir
    Path temp;

    @Test
    void springClosesOnlyItsListenerOnABorrowedClient() throws Exception {
        String cluster = "boot4-indexed-" + UUID.randomUUID();
        Config config = new Config().setClusterName(cluster);
        config.setProperty("hazelcast.operation.thread.count", "3");
        config.setProperty("hazelcast.operation.generic.thread.count", "2");
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        network.getJoin().getAutoDetectionConfig().setEnabled(false);
        network.getJoin().getMulticastConfig().setEnabled(false);
        network.getJoin().getTcpIpConfig().setEnabled(false);

        HazelcastInstance member = Hazelcast.newHazelcastInstance(config);
        try {
            var sourceMember = member.getCluster().getLocalMember();
            ClientConfig clientConfig = new ClientConfig().setClusterName(cluster);
            clientConfig.getNetworkConfig().addAddress("127.0.0.1:" + sourceMember.getAddress().getPort());
            clientConfig.getConnectionStrategyConfig().getConnectionRetryConfig()
                    .setClusterConnectTimeoutMillis(10_000);
            HazelcastInstance client = HazelcastClient.newHazelcastClient(clientConfig);
            try {
                var clientMap = client.<String, String>getMap(MAP);
                var controls = new LinkedBlockingQueue<Delivery>();
                EntryAddedListener<String, String> control = event -> controls.add(Delivery.from(event));
                UUID controlId = clientMap.addEntryListener(control, true);
                try {
                    Events listener = new Events();
                    var source = member.<String, String>getMap(MAP);
                    try (var index = new Index(temp);
                         var context = indexedContext(index, client, listener, listener)) {
                        context.registerAlias(CLIENT, "clientAlias");
                        context.registerAlias(FIRST, "listenerAlias");
                        context.refresh();

                        assertEquals(Set.of(CLIENT), context.getBeansOfType(HazelcastInstance.class).keySet());
                        assertSame(client, context.getBean("clientAlias"));
                        assertSame(listener, context.getBean("listenerAlias"));
                        assertSame(listener, context.getBean(SECOND));
                        assertEquals(Set.of(REGISTRAR),
                                context.getBeansOfType(HzListenersAutoRegistrar.class).keySet());
                        var registrar = context.getBean(REGISTRAR, HzListenersAutoRegistrar.class);
                        assertSame(HzListenersAutoRegistrar.class, registrar.getClass());
                        assertEquals(1, registrar.registrationCounts().get("map"));

                        var before = new Delivery("before", "open", sourceMember.getUuid());
                        source.set(before.key(), before.value());
                        assertEquals(before, listener.deliveries.poll(10, SECONDS));
                        assertEquals(before, controls.poll(10, SECONDS));
                        assertNull(listener.deliveries.poll(500, MILLISECONDS), "duplicate callback");

                        context.close();
                        assertEquals(0, registrar.registrationCounts().get("map"));
                        context.close();

                        var after = new Delivery("after", "closed", sourceMember.getUuid());
                        source.set(after.key(), after.value());
                        assertEquals(after, controls.poll(10, SECONDS), "independent client listener lost delivery");
                        assertNull(listener.deliveries.poll(500, MILLISECONDS), "removed listener received an event");
                        assertTrue(client.getLifecycleService().isRunning());
                        assertEquals(after.value(), clientMap.get(after.key()));
                    }
                } finally {
                    if (client.getLifecycleService().isRunning()) {
                        clientMap.removeEntryListener(controlId);
                    }
                }
            } finally {
                client.shutdown();
            }
        } finally {
            member.shutdown();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rollsBackBeforeSpringDestructionAndRetriesOnlyFailedRemoval(boolean failFirstRemoval) throws Exception {
        var client = mock(HazelcastInstance.class);
        var map = mockMap(client);
        var first = new Events();
        var second = new Events();
        EntryAddedListener<String, String> foreign = event -> { };
        UUID foreignId = UUID.randomUUID();
        UUID ownedId = UUID.randomUUID();
        var addFailure = new IllegalStateException("second registration failed");
        var removeFailure = new IllegalStateException("first removal failed");
        var lifecycle = new RegistrarObserver();
        when(map.addEntryListener(foreign, true)).thenReturn(foreignId);
        when(map.addEntryListener(first, true)).thenReturn(ownedId);
        when(map.addEntryListener(second, true)).thenThrow(addFailure);
        if (failFirstRemoval) {
            when(map.removeEntryListener(ownedId)).thenThrow(removeFailure).thenAnswer(call -> {
                lifecycle.registrar.destroy();
                return true;
            });
        } else {
            when(map.removeEntryListener(ownedId)).thenReturn(true);
        }
        assertEquals(foreignId, map.addEntryListener(foreign, true));

        try (var index = new Index(temp);
             var context = indexedContext(index, client, first, second)) {
            context.addBeanFactoryPostProcessor(beans -> beans.addBeanPostProcessor(lifecycle));

            assertSame(addFailure, assertThrows(IllegalStateException.class, context::refresh));
            assertEquals(failFirstRemoval ? List.of(removeFailure) : List.of(),
                    List.of(addFailure.getSuppressed()));
            assertEquals(List.of(failFirstRemoval ? 1 : 0), lifecycle.countsBeforeDestruction);
            assertEquals(0, lifecycle.registrar.registrationCounts().get("map"));
            context.close();
            context.close();
        }

        var order = inOrder(map);
        order.verify(map).addEntryListener(foreign, true);
        order.verify(map).addEntryListener(first, true);
        order.verify(map).addEntryListener(second, true);
        order.verify(map, times(failFirstRemoval ? 2 : 1)).removeEntryListener(ownedId);
        verifyNoMoreInteractions(map);
        verify(client, never()).shutdown();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reentrantDestructionDuringRegistrationRemovesTheLateIdAndSkipsTheNextListener(
            boolean failFirstRemoval) throws Exception {
        var client = mock(HazelcastInstance.class);
        var map = mockMap(client);
        var first = new Events();
        var second = new Events();
        UUID ownedId = UUID.randomUUID();
        var lifecycle = new RegistrarObserver();
        when(map.addEntryListener(first, true)).thenAnswer(call -> {
            lifecycle.registrar.destroy();
            return ownedId;
        });
        if (failFirstRemoval) {
            when(map.removeEntryListener(ownedId)).thenThrow(new IllegalStateException("late removal failed"))
                    .thenAnswer(call -> {
                        assertEquals(1, lifecycle.registrar.registrationCounts().get("map"));
                        lifecycle.registrar.destroy();
                        return true;
                    });
        } else {
            when(map.removeEntryListener(ownedId)).thenReturn(true);
        }

        try (var index = new Index(temp);
             var context = indexedContext(index, client, first, second)) {
            context.addBeanFactoryPostProcessor(beans -> beans.addBeanPostProcessor(lifecycle));
            context.refresh();

            assertSame(lifecycle.registrar, context.getBean(REGISTRAR));
            assertEquals(0, lifecycle.registrar.registrationCounts().get("map"));
            verify(map, times(failFirstRemoval ? 2 : 1)).removeEntryListener(ownedId);
            context.close();
            assertEquals(List.of(0), lifecycle.countsBeforeDestruction);
        }
        verify(map).addEntryListener(first, true);
        verifyNoMoreInteractions(map);
        verify(client, never()).shutdown();
    }

    @SuppressWarnings("unchecked")
    private static IMap<String, String> mockMap(HazelcastInstance client) {
        IMap<String, String> map = mock(IMap.class);
        when(client.<String, String>getMap(MAP)).thenReturn(map);
        return map;
    }

    private static AnnotationConfigApplicationContext indexedContext(
            Index index, HazelcastInstance client, Events first, Events second) {
        var context = new AnnotationConfigApplicationContext();
        context.setClassLoader(index.loader);
        var clientDefinition = new RootBeanDefinition(HazelcastInstance.class, () -> client);
        clientDefinition.setDestroyMethodName("");
        context.registerBeanDefinition(CLIENT, clientDefinition);
        context.registerBean(FIRST, Events.class, () -> first);
        context.registerBean(SECOND, Events.class, () -> second);
        context.register(HazelcastToolkitAutoConfiguration.class);
        context.addBeanFactoryPostProcessor(beans ->
                beans.getBeanDefinition(REGISTRAR).setAttribute(ATTRIBUTE, index.digest));
        return context;
    }

    private static final class Index implements AutoCloseable {
        private final URLClassLoader loader;
        private final String digest;

        private Index(Path root) throws IOException, NoSuchAlgorithmException {
            byte[] bytes = (CLIENT + "\n" + row(FIRST) + row(SECOND)).getBytes(UTF_8);
            Path file = root.resolve(INDEX);
            Files.createDirectories(file.getParent());
            Files.write(file, bytes);
            digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            loader = new URLClassLoader(new URL[]{root.toUri().toURL()}, Events.class.getClassLoader());
        }

        private static String row(String name) {
            return name + "\t" + Events.class.getName() + "\t" + MAP + "\ttrue\tfalse\n";
        }

        @Override
        public void close() throws IOException {
            loader.close();
        }
    }

    private static final class RegistrarObserver implements DestructionAwareBeanPostProcessor {
        private final List<Integer> countsBeforeDestruction = new ArrayList<>();
        private HzListenersAutoRegistrar registrar;

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (REGISTRAR.equals(beanName)) {
                registrar = (HzListenersAutoRegistrar) bean;
            }
            return bean;
        }

        @Override
        public boolean requiresDestruction(Object bean) {
            return bean instanceof HzListenersAutoRegistrar;
        }

        @Override
        public void postProcessBeforeDestruction(Object bean, String beanName) {
            assertSame(registrar, bean);
            countsBeforeDestruction.add(registrar.registrationCounts().get("map"));
        }
    }

    @HzIMapListener(map = MAP)
    static final class Events implements EntryAddedListener<String, String> {
        private final LinkedBlockingQueue<Delivery> deliveries = new LinkedBlockingQueue<>();

        @Override
        public void entryAdded(EntryEvent<String, String> event) {
            deliveries.add(Delivery.from(event));
        }
    }

    private record Delivery(String key, String value, UUID memberId) {
        static Delivery from(EntryEvent<String, String> event) {
            return new Delivery(event.getKey(), event.getValue(), event.getMember().getUuid());
        }
    }
}
