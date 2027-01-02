package upgrade;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.TreeMap;

/** Runs with just the frozen consumer and its verified, ordered runtime. */
final class Origins {
    private static final TreeMap<String, String> origins = new TreeMap<>();

    private static void check(String name, String artifact) throws Exception {
        var loader = Origins.class.getClassLoader();
        var urls = Collections.list(loader.getResources(name.replace('.', '/') + ".class"));
        var actual = Class.forName(name, false, loader).getProtectionDomain().getCodeSource();
        var path = Path.of(actual.getLocation().toURI()).toRealPath();
        if (urls.size() != 1 || !Files.isSameFile(path, Path.of(System.getProperty("origin." + artifact)))) {
            throw new AssertionError("Unexpected class origin: " + name);
        }
        if (artifact.startsWith("hazelcast-toolkit-")) origins.put("origin." + artifact, path.toString());
    }

    static TreeMap<String, String> verify(String boot, String consumerClass) throws Exception {
        String base = "io.github.javaquasar.hazelcast.toolkit.";
        check(consumerClass, "consumer");
        if ("upgrade.Probe".equals(consumerClass)) {
            check(base + "example.boot" + boot + ".ExampleSpringBoot" + boot + "Application", "consumer");
        }
        check("org.springframework.boot.SpringApplication", "spring-boot");
        check("com.hazelcast.core.Hazelcast", "hazelcast");
        check("com.hazelcast.spring.context.SpringManagedContext", "hazelcast-spring");
        check(base + "annotation.HzCompact", "hazelcast-toolkit-core");
        check(base + "scan.api.ClassScanner", "hazelcast-toolkit-scan-api");
        check(base + "scan.reflections.ReflectionsClassScanner", "hazelcast-toolkit-scan-reflections");
        check(base + "hazelcast.HazelcastClientFactory", "hazelcast-toolkit-runtime");
        check(base + "metrics.spring.HazelcastNearCacheMetricsBinder", "hazelcast-toolkit-metrics-spring");
        check(base + "spring.cache.HazelcastJCacheManagerFactory", "hazelcast-toolkit-spring-common");
        check(base + "test.HazelcastTestCluster", "hazelcast-toolkit-test");
        check(base + "springboot" + boot + ".config.HazelcastToolkitAutoConfiguration",
                "hazelcast-toolkit-spring-boot" + boot);
        return origins;
    }
}
