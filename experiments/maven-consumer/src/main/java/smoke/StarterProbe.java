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
import org.springframework.context.support.GenericApplicationContext;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

public final class StarterProbe {
    private static final String RUNTIME = "hazelcast-toolkit-runtime";
    private static final String METRICS_ENABLED = "hazelcast.toolkit.metrics.enabled";
    private static final String L2_ENABLED = "hazelcast.toolkit.hibernate.l2.enabled";
    private static final String L2_CUSTOMIZER = "hazelcastHibernateL2PropertiesCustomizer";
    private static final String L2_CACHE_PROPERTY = "hibernate.cache.use_second_level_cache";
    private static final String REGISTRY = "io.micrometer.core.instrument.MeterRegistry";
    private static final String BINDER = "io.micrometer.core.instrument.binder.MeterBinder";

    private StarterProbe() {
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 3 && args[0].matches("[234]") && args[1].matches("[^\\s\\p{Cntrl}]+")
                        && args[2].matches("normal|disabled|no-core-(default|false|true)"
                                + "|l2-(off|default|false|true|with-core|excluded|backoff)"),
                "Usage: smoke.StarterProbe <2|3|4> <nonce> <mode>");
        String boot = args[0];
        String nonce = args[1];
        String mode = args[2];
        boolean disabled = mode.equals("disabled");
        boolean l2Probe = mode.startsWith("l2-");
        boolean l2Enabled = l2Probe && !mode.equals("l2-off");
        boolean l2Excluded = mode.equals("l2-excluded");
        boolean noCore = mode.startsWith("no-core-") || (l2Probe && !mode.equals("l2-with-core"));
        String expectedMetrics = switch (mode) {
            case "no-core-false", "l2-false", "l2-with-core" -> "false";
            case "no-core-true", "l2-true" -> "true";
            default -> null;
        };
        if (l2Probe || noCore) {
            require(Objects.equals(expectedMetrics, System.getProperty(METRICS_ENABLED)),
                    "Wrong system property " + METRICS_ENABLED + " for " + mode);
        }
        if (l2Probe) {
            require(Boolean.toString(l2Enabled).equals(System.getProperty(L2_ENABLED)),
                    "Wrong system property " + L2_ENABLED + " for " + mode);
        }
        if (noCore) {
            requireAbsent(REGISTRY);
            requireAbsent(BINDER);
        } else if (l2Probe) {
            verifyOrigin("micrometer-core", loadClass(REGISTRY), loadClass(BINDER));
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
        Class<?> customizer = l2Probe ? l2CustomizerType(boot) : null;

        SpringApplication app = new SpringApplication(Application.class);
        Object supplied = mode.equals("l2-backoff") ? supplyCustomizer(app, customizer) : null;
        app.setWebApplicationType(WebApplicationType.NONE);
        app.setBannerMode(Banner.Mode.OFF);
        app.setLogStartupInfo(false);

        // JCache requires a live instance and, in disabled mode, properties from the excluded configuration.
        String exclusions = configPackage + "HazelcastJCacheAutoConfiguration";
        if (disabled) {
            exclusions += "," + toolkitConfig;
        }
        if (l2Excluded) {
            exclusions += "," + configPackage + "HazelcastHibernateL2AutoConfiguration";
        }
        String clusterName = "maven-starter-" + nonce;
        try (var context = app.run("--spring.autoconfigure.exclude=" + exclusions,
                "--hazelcast.toolkit.cluster-name=" + clusterName,
                "--logging.level.root=" + (l2Probe ? "ERROR" : "OFF"))) {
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
                if (noCore || l2Probe) {
                    require(properties.getInstance().getMode() == HzToolkitProperties.Instance.Mode.CLIENT,
                            "Expected toolkit client mode");
                    require(Objects.equals(expectedMetrics, context.getEnvironment().getProperty(METRICS_ENABLED))
                                    && properties.getMetrics().isEnabled() == Boolean.parseBoolean(expectedMetrics),
                            "Wrong effective property " + METRICS_ENABLED + " for " + mode);
                    require(!context.containsBean("hazelcastNearCacheMetricsBinder"),
                            "Unexpected hazelcastNearCacheMetricsBinder for " + mode);
                }
                if (l2Probe) {
                    var l2 = properties.getHibernate().getL2();
                    require(Boolean.toString(l2Enabled).equals(context.getEnvironment().getProperty(L2_ENABLED))
                                    && l2.isEnabled() == l2Enabled && !l2.isExtendedConfig(),
                            "Wrong effective L2 settings for " + mode);
                    verifyL2(context, starter, customizer, l2Enabled && !l2Excluded, supplied);
                }
            }
        }
        if (disabled) {
            System.err.println("MISSING_TOOLKIT_BEAN " + boot + " " + nonce);
            System.exit(1);
        } else {
            System.out.println("STARTER_OK " + boot + " " + nonce + (noCore || l2Probe ? " " + mode : ""));
        }
    }

    private static Class<?> l2CustomizerType(String boot) throws Exception {
        boolean boot4 = boot.equals("4");
        Class<?> type = loadClass((boot4 ? "org.springframework.boot.hibernate.autoconfigure"
                : "org.springframework.boot.autoconfigure.orm.jpa") + ".HibernatePropertiesCustomizer");
        verifyOrigin(boot4 ? "spring-boot-hibernate" : "spring-boot-autoconfigure", type);
        boolean boot2 = boot.equals("2");
        verifyOrigin(boot2 ? "javax.persistence-api" : "jakarta.persistence-api",
                loadClass((boot2 ? "javax" : "jakarta") + ".persistence.EntityManagerFactory"));
        return type;
    }

    private static <T> T supplyCustomizer(SpringApplication app, Class<T> type) {
        T customizer = type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "toString" -> "application-customizer";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                }));
        app.addInitializers(context -> ((GenericApplicationContext) context)
                .registerBean(L2_CUSTOMIZER, type, () -> customizer));
        return customizer;
    }

    private static void verifyL2(ConfigurableApplicationContext context, String starter, Class<?> type,
                                 boolean expected, Object applicationCustomizer) throws Exception {
        require(!context.containsBean("hibernateL2MetricsBinder"), "Unexpected hibernateL2MetricsBinder");
        String[] names = context.getBeanNamesForType(type);
        if (!expected) {
            require(names.length == 0 && !context.containsBean(L2_CUSTOMIZER), "Unexpected Hibernate L2 customizer");
            return;
        }
        require(names.length == 1 && names[0].equals(L2_CUSTOMIZER), "Expected exactly one Hibernate L2 customizer");
        if (applicationCustomizer != null) {
            require(context.getBean(L2_CUSTOMIZER, type) == applicationCustomizer, "Application customizer replaced");
            return;
        }
        var definition = context.getBeanFactory().getBeanDefinition(L2_CUSTOMIZER);
        String owner = definition.getFactoryBeanName();
        String beanClass = definition.getBeanClassName();
        Class<?> factoryType = owner != null ? context.getType(owner) : beanClass != null ? loadClass(beanClass) : null;
        require(factoryType != null && definition.getFactoryMethodName() != null,
                "Missing Hibernate L2 customizer factory");
        verifyOrigin(starter, factoryType);

        Object customizer = context.getBean(L2_CUSTOMIZER, type);
        var customize = type.getMethod("customize", Map.class);
        Map<String, Object> defaults = new HashMap<>();
        customize.invoke(customizer, defaults);
        require(defaults.equals(Map.of(L2_CACHE_PROPERTY, true)), "Unexpected minimal L2 properties: " + defaults);
        Map<String, Object> supplied = new HashMap<>(Map.of(L2_CACHE_PROPERTY, false));
        customize.invoke(customizer, supplied);
        require(supplied.equals(Map.of(L2_CACHE_PROPERTY, false)), "Application L2 setting did not win: " + supplied);
    }

    private static Class<?> loadClass(String name) throws ClassNotFoundException {
        return Class.forName(name, false, StarterProbe.class.getClassLoader());
    }

    private static void requireAbsent(String name) {
        try {
            loadClass(name);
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
            Path actual = jarPath(type);
            require(actual.equals(expected), "Wrong origin for " + type.getName() + " (" + key + "): " + actual);
        }
    }

    private static Path jarPath(Class<?> type) throws Exception {
        var source = type.getProtectionDomain().getCodeSource();
        require(source != null, "Missing code source for " + type.getName());
        Path path = Path.of(source.getLocation().toURI()).toRealPath();
        require(Files.isRegularFile(path), "Expected a JAR code source for " + type.getName() + ": " + path);
        return path;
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
