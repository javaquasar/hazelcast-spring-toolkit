package sample.orders;

import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;

import java.util.Objects;

public record OrderPlaced(String eventId, String orderId, int ordinal, String note) {
    public OrderPlaced {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(orderId, "orderId");
    }

    public static final class Serializer implements CompactSerializer<OrderPlaced> {
        @Override
        public String getTypeName() {
            return "sample.order-placed.v1";
        }

        @Override
        public Class<OrderPlaced> getCompactClass() {
            return OrderPlaced.class;
        }

        @Override
        public void write(CompactWriter writer, OrderPlaced event) {
            writer.writeString("event_id", event.eventId());
            writer.writeString("order_id", event.orderId());
            writer.writeInt32("ordinal", event.ordinal());
            writer.writeString("note", event.note());
        }

        @Override
        public OrderPlaced read(CompactReader reader) {
            return new OrderPlaced(reader.readString("event_id"), reader.readString("order_id"),
                    reader.readInt32("ordinal"), reader.readString("note"));
        }
    }
}
