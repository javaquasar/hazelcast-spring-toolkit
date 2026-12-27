package logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.read.ListAppender;
import com.hazelcast.config.SerializationConfig;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compact.CompactClientConfigSupport;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import org.slf4j.ILoggerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.helpers.NOPLogger;
import org.slf4j.helpers.NOPLoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.annotation.Configuration;

import java.lang.annotation.Annotation;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.jar.JarFile;

public final class LoggingProbe {
    private static final String BINDER = "org.slf4j.impl.StaticLoggerBinder";
    private static final String SPI = "org.slf4j.spi.SLF4JServiceProvider";
    private static final String PROVIDER = "ch.qos.logback.classic.spi.LogbackServiceProvider";
    private static final ClassLoader LOADER = LoggerFactory.class.getClassLoader();

    public static void main(String[] args) throws Exception {
        require(args.length == 3, "Usage: LoggingProbe <2|3|4> <nonce> <normal|empty|nop>");
        String boot = args[0];
        String nonce = args[1];
        String mode = args[2];
        boolean nop = mode.equals("nop");
        boolean empty = mode.equals("empty");
        require(Set.of("2", "3", "4").contains(boot) && (!nop || boot.equals("2")), "Invalid Boot line");
        require(nonce.matches("\\S+"), "Nonce must be a nonempty token");
        require(nop || empty || mode.equals("normal"), "Invalid probe mode: " + mode);

        Path api = origin("slf4j-api", LoggerFactory.class, Logger.class, ILoggerFactory.class);
        Path classic = origin("logback-classic", LoggerContext.class);
        Path core = origin("logback-core", Appender.class);
        origin("hazelcast-toolkit-runtime", CompactClientConfigSupport.class);
        origin("spring-boot", SpringApplication.class, SpringBootVersion.class);
        require(SpringBootVersion.getVersion().startsWith(boot + "."), "Wrong Spring Boot version");
        String apiVersion = version(api);
        String logbackVersion = version(classic);
        require(logbackVersion.equals(version(core)), "Logback Classic and Core versions differ");
        require(System.getProperty("slf4j.provider") == null, "Explicit SLF4J provider override");

        SpringApplication app = new SpringApplication(ProbeConfiguration.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        String factoryName;
        long count;
        try (var context = app.run("--spring.main.banner-mode=off")) {
            ILoggerFactory factory = LoggerFactory.getILoggerFactory();
            factoryName = factory.getClass().getName();
            require(nop || factory.getClass() != NOPLoggerFactory.class,
                    "Expected Logback event delivery but SLF4J selected NOPLoggerFactory");

            var binders = resources(classResource(BINDER));
            var descriptors = resources("META-INF/services/" + SPI);
            if (boot.equals("2")) {
                require(logbackVersion.startsWith("1.2."), "Boot 2 probe requires Logback 1.2");
                uniqueResource(classic, classResource(BINDER), binders);
                require(descriptors.isEmpty(), "Unexpected SLF4J provider descriptors: " + descriptors);
                require(apiVersion.startsWith(nop ? "2." : "1.7."), "Unexpected SLF4J API: " + apiVersion);
                if (nop) {
                    verifyOrigin(api, Class.forName(SPI, false, LOADER), NOPLoggerFactory.class, NOPLogger.class);
                    require(providerTypes().isEmpty(), "Unexpected SLF4J service provider");
                } else {
                    Class<?> binder = Class.forName(BINDER, false, LOADER);
                    verifyOrigin(classic, binder);
                    Object singleton = binder.getMethod("getSingleton").invoke(null);
                    require(binder.getMethod("getLoggerFactory").invoke(singleton) == factory,
                            "SLF4J is not using the Logback binder");
                }
            } else {
                require(apiVersion.startsWith("2."), "Expected SLF4J 2, got " + apiVersion);
                require(binders.isEmpty(), "Unexpected legacy SLF4J binders: " + binders);
                uniqueResource(classic, "META-INF/services/" + SPI, descriptors);
                verifyOrigin(api, Class.forName(SPI, false, LOADER));
                var providers = providerTypes();
                require(providers.size() == 1 && providers.get(0).getName().equals(PROVIDER),
                        "Expected one Logback provider, got " + providers);
                verifyOrigin(classic, providers.get(0));
            }

            String root = "logging.probe." + nonce;
            Logger applicationLogger = LoggerFactory.getLogger(LoggingProbe.class);
            if (nop) {
                require(factory.getClass() == NOPLoggerFactory.class && applicationLogger == NOPLogger.NOP_LOGGER
                                && LoggerFactory.getLogger(CompactClientConfigSupport.class) == NOPLogger.NOP_LOGGER,
                        "Expected SLF4J 2 NOP fallback ignoring the Logback 1.2 binder");
                applicationLogger.info("APP_MARKER_" + nonce);
                registerCompactType(root, false);
                count = 0;
            } else {
                require(factory.getClass() == LoggerContext.class, "Wrong SLF4J factory: " + factoryName);
                require(applicationLogger.isInfoEnabled(), "Application INFO logging is disabled");
                applicationLogger.info("APP_MARKER_" + nonce);
                count = captureToolkitEvents((LoggerContext) factory, root, empty);
            }
        }
        System.out.printf("LOGGING_OK %s %s %s %d%n", nonce, mode, factoryName, count);
    }

    private static long captureToolkitEvents(LoggerContext context, String root, boolean empty) {
        String name = CompactClientConfigSupport.class.getName();
        var logger = context.getLogger(name);
        var appender = new ListAppender<ILoggingEvent>();
        appender.setContext(context);
        appender.start();
        try {
            logger.addAppender(appender);
            registerCompactType(root, empty);
            long count = appender.list.stream().filter(event -> name.equals(event.getLoggerName())
                    && Level.INFO.equals(event.getLevel()) && event.getArgumentArray() != null
                    && Arrays.stream(event.getArgumentArray()).anyMatch(Set.of(root)::equals)).count();
            require(empty ? appender.list.isEmpty() : count == 1,
                    "Expected " + (empty ? 0 : 1) + " toolkit INFO events for " + root
                            + ", got " + count + " matching and " + appender.list.size() + " captured");
            return count;
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private static void registerCompactType(String root, boolean empty) {
        ClassScanner scanner = new ClassScanner() {
            @Override
            public Set<Class<?>> findAnnotated(String basePackage, Class<? extends Annotation> annotation) {
                require(root.equals(basePackage) && annotation == HzCompact.class, "Unexpected Compact scan");
                return empty ? Set.of() : Set.of(Fixture.class);
            }

            @Override
            public <T> Set<Class<? extends T>> findSubTypes(String basePackage, Class<T> superType) {
                throw new AssertionError("Unexpected subtype scan");
            }
        };
        var config = new SerializationConfig();
        var original = config.getCompactSerializationConfig();
        new CompactClientConfigSupport(scanner).registerCompactTypes(config, root);
        require((config.getCompactSerializationConfig() == original) == empty,
                "Unexpected result of Compact registration");
    }

    private static List<Class<?>> providerTypes() throws Exception {
        return ServiceLoader.load(Class.forName(SPI, false, LOADER), LOADER).stream()
                .<Class<?>>map(ServiceLoader.Provider::type).toList();
    }

    private static Path origin(String artifact, Class<?>... types) throws Exception {
        String property = "origin." + artifact;
        String value = System.getProperty(property);
        require(value != null && Path.of(value).isAbsolute(), "Expected absolute JAR path in " + property);
        Path expected = Path.of(value).toRealPath();
        verifyOrigin(expected, types);
        return expected;
    }

    private static void verifyOrigin(Path expected, Class<?>... types) throws Exception {
        for (Class<?> type : types) {
            var source = type.getProtectionDomain().getCodeSource();
            require(source != null && Path.of(source.getLocation().toURI()).toRealPath().equals(expected),
                    "Wrong origin for " + type.getName() + ": " + source);
            String resource = classResource(type.getName());
            uniqueResource(expected, resource, resources(resource));
        }
    }

    private static String classResource(String name) {
        return name.replace('.', '/') + ".class";
    }

    private static List<URL> resources(String name) throws Exception {
        return Collections.list(LOADER.getResources(name));
    }

    private static void uniqueResource(Path expected, String name, List<URL> urls) throws Exception {
        require(urls.size() == 1 && urls.get(0).openConnection() instanceof JarURLConnection jar
                        && Path.of(jar.getJarFileURL().toURI()).toRealPath().equals(expected),
                "Expected one " + name + " from " + expected + ", got " + urls);
    }

    private static String version(Path path) throws Exception {
        try (var jar = new JarFile(path.toFile())) {
            String version = jar.getManifest().getMainAttributes().getValue("Bundle-Version");
            require(version != null && !version.isBlank(), "Missing Bundle-Version in " + path);
            return version;
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ProbeConfiguration {}

    @HzCompact
    static class Fixture {}
}
