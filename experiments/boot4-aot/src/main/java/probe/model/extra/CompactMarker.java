package probe.model.extra;

import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;

@HzCompact
public record CompactMarker(String text) {}
