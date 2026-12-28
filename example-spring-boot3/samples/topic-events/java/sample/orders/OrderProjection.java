package sample.orders;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** In-memory demonstration only. Both histories are scoped to one short sample run. */
public final class OrderProjection {
    private final List<OrderPlaced> deliveries = new ArrayList<>();
    private final Map<String, OrderPlaced> applied = new HashMap<>();

    public synchronized void accept(Object payload) {
        if (!(payload instanceof OrderPlaced event)) {
            throw new IllegalArgumentException("Expected OrderPlaced; check the receiver's Compact serializer");
        }
        deliveries.add(event);
        applied.putIfAbsent(event.eventId(), event);
    }

    public synchronized List<OrderPlaced> deliveries() {
        return List.copyOf(deliveries);
    }

    public synchronized Map<String, OrderPlaced> applied() {
        return Map.copyOf(applied);
    }
}
