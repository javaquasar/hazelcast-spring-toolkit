package upgrade;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;

public final class Launcher {
    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature() != 17) throw new AssertionError("Expected Java 17");
        var direct = ProbeSupport.Direct.fromProperties();
        if (direct != null && !"normal".equals(args[3])) {
            throw new IllegalArgumentException("Direct launches cannot use historical rejection controls");
        }
        var origins = Origins.verify(args[0], "upgrade.Probe");
        if ("3".equals(args[0])) {
            Class.forName("upgrade.scanner.ScannerExample").getMethod("verify").invoke(null);
        }
        var values = new TreeMap<String, String>();
        try {
            values.putAll(direct == null ? Probe.run() : Probe.run(direct));
        } catch (AssertionError failure) {
            if (!"normal".equals(args[3]) && args[3].equals(failure.getMessage())
                    && failure.getSuppressed().length == 0) {
                values.put("rejected", args[3]);
            } else {
                throw failure;
            }
        }
        if (direct != null) values.putAll(direct.observations());
        values.put("run", args[1]);
        values.putAll(origins);
        try (var writer = Files.newBufferedWriter(Path.of(args[2]))) {
            for (var item : values.entrySet()) {
                writer.write(item.getKey() + "=" + item.getValue());
                writer.newLine();
            }
        }
    }
}
