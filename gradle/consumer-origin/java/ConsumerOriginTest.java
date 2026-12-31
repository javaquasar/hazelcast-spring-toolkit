import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.JarURLConnection;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConsumerOriginTest {
    @Test
    void loadsVerifiedArtifactsOnly() throws Exception {
        verify("hazelcast", "com.hazelcast.core.Hazelcast");
        if (System.getProperty("minimal.boot") != null) {
            verify("spring-boot", "org.springframework.boot.SpringApplication");
            verify("logback-classic", org.slf4j.LoggerFactory.getILoggerFactory().getClass().getName());
        }
        verify("hazelcast-spring", "com.hazelcast.spring.context.SpringManagedContext");
        String spring = System.getProperty("origin.hazelcast-spring");
        boolean affected = spring != null && new File(spring).getName().equals("hazelcast-spring-5.6.0.jar");
        assertEquals(affected ? "com.hazelcast.spring.HazelcastObjectExtractionConfiguration" : null,
                System.getProperty("spring.autoconfigure.exclude"), "Unexpected object extraction workaround");
        String base = "io.github.javaquasar.hazelcast.toolkit.";
        String boot = System.getProperty("origin.boot");
        verify("hazelcast-toolkit-core", base + "annotation.HzCompact");
        verify("hazelcast-toolkit-scan-api", base + "scan.api.ClassScanner");
        verify("hazelcast-toolkit-scan-reflections", base + "scan.reflections.ReflectionsClassScanner");
        verify("hazelcast-toolkit-runtime", base + "hazelcast.HazelcastClientFactory");
        verify("hazelcast-toolkit-metrics-spring", base + "metrics.spring.HazelcastNearCacheMetricsBinder");
        verify("hazelcast-toolkit-spring-common", base + "spring.actuator.HazelcastToolkitDiagnostics");
        verify("hazelcast-toolkit-spring-common", base + "spring.listener.HzListenersAutoRegistrar");
        verify("hazelcast-toolkit-spring-common", base + "spring.cache.HazelcastJCacheManagerFactory");
        verify("hazelcast-toolkit-spring-boot" + boot, base + "springboot" + boot + ".config.HazelcastToolkitAutoConfiguration");
        if (boot.equals("3") && System.getProperty("minimal.boot") == null) {
            verify("hazelcast-toolkit-test", base + "test.HazelcastTestCluster");
        }
    }

    private static void verify(String module, String type) throws Exception {
        var loader = ConsumerOriginTest.class.getClassLoader();
        var origins = Collections.list(loader.getResources(type.replace('.', '/') + ".class"));
        String expected = System.getProperty("origin." + module);
        if (module.equals("hazelcast-spring") && expected == null) {
            assertEquals(0, origins.size(), type);
            return;
        }
        assertEquals(1, origins.size(), () -> type + ": " + origins);
        // Check optional integration resources without linking their absent dependencies.
        if (System.getProperty("origin.hazelcast-spring") == null &&
                (module.endsWith("metrics-spring") || module.endsWith("spring-common"))) {
            var resource = (JarURLConnection) origins.get(0).openConnection();
            assertEquals(expected, new File(resource.getJarFileURL().toURI()).getCanonicalPath(), type);
            return;
        }
        var source = Class.forName(type, false, loader).getProtectionDomain().getCodeSource();
        var actual = new File(source.getLocation().toURI()).getCanonicalPath();
        System.out.println(type + " loaded from " + actual);
        assertEquals(expected, actual, type);
    }
}
