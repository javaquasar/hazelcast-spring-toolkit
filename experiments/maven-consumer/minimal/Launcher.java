package mavenfirststart;

import com.hazelcast.instance.BuildInfoProvider;
import firststart.FirstStart;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringBootVersion;

import java.nio.file.Path;
import java.util.Collections;

/** Checks the Maven runtime before invoking the shared first-start application. */
public final class Launcher {
    private static final String TOOLKIT = "io.github.javaquasar.hazelcast.toolkit.";

    public static void main(String[] args) throws Exception {
        String boot = args[0];
        require(Runtime.version().feature() == 17, "Expected Java 17");
        origin("consumer", FirstStart.class.getName());
        var resources = Collections.list(Launcher.class.getClassLoader().getResources("application.yml"));
        require(resources.size() == 1 && Path.of(resources.get(0).toURI()).toRealPath()
                .equals(expected("consumer").resolve("application.yml")), "Unexpected application.yml origin");

        origin("hazelcast-toolkit-spring-boot" + boot,
                TOOLKIT + "springboot" + boot + ".config.HazelcastToolkit"
                        + (boot.equals("2") ? "WithoutJCache" : "") + "AutoConfiguration");
        origin("hazelcast-toolkit-core", TOOLKIT + "annotation.HzCompact");
        origin("hazelcast-toolkit-runtime", TOOLKIT + "hazelcast.HazelcastMemberFactory");
        origin("hazelcast-toolkit-scan-api", TOOLKIT + "scan.api.ClassScanner");
        origin("hazelcast-toolkit-scan-reflections", TOOLKIT + "scan.reflections.ReflectionsClassScanner");
        origin("hazelcast-toolkit-metrics-spring", TOOLKIT + "metrics.spring.NearCacheRegistry");
        origin("hazelcast-toolkit-spring-common", TOOLKIT + "spring.config.MemberMapConfiguration");
        origin("spring-boot", SpringBootVersion.class.getName());
        origin("spring-boot-autoconfigure", "org.springframework.boot.autoconfigure.EnableAutoConfiguration");
        origin("hazelcast", BuildInfoProvider.class.getName());
        origin("hazelcast", "com.hazelcast.core.HazelcastInstance");
        require(args[1].equals(SpringBootVersion.getVersion()), "Unexpected Spring Boot version");
        require("5.7.0".equals(BuildInfoProvider.getBuildInfo().getVersion()), "Unexpected Hazelcast version");
        if (boot.equals("3")) {
            origin("cache-api", "javax.cache.CacheManager");
        }
        origin("slf4j-api", LoggerFactory.class.getName());
        var logger = LoggerFactory.getILoggerFactory().getClass();
        require(logger.getName().equals("ch.qos.logback.classic.LoggerContext"), "Unexpected logging provider");
        origin("logback-classic", logger.getName());
        origin("logback-core", "ch.qos.logback.core.Context");

        FirstStart.main(new String[0]);
        System.out.println("FIRST_START_ORIGINS_OK " + boot + " " + args[2]);
    }

    private static Path expected(String artifact) throws Exception {
        return Path.of(System.getProperty("origin." + artifact)).toRealPath();
    }

    private static void origin(String artifact, String name) throws Exception {
        var loader = Launcher.class.getClassLoader();
        var type = Class.forName(name, false, loader);
        var source = type.getProtectionDomain().getCodeSource();
        require(source != null && Path.of(source.getLocation().toURI()).toRealPath().equals(expected(artifact)),
                "Unexpected code source for " + name);
        require(Collections.list(loader.getResources(name.replace('.', '/') + ".class")).size() == 1,
                "Duplicate or missing class resource for " + name);
    }

    private static void require(boolean passed, String message) {
        if (!passed) {
            throw new IllegalStateException(message);
        }
    }
}
