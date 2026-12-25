package probe.model;

import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;

@HzCompact(serializer = LetterCodec.class)
public record Letter(String text) {}
