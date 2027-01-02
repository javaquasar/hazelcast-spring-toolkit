package upgrade.model;

import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;

import java.util.concurrent.atomic.AtomicInteger;

public final class RetainedSerializer implements CompactSerializer<RetainedValue> {
    private static final AtomicInteger READS = new AtomicInteger();
    private static final AtomicInteger WRITES = new AtomicInteger();

    public static int reads() {
        return READS.get();
    }

    public static int writes() {
        return WRITES.get();
    }

    @Override
    public RetainedValue read(CompactReader reader) {
        var value = new RetainedValue(reader.readString("sequenceId"), reader.readString("writerNonce"),
                reader.readInt32("valueRevision"), reader.readString("challengeText"),
                reader.readArrayOfString("recordTags"));
        READS.incrementAndGet();
        return value;
    }

    @Override
    public void write(CompactWriter writer, RetainedValue value) {
        writer.writeString("sequenceId", value.sequence());
        writer.writeString("writerNonce", value.writer());
        writer.writeInt32("valueRevision", value.revision());
        writer.writeString("challengeText", value.text());
        writer.writeArrayOfString("recordTags", value.tags());
        WRITES.incrementAndGet();
    }

    @Override
    public String getTypeName() {
        return "retained-upgrade-v1";
    }

    @Override
    public Class<RetainedValue> getCompactClass() {
        return RetainedValue.class;
    }
}
