package io.github.javaquasar.hazelcast.toolkit.consumer;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.nio.serialization.HazelcastSerializationException;
import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;
import com.hazelcast.nio.serialization.genericrecord.GenericRecord;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import com.hazelcast.topic.ReliableMessageListener;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import sample.orders.OrderListeners;
import sample.orders.OrderPlaced;
import sample.orders.OrderProjection;
import sample.orders.OrderPublishers;
import sample.orders.OrderService;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class TopicEventCompatibilityTest {
    private final OrderProjection ordinary = new OrderProjection();
    private final OrderProjection reliable = new OrderProjection();
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private final ScheduledExecutorService observer = Executors.newSingleThreadScheduledExecutor();
    private HazelcastInstance member;
    private HazelcastInstance client;

    @Test
    void ordinaryCompactEvent() throws Exception {
        start(new OrderPlaced.Serializer(), true);
        var first = new OrderPlaced("ordinary-1", "order-1", 1, null);
        var duplicate = new OrderPlaced(first.eventId(), first.orderId(), 2, "must not replace the first event");

        service("orders").place(first);
        service("orders").place(duplicate);

        assertDeliveries(ordinary, List.of(first, duplicate));
        assertEquals(Map.of(first.eventId(), first), ordinary.applied());
    }

    @Test
    void reliableCompactEvent() throws Exception {
        start(new OrderPlaced.Serializer(), true);
        var sentinel = new OrderPlaced("ordinary-sentinel", "order-2", 0, null);
        var first = new OrderPlaced("reliable-1", "order-2", 1, "first");
        var second = new OrderPlaced("reliable-2", "order-2", 2, "second");

        service("orders").place(sentinel);
        service("reliableOrders").place(first);
        service("reliableOrders").place(second);

        assertDeliveries(reliable, List.of(first, second));
        assertDeliveries(ordinary, List.of(sentinel));
        assertEquals(Map.of(first.eventId(), first, second.eventId(), second), reliable.applied());
    }

    @Test
    void missingReaderCodec() throws Exception {
        var ordinaryWire = new CompletableFuture<Object>();
        var reliableWire = new CompletableFuture<Object>();
        context.registerBean("ordinaryDiagnostic", MessageListener.class,
                () -> observeRejection(new OrderListeners.Ordinary(ordinary), ordinaryWire));
        context.registerBean("reliableDiagnostic", ReliableMessageListener.class,
                () -> (ReliableMessageListener<?>) observeRejection(new OrderListeners.Reliable(reliable), reliableWire));
        var serializer = new OrderPlaced.Serializer();
        assertEquals("sample.order-placed.v1", serializer.getTypeName());
        start(serializer, false);
        var ordinaryEvent = new OrderPlaced("wire-ordinary", "order-3", 1, null);
        var reliableEvent = new OrderPlaced("wire-reliable", "order-3", 2, "wire note");

        service("orders").place(ordinaryEvent);
        service("reliableOrders").place(reliableEvent);

        assertWire(ordinaryEvent, ordinaryWire.get(10, SECONDS));
        assertWire(reliableEvent, reliableWire.get(10, SECONDS));
        assertDeliveries(ordinary, List.of());
        assertDeliveries(reliable, List.of());
        assertEquals(Map.of(), ordinary.applied());
        assertEquals(Map.of(), reliable.applied());
    }

    @Test
    void failedWriterDoesNotRetry() throws Exception {
        var writer = new FailingWriter();
        start(writer, true);
        var marker = new OrderPlaced("broken", "order-4", 1, null);
        var sentinel = new OrderPlaced("healthy", "order-4", 2, "still publishing");
        var orders = service("orders");

        var failure = assertThrows(HazelcastSerializationException.class, () -> orders.place(marker));
        assertSame(writer.failure, failure.getCause());
        assertEquals(Map.of(), ordinary.applied());

        orders.place(sentinel);

        assertDeliveries(ordinary, List.of(sentinel));
        assertEquals(Map.of(sentinel.eventId(), sentinel), ordinary.applied());
        assertEquals(1, writer.failedWrites.get());
    }

    private void start(CompactSerializer<OrderPlaced> writer, boolean readCodec) {
        String cluster = "consumer-orders-" + UUID.randomUUID();
        var config = new Config().setClusterName(cluster).setInstanceName(cluster + "-member");
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        config.getSerializationConfig().getCompactSerializationConfig().addSerializer(writer);
        member = Hazelcast.newHazelcastInstance(config);

        var clientConfig = new ClientConfig().setClusterName(cluster).setInstanceName(cluster + "-client");
        int port = member.getCluster().getLocalMember().getAddress().getPort();
        clientConfig.getNetworkConfig().addAddress("127.0.0.1:" + port);
        clientConfig.getNetworkConfig().getAutoDetectionConfig().setEnabled(false);
        clientConfig.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
        clientConfig.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
        if (readCodec) {
            clientConfig.getSerializationConfig().getCompactSerializationConfig()
                    .addSerializer(new OrderPlaced.Serializer());
        }
        client = HazelcastClient.newHazelcastClient(clientConfig);

        // The qualified publisher borrows the member; the registrar subscribes through the client.
        context.getBeanFactory().registerSingleton("ordersClient", member);
        context.getBeanFactory().registerSingleton("receivingClient", client);
        context.register(OrderPublishers.class);
        if (readCodec) {
            context.registerBean(OrderListeners.Ordinary.class, () -> new OrderListeners.Ordinary(ordinary));
            context.registerBean(OrderListeners.Reliable.class, () -> new OrderListeners.Reliable(reliable));
        }
        context.registerBean(HzListenersAutoRegistrar.class,
                () -> new HzListenersAutoRegistrar(client, context.getBeanFactory()));
        context.refresh();
    }

    @AfterEach
    void close() {
        observer.shutdownNow();
        try {
            context.close();
            if (client != null) {
                assertTrue(client.getLifecycleService().isRunning(), "context closed the borrowed receiver");
            }
            if (member != null) {
                assertTrue(member.getLifecycleService().isRunning(), "context closed the borrowed publisher");
            }
        } finally {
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
    }

    private OrderService service(String name) {
        return context.getBean(name, OrderService.class);
    }

    private void assertDeliveries(OrderProjection projection, List<OrderPlaced> expected) throws Exception {
        observedWithin(10_000, () -> projection.deliveries().size() >= expected.size());
        assertEquals(expected, projection.deliveries());
        assertFalse(observedWithin(500, () -> !expected.equals(projection.deliveries())),
                () -> "Unexpected delivery: " + projection.deliveries());
    }

    private boolean observedWithin(long millis, BooleanSupplier condition) throws Exception {
        var observed = new CompletableFuture<Boolean>();
        var poll = observer.scheduleWithFixedDelay(() -> {
            try {
                if (condition.getAsBoolean()) {
                    observed.complete(true);
                }
            } catch (RuntimeException | AssertionError failure) {
                observed.completeExceptionally(failure);
            }
        }, 0, 10, MILLISECONDS);
        try {
            return observed.get(millis, MILLISECONDS);
        } catch (TimeoutException ignored) {
            return condition.getAsBoolean();
        } finally {
            poll.cancel(false);
        }
    }

    private static void assertWire(OrderPlaced expected, Object value) {
        var wire = assertInstanceOf(GenericRecord.class, value);
        assertEquals(Set.of("event_id", "order_id", "ordinal", "note"), wire.getFieldNames());
        assertEquals(expected.eventId(), wire.getString("event_id"));
        assertEquals(expected.orderId(), wire.getString("order_id"));
        assertEquals(expected.ordinal(), wire.getInt32("ordinal"));
        assertEquals(expected.note(), wire.getString("note"));
    }

    // Capture the real listener's response on the callback thread, not a second manual projection call.
    private static MessageListener<?> observeRejection(MessageListener<OrderPlaced> listener,
                                                       CompletableFuture<Object> rejected) {
        var proxy = new ProxyFactory(listener);
        proxy.addAdvice((MethodInterceptor) invocation -> {
            if (!invocation.getMethod().getName().equals("onMessage")) {
                return invocation.proceed();
            }
            try {
                Object payload = ((Message<?>) invocation.getArguments()[0]).getMessageObject();
                var failure = assertThrows(IllegalArgumentException.class, invocation::proceed);
                assertTrue(failure.getMessage().contains("OrderPlaced"));
                rejected.complete(payload);
            } catch (Throwable failure) {
                rejected.completeExceptionally(failure);
            }
            return null;
        });
        return (MessageListener<?>) proxy.getProxy();
    }

    private static final class FailingWriter implements CompactSerializer<OrderPlaced> {
        private final OrderPlaced.Serializer delegate = new OrderPlaced.Serializer();
        private final IllegalStateException failure = new IllegalStateException("marker cannot be serialized");
        private final AtomicInteger failedWrites = new AtomicInteger();

        @Override public String getTypeName() { return delegate.getTypeName(); }
        @Override public Class<OrderPlaced> getCompactClass() { return delegate.getCompactClass(); }
        @Override public OrderPlaced read(CompactReader reader) { return delegate.read(reader); }
        @Override public void write(CompactWriter writer, OrderPlaced value) {
            if (value.eventId().equals("broken")) {
                failedWrites.incrementAndGet();
                throw failure;
            }
            delegate.write(writer, value);
        }
    }
}
