package smoke;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;

public final class StarterProbe {
    private static final String RUNTIME = "hazelcast-toolkit-runtime";
    private static final String METRICS_ENABLED = "hazelcast.toolkit.metrics.enabled";

    private StarterProbe() {
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 3 && args[0].matches("[234]") && args[1].matches("[^\\s\\p{Cntrl}]+")
                        && args[2].matches("normal|disabled|no-core-(default|false|true)"),
                "Usage: smoke.StarterProbe <2|3|4> <nonce> <normal|disabled|no-core-default|no-core-false|no-core-true>");
        String boot = args[0];
        String nonce = args[1];
        String mode = args[2];
        boolean disabled = mode.equals("disabled");
        boolean noCore = mode.startsWith("no-core-");
        String expectedMetrics = switch (mode) {
            case "no-core-false" -> "false";
            case "no-core-true" -> "true";
            default -> null;
        };
        if (noCore) {
            require(java.util.Objects.equals(expectedMetrics, System.getProperty(METRICS_ENABLED)),
                    "Wrong system property " + METRICS_ENABLED + " for " + mode);
            requireAbsent("io.micrometer.core.instrument.MeterRegistry");
            requireAbsent("io.micrometer.core.instrument.binder.MeterBinder");
        }
        String starter = "hazelcast-toolkit-spring-boot" + boot;
        String configPackage = "io.github.javaquasar.hazelcast.toolkit.springboot" + boot + ".config.";
        String toolkitConfig = configPackage + "HazelcastToolkitAutoConfiguration";
        Class<?> configuration = Class.forName(toolkitConfig, false, StarterProbe.class.getClassLoader());

        verifyOrigin(starter, configuration);
        verifyOrigin("hazelcast", HazelcastInstance.class);
        verifyOrigin(RUNTIME, HazelcastClientFactory.class, HzToolkitProperties.class);
        verifyOrigin("spring-boot", SpringApplication.class);
        String bootVersion = SpringBootVersion.getVersion();
        require(bootVersion != null && bootVersion.startsWith(boot + "."), "Unexpected Boot version: " + bootVersion);

        SpringApplication app = new SpringApplication(Application.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        app.setBannerMode(Banner.Mode.OFF);
        app.setLogStartupInfo(false);

        // JCache requires a live instance and, in disabled mode, properties from the excluded configuration.
        String exclusions = configPackage + "HazelcastJCacheAutoConfiguration";
        if (disabled) {
            exclusions += "," + toolkitConfig;
        }
        String clusterName = "maven-starter-" + nonce;
        try (var context = app.run("--spring.autoconfigure.exclude=" + exclusions,
                "--hazelcast.toolkit.cluster-name=" + clusterName, "--logging.level.root=OFF")) {
            require(context.getBean(HazelcastInstance.class) == Application.SUPPLIED_INSTANCE,
                    "Expected the supplied HazelcastInstance");
            String[] factories = context.getBeanNamesForType(HazelcastClientFactory.class);
            if (disabled) {
                require(factories.length == 0, "Toolkit factory was present despite auto-configuration exclusion");
            } else {
                HazelcastClientFactory factory = toolkitBean(context, HazelcastClientFactory.class, configuration);
                HzToolkitProperties properties = toolkitBean(context, HzToolkitProperties.class, configuration);
                verifyOrigin(RUNTIME, factory.getClass(), properties.getClass());
                require(clusterName.equals(properties.getClusterName()), "Toolkit cluster-name property was not bound");
                if (noCore) {
                    require(properties.getInstance().getMode() == HzToolkitProperties.Instance.Mode.CLIENT,
                            "Expected toolkit client mode");
                    require(java.util.Objects.equals(expectedMetrics, context.getEnvironment().getProperty(METRICS_ENABLED))
                                    && properties.getMetrics().isEnabled() == Boolean.parseBoolean(expectedMetrics),
                            "Wrong effective property " + METRICS_ENABLED + " for " + mode);
                    require(!context.containsBean("hazelcastNearCacheMetricsBinder"),
                            "Unexpected hazelcastNearCacheMetricsBinder without Micrometer core");
                }
            }
        }
        if (disabled) {
            System.err.println("MISSING_TOOLKIT_BEAN " + boot + " " + nonce);
            System.exit(1);
        } else {
            System.out.println("STARTER_OK " + boot + " " + nonce + (noCore ? " " + mode : ""));
        }
    }

    private static void requireAbsent(String name) {
        try {
            Class.forName(name, false, StarterProbe.class.getClassLoader());
        } catch (ClassNotFoundException expected) {
            return;
        }
        throw new IllegalStateException("Unexpected class without Micrometer core: " + name);
    }

    private static <T> T toolkitBean(ConfigurableApplicationContext context, Class<T> type, Class<?> configuration) {
        String[] names = context.getBeanNamesForType(type);
        require(names.length == 1, "Expected one toolkit bean of type " + type.getName());
        String owner = context.getBeanFactory().getBeanDefinition(names[0]).getFactoryBeanName();
        require(owner != null && context.getBean(owner).getClass() == configuration,
                "Bean was not created by toolkit auto-configuration: " + type.getName());
        return context.getBean(names[0], type);
    }

    private static void verifyOrigin(String artifact, Class<?>... types) throws Exception {
        String key = "origin." + artifact;
        String value = System.getProperty(key);
        require(value != null && Path.of(value).isAbsolute(), "Expected absolute JAR path in " + key);
        Path expected = Path.of(value).toRealPath();
        require(Files.isRegularFile(expected), "Expected a JAR file in " + key);
        for (Class<?> type : types) {
            var source = type.getProtectionDomain().getCodeSource();
            require(source != null && Path.of(source.getLocation().toURI()).toRealPath().equals(expected),
                    "Wrong origin for " + type.getName() + " (" + key + "): " + source);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Application {
        // Satisfy the instance dependency without creating any Hazelcast resources.
        private static final HazelcastInstance SUPPLIED_INSTANCE = (HazelcastInstance) Proxy.newProxyInstance(
                HazelcastInstance.class.getClassLoader(), new Class<?>[]{HazelcastInstance.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "toString", "getName" -> "starter-probe-instance";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        @Bean(destroyMethod = "")
        HazelcastInstance probeHazelcastInstance() {
            return SUPPLIED_INSTANCE;
        }
    }
}
