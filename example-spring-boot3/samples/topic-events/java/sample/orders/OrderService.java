package sample.orders;

public record OrderService(OrderEventPublisher publisher) {
    public void place(OrderPlaced event) {
        publisher.publish(event);
    }
}
