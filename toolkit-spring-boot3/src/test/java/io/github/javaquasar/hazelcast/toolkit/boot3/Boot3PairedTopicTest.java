package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.topic.MessageListener;
import io.github.javaquasar.hazelcast.toolkit.boot3.Boot3TopicListenerIntegrationTest.OrderTopicReceivers;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.HazelcastClientRegistry;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings.Binding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import sample.orders.OrderEventPublisher;
import sample.orders.OrderPlaced;
import sample.orders.OrderService;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static io.github.javaquasar.hazelcast.toolkit.boot3.Boot3TopicListenerIntegrationTest.order;
import static io.github.javaquasar.hazelcast.toolkit.boot3.Boot3TopicListenerIntegrationTest.topicClient;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static sample.orders.OrderEventPublisher.TOPIC;

class Boot3PairedTopicTest extends Boot3MultiClusterBindingsSupport {
    private static final Duration QUIET = Duration.ofMillis(500);

    @Override
    @BeforeEach
    void connect() {
        for (String id : IDS) {
            assertTimeoutPreemptively(LIFECYCLE, () -> clusters.restart(id));
            assertTimeout(LIFECYCLE, () -> {
                clients.put(id, topicClient(clusters.member(id), id));
            });
        }
        assertThat(localMember("orders").getUuid()).isNotEqualTo(localMember("catalog").getUuid());
    }

    @Test
    void typedPublisherRejectsDetachedRouteWhilePeerAndBorrowedClientsSurvive() throws IOException {
        var orders = new OrderTopicReceivers();
        var catalog = new OrderTopicReceivers();
        var foreignOrders = new OrderTopicReceivers();
        var foreignCatalog = new OrderTopicReceivers();
        clients.get("orders").<OrderPlaced>getTopic(TOPIC).addMessageListener(foreignOrders.ordinaryListener());
        clients.get("catalog").<OrderPlaced>getTopic(TOPIC).addMessageListener(foreignCatalog.ordinaryListener());

        var ordersBefore = order("orders-before-detach", 1);
        var catalogBefore = order("catalog-before-detach", 1);
        var detachedSentinel = order("orders-borrowed-after-detach", 2);
        var catalogAfter = order("catalog-after-peer-detach", 2);
        var ordersAfterClose = order("orders-borrowed-after-close", 3);
        var catalogAfterClose = order("catalog-borrowed-after-close", 3);
        var bindings = List.of(new Binding("orders", "ordersHz", null, List.of()),
                new Binding("catalog", "catalogHz", null, List.of("catalogListener")));

        try (var loader = new FilteredClassLoader("org.springframework.jdbc", "javax.cache",
                "org.springframework.cache.jcache")) {
            application("orders", bindings, true)
                    .withClassLoader(loader)
                    .withUserConfiguration(PairedServices.class)
                    .withBean("ordersListener", MessageListener.class, orders::ordinaryListener)
                    .withBean("catalogListener", MessageListener.class, catalog::ordinaryListener)
                    .run(context -> {
                        var registry = assertBindings(context);
                        for (String id : IDS) {
                            assertThat(registry.diagnostics(id))
                                    .containsEntry("listeners", Map.of("map", 0, "topic", 1, "reliableTopic", 0));
                        }
                        var ordersService = context.getBean("pairedOrders", OrderService.class);
                        var catalogService = context.getBean("pairedCatalog", OrderService.class);
                        ordersService.place(ordersBefore);
                        catalogService.place(catalogBefore);
                        eventually("same topic name stays isolated by binding").during(QUIET).untilAsserted(() -> {
                            orders.assertDeliveries(List.of(ordersBefore), List.of());
                            catalog.assertDeliveries(List.of(catalogBefore), List.of());
                            foreignOrders.assertDeliveries(List.of(ordersBefore), List.of());
                            foreignCatalog.assertDeliveries(List.of(catalogBefore), List.of());
                        });

                        assertTimeoutPreemptively(LIFECYCLE, () -> registry.detach("orders"));
                        assertThatThrownBy(() -> ordersService.place(order("rejected-after-detach", 2)))
                                .isInstanceOf(IllegalStateException.class).hasMessage("Client binding detached");
                        assertThat(registry.status("orders")).isEqualTo("DOWN");
                        assertThat(registry.ready()).isFalse();
                        assertConnected(registry, "catalog");
                        clients.get("orders").<OrderPlaced>getTopic(TOPIC).publish(detachedSentinel);
                        catalogService.place(catalogAfter);
                        eventually("peer and foreign listeners survive detach without routing the rejected order")
                                .during(QUIET).untilAsserted(() -> {
                                    orders.assertDeliveries(List.of(ordersBefore), List.of());
                                    catalog.assertDeliveries(List.of(catalogBefore, catalogAfter), List.of());
                                    foreignOrders.assertDeliveries(List.of(ordersBefore, detachedSentinel), List.of());
                                    foreignCatalog.assertDeliveries(List.of(catalogBefore, catalogAfter), List.of());
                                });
                        assertTimeoutPreemptively(LIFECYCLE, context::close);
                    });
        }

        assertThat(clients.values()).allMatch(client -> client.getLifecycleService().isRunning());
        clients.get("orders").<OrderPlaced>getTopic(TOPIC).publish(ordersAfterClose);
        clients.get("catalog").<OrderPlaced>getTopic(TOPIC).publish(catalogAfterClose);
        eventually("both borrowed routes work after context close").during(QUIET).untilAsserted(() -> {
            orders.assertDeliveries(List.of(ordersBefore), List.of());
            catalog.assertDeliveries(List.of(catalogBefore, catalogAfter), List.of());
            foreignOrders.assertDeliveries(List.of(ordersBefore, detachedSentinel, ordersAfterClose), List.of());
            foreignCatalog.assertDeliveries(List.of(catalogBefore, catalogAfter, catalogAfterClose), List.of());
        });
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class PairedServices {
        @Bean
        OrderService pairedOrders(HazelcastClientRegistry registry) {
            return new OrderService(OrderEventPublisher.ordinary(() -> registry.client("orders")));
        }

        @Bean
        OrderService pairedCatalog(HazelcastClientRegistry registry) {
            return new OrderService(OrderEventPublisher.ordinary(() -> registry.client("catalog")));
        }
    }
}
