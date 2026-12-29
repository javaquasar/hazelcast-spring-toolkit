package catalog.model;

import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;

@HzCompact(serializer = BookCodec.class)
public record Book(String isbn, String title) {
}
