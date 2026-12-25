package probe.model;

import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;
import java.util.concurrent.atomic.AtomicInteger;

public final class LetterCodec implements CompactSerializer<Letter> {
    private final String marker;
    public final AtomicInteger reads = new AtomicInteger();
    public final AtomicInteger writes = new AtomicInteger();

    public LetterCodec(String marker) {
        this.marker = marker;
    }

    @Override public String getTypeName() { return "probe.letter.v1"; }
    @Override public Class<Letter> getCompactClass() { return Letter.class; }

    @Override
    public void write(CompactWriter writer, Letter value) {
        writes.incrementAndGet();
        writer.writeString("wire", marker + value.text());
    }

    @Override
    public Letter read(CompactReader reader) {
        String wire = reader.readString("wire");
        if (wire == null || !wire.startsWith(marker)) throw new IllegalStateException("Missing wire marker");
        reads.incrementAndGet();
        return new Letter(wire.substring(marker.length()));
    }
}
