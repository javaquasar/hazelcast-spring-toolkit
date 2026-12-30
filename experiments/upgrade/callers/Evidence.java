package upgrade.callers;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

final class Evidence {
    private final Map<String, String> rows = new TreeMap<>();

    Evidence(String[] args, Class<?> entry) throws Exception {
        equal(17, Runtime.version().feature(), "Java feature version");
        equal(2, args.length, "launch arguments");
        put("run", args[0]);
        origin(entry);
        origin(Evidence.class);
        var resources = Collections.list(entry.getClassLoader().getResources("META-INF/upgrade-caller-compile"));
        equal(1, resources.size(), "compilation stamp resources");
        // The stamp must travel with the loaded classes, not an adjacent classpath entry.
        var connection = (java.net.JarURLConnection) resources.get(0).openConnection();
        equal(entry.getProtectionDomain().getCodeSource().getLocation(), connection.getJarFileURL(),
                "compilation stamp archive");
        try (var stream = connection.getInputStream()) {
            put("compileStamp", new String(stream.readAllBytes(), StandardCharsets.US_ASCII));
        }
    }

    void origin(Class<?> type) throws Exception {
        var urls = Collections.list(type.getClassLoader().getResources(type.getName().replace('.', '/') + ".class"));
        equal(1, urls.size(), "class resources for " + type.getName());
        var source = type.getProtectionDomain().getCodeSource();
        put("origin." + type.getName(), Path.of(source.getLocation().toURI()).toRealPath().toString());
    }

    void put(String key, Object value) {
        if (rows.putIfAbsent(key, String.valueOf(value)) != null) {
            throw new AssertionError("Duplicate result: " + key);
        }
    }

    void write(String[] args) throws Exception {
        var lines = new ArrayList<String>();
        rows.forEach((key, value) -> lines.add(key + "=" + value));
        Files.write(Path.of(args[1]), lines, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    static void equal(Object expected, Object actual, String subject) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(subject + ": expected " + expected + ", got " + actual);
        }
    }
}
