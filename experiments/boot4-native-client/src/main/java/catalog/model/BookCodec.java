package catalog.model;

import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

public final class BookCodec implements CompactSerializer<Book> {
    private final String prefix;
    private final AtomicInteger reads = new AtomicInteger();
    private final AtomicInteger writes = new AtomicInteger();

    public BookCodec(String prefix) {
        this.prefix = Objects.requireNonNull(prefix);
        if (prefix.isEmpty()) throw new IllegalArgumentException("Empty codec prefix");
    }

    public int reads() {
        return reads.get();
    }

    public int writes() {
        return writes.get();
    }

    @Override
    public String getTypeName() {
        return "catalog.book.v1";
    }

    @Override
    public Class<Book> getCompactClass() {
        return Book.class;
    }

    @Override
    public Book read(CompactReader reader) {
        String isbn = reader.readString("isbn");
        String title = reader.readString("title");
        if (isbn == null || !isbn.startsWith(prefix) || title == null || !title.startsWith(prefix)) {
            throw new IllegalStateException("CATALOG_CODEC_PREFIX_INVALID");
        }
        reads.incrementAndGet();
        return new Book(isbn.substring(prefix.length()), title.substring(prefix.length()));
    }

    @Override
    public void write(CompactWriter writer, Book book) {
        writer.writeString("isbn", prefix + book.isbn());
        writer.writeString("title", prefix + book.title());
        writes.incrementAndGet();
    }
}
