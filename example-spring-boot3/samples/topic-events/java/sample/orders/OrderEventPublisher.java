package sample.orders;

import com.hazelcast.core.HazelcastInstance;

import java.util.Objects;
import java.util.function.Supplier;

@FunctionalInterface
public interface OrderEventPublisher {
    String TOPIC = "orders";

    void publish(OrderPlaced event);

    static OrderEventPublisher ordinary(Supplier<HazelcastInstance> client) {
        return event -> {
            Objects.requireNonNull(event, "event");
            client.get().<OrderPlaced>getTopic(TOPIC).publish(event);
        };
    }

    static OrderEventPublisher reliable(Supplier<HazelcastInstance> client) {
        return event -> {
            Objects.requireNonNull(event, "event");
            client.get().<OrderPlaced>getReliableTopic(TOPIC).publish(event);
        };
    }
}
