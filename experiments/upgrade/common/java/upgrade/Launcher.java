package upgrade;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.TreeMap;

/** Runs with just the frozen consumer and its verified, ordered runtime. */
public final class Launcher {
    private static final TreeMap<String, String> origins = new TreeMap<>();

    private static void verify(String name, String artifact) throws Exception {
        var loader = Launcher.class.getClassLoader();
        var urls = Collections.list(loader.getResources(name.replace('.', '/') + ".class"));
        var actual = Class.forName(name, false, loader).getProtectionDomain().getCodeSource();
        var path = Path.of(actual.getLocation().toURI()).toRealPath();
        if (urls.size() != 1 || !Files.isSameFile(path, Path.of(System.getProperty("origin." + artifact)))) {
            throw new AssertionError("Unexpected class origin: " + name);
        }
        if (artifact.startsWith("hazelcast-toolkit-")) origins.put("origin." + artifact, path.toString());
    }

    private static void verifyOrigins(String boot) throws Exception {
        String base = "io.github.javaquasar.hazelcast.toolkit.";
        verify("upgrade.Probe", "consumer");
        verify(base + "example.boot" + boot + ".ExampleSpringBoot" + boot + "Application", "consumer");
        verify("org.springframework.boot.SpringApplication", "spring-boot");
        verify("com.hazelcast.core.Hazelcast", "hazelcast");
        verify("com.hazelcast.spring.context.SpringManagedContext", "hazelcast-spring");
        verify(base + "annotation.HzCompact", "hazelcast-toolkit-core");
        verify(base + "scan.api.ClassScanner", "hazelcast-toolkit-scan-api");
        verify(base + "scan.reflections.ReflectionsClassScanner", "hazelcast-toolkit-scan-reflections");
        verify(base + "hazelcast.HazelcastClientFactory", "hazelcast-toolkit-runtime");
        verify(base + "metrics.spring.HazelcastNearCacheMetricsBinder", "hazelcast-toolkit-metrics-spring");
        verify(base + "spring.cache.HazelcastJCacheManagerFactory", "hazelcast-toolkit-spring-common");
        verify(base + "test.HazelcastTestCluster", "hazelcast-toolkit-test");
        verify(base + "springboot" + boot + ".config.HazelcastToolkitAutoConfiguration",
                "hazelcast-toolkit-spring-boot" + boot);
    }

    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature() != 17) throw new AssertionError("Expected Java 17");
        var direct = ProbeSupport.Direct.fromProperties();
        if (direct != null && !"normal".equals(args[3])) {
            throw new IllegalArgumentException("Direct launches cannot use historical rejection controls");
        }
        verifyOrigins(args[0]);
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
