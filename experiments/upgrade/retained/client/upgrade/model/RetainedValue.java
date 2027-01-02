package upgrade.model;

import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

@HzCompact(serializer = RetainedSerializer.class)
public record RetainedValue(String sequence, String writer, int revision, String text, String[] tags) {
    public static RetainedValue expected(String sequence, String challenge, String writer, String kind) {
        return new RetainedValue(sequence, writer, "B".equals(kind) ? 2 : 1,
                kind + ":" + challenge, new String[]{sequence, kind});
    }

    public boolean sameFields(RetainedValue other) {
        return sequence.equals(other.sequence) && writer.equals(other.writer) && revision == other.revision
                && text.equals(other.text) && Arrays.equals(tags, other.tags);
    }

    public String digest() throws NoSuchAlgorithmException {
        String fields = String.join("\n", "retained-v1", sequence, writer, Integer.toString(revision),
                text, String.join("\n", tags), "");
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(fields.getBytes(StandardCharsets.UTF_8)));
    }
}
