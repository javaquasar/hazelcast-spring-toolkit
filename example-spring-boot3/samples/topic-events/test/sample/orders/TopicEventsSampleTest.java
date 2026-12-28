package sample.orders;

import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.topic.ITopic;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

class TopicEventsSampleTest {
    private static final OrderPlaced FIRST = new OrderPlaced("event-1", "order-1", 1, null);
    private static final OrderPlaced SECOND = new OrderPlaced("event-2", "order-2", 2, "gift");

    @Test
    @Timeout(60)
    void publishToIndependentProjections() {
        var config = new Config().setClusterName("orders-" + UUID.randomUUID());
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        network.getJoin().getAutoDetectionConfig().setEnabled(false);
        network.getJoin().getMulticastConfig().setEnabled(false);
        network.getJoin().getTcpIpConfig().setEnabled(false);
        config.getSerializationConfig().getCompactSerializationConfig().addSerializer(new OrderPlaced.Serializer());

        var member = Hazelcast.newHazelcastInstance(config);
        var ordinary = new OrderProjection();
        var reliable = new OrderProjection();
        try {
            application(member)
                    .withBean(OrderListeners.Ordinary.class, () -> new OrderListeners.Ordinary(ordinary))
                    .withBean(OrderListeners.Reliable.class, () -> new OrderListeners.Reliable(reliable))
                    .run(context -> {
                        var orders = context.getBean("orders", OrderService.class);
                        orders.place(FIRST);
                        orders.place(FIRST);
                        context.getBean("reliableOrders", OrderService.class).place(SECOND);

                        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                            assertThat(ordinary.deliveries()).containsExactly(FIRST, FIRST);
                            assertThat(ordinary.applied()).containsOnlyKeys(FIRST.eventId());
                            assertThat(reliable.deliveries()).containsExactly(SECOND);
                            assertThat(reliable.applied()).containsOnlyKeys(SECOND.eventId());
                        });
                    });
        } finally {
            member.shutdown();
        }
    }

    private ApplicationContextRunner application(HazelcastInstance member) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class))
                .withBean("ordersClient", HazelcastInstance.class, () -> member,
                        definition -> definition.setDestroyMethodName(""))
                .withUserConfiguration(OrderPublishers.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ambiguousFailureIsNotRetriedOrRerouted(boolean reliable) {
        HazelcastInstance selected = mock(HazelcastInstance.class);
        HazelcastInstance other = mock(HazelcastInstance.class);
        ITopic<OrderPlaced> topic = mock();
        var failure = new IllegalStateException("unknown result");
        if (reliable) {
            when(selected.<OrderPlaced>getReliableTopic(OrderEventPublisher.TOPIC)).thenReturn(topic);
        } else {
            when(selected.<OrderPlaced>getTopic(OrderEventPublisher.TOPIC)).thenReturn(topic);
        }
        doThrow(failure).when(topic).publish(FIRST);

        new ApplicationContextRunner().withUserConfiguration(OrderPublishers.class)
                .withBean("ordersClient", HazelcastInstance.class, () -> selected,
                        definition -> definition.setDestroyMethodName(""))
                .withBean("other", HazelcastInstance.class, () -> other, definition -> {
                    definition.setPrimary(true);
                    definition.setDestroyMethodName("");
                })
                .run(context -> {
                    var service = context.getBean(reliable ? "reliableOrders" : "orders", OrderService.class);
                    assertThatThrownBy(() -> service.place(null)).isInstanceOf(NullPointerException.class);
                    verifyNoInteractions(selected, other);
                    assertThatThrownBy(() -> service.place(FIRST)).isSameAs(failure);
                });
        if (reliable) {
            verify(selected).getReliableTopic(OrderEventPublisher.TOPIC);
        } else {
            verify(selected).getTopic(OrderEventPublisher.TOPIC);
        }
        verify(topic).publish(FIRST);
        verifyNoMoreInteractions(selected, topic);
        verifyNoInteractions(other);
    }
}
