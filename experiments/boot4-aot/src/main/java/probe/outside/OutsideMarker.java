package probe.outside;

import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;

@HzCompact
public record OutsideMarker(String text) {}
