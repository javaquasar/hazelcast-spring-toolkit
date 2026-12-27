package upgrade.scanner;

import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;

public final class ScannerTypes {

    private ScannerTypes() {
    }

    @HzCompact
    public record ReflectiveValue(int value) {
    }

    @HzCompact(serializer = ExplicitValueSerializer.class)
    public record ExplicitValue(int value) {
    }

    public static final class ExplicitValueSerializer implements CompactSerializer<ExplicitValue> {
        static final String TYPE_NAME = "upgrade-scanner-explicit-value";

        @Override
        public ExplicitValue read(CompactReader reader) {
            return new ExplicitValue(reader.readInt32("value"));
        }

        @Override
        public void write(CompactWriter writer, ExplicitValue value) {
            writer.writeInt32("value", value.value());
        }

        @Override
        public String getTypeName() {
            return TYPE_NAME;
        }

        @Override
        public Class<ExplicitValue> getCompactClass() {
            return ExplicitValue.class;
        }
    }
}
