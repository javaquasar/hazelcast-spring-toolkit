package sample.orders;

import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import com.hazelcast.topic.ReliableMessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzReliableTopicListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;

public final class OrderListeners {
    private OrderListeners() {}

    @HzTopicListener(topic = OrderEventPublisher.TOPIC)
    public record Ordinary(OrderProjection projection) implements MessageListener<OrderPlaced> {
        @Override
        public void onMessage(Message<OrderPlaced> message) {
            projection.accept(message.getMessageObject());
        }
    }

    @HzReliableTopicListener(topic = OrderEventPublisher.TOPIC)
    public record Reliable(OrderProjection projection) implements ReliableMessageListener<OrderPlaced> {
        @Override
        public void onMessage(Message<OrderPlaced> message) {
            projection.accept(message.getMessageObject());
        }

        @Override
        public long retrieveInitialSequence() {
            return -1; // New messages only.
        }

        @Override
        public void storeSequence(long sequence) {
            // This example has no durable resume position.
        }

        @Override
        public boolean isLossTolerant() {
            return false;
        }

        @Override
        public boolean isTerminal(Throwable failure) {
            return true;
        }

        @Override
        public void onCancel() {
            // The application owns any alerting or recovery policy.
        }
    }
}
