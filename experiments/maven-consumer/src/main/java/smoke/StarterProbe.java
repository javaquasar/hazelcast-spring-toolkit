package smoke;

import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.GenericApplicationContext;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
    private static final String CACHE_MODE = "hazelcast.toolkit.spring-cache.mode";
    private static final String DIAGNOSTICS_ENABLED = "hazelcast.toolkit.metrics.diagnostic-endpoint.enabled";
    private static final String NATIVE_MANAGER = "com.hazelcast.spring.cache.HazelcastCacheManager";
    private static final String NATIVE_BEAN = "hazelcastSpringCacheManager";
    private static final String MISSING_SPRING_BEAN = "hazelcastSpringCacheNativeModeMissingDependencyFailure";
    private static final String MISSING_SPRING_MESSAGE = CACHE_MODE + "=native requires com.hazelcast:hazelcast-spring "
            + "on the application classpath because it uses " + NATIVE_MANAGER + ".";

    private StarterProbe() {
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 3 && args[0].matches("[234]") && args[1].matches("[^\\s\\p{Cntrl}]+")
                        && args[2].matches("normal|disabled|no-core-(default|false|true)"
                                + "|l2-(off|default|false|true|with-core|excluded|backoff)"
                                + "|nocache-(default|native|core-default|core-native|backoff|excluded|annotation-excluded"
                                + "|diagnostics|live|missing-spring)"),
                "Usage: smoke.StarterProbe <2|3|4> <nonce> <mode>");
        String boot = args[0];
        String nonce = args[1];
        String mode = args[2];
        boolean disabled = mode.equals("disabled");
        boolean l2Probe = mode.startsWith("l2-");
        boolean l2Enabled = l2Probe && !mode.equals("l2-off");
        boolean l2Excluded = mode.equals("l2-excluded");
        boolean noCache = mode.startsWith("nocache-");
        boolean nativeCache = switch (mode) {
            case "nocache-native", "nocache-core-native", "nocache-backoff", "nocache-live", "nocache-missing-spring" -> true;
            default -> false;
        };
        boolean annotationExcluded = mode.equals("nocache-annotation-excluded");
        boolean cacheExcluded = annotationExcluded || mode.equals("nocache-excluded");
        boolean diagnostics = mode.equals("nocache-diagnostics");
        boolean missingSpring = mode.equals("nocache-missing-spring");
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
        if (noCache) {
            requireAbsent("javax.cache.Cache");
            requireAbsent("javax.cache.CacheManager");
            if (mode.startsWith("nocache-core-")) {
                verifyOrigin("micrometer-core", loadClass(REGISTRY), loadClass(BINDER));
            } else {
                requireAbsent(REGISTRY);
                requireAbsent(BINDER);
            }
            requireProperty(CACHE_MODE, nativeCache ? "native" : null, mode);
            requireProperty(DIAGNOSTICS_ENABLED, diagnostics ? "true" : null, mode);
            requireProperty(METRICS_ENABLED, null, mode);
            requireProperty(L2_ENABLED, null, mode);
            if (missingSpring) {
                requireAbsent(NATIVE_MANAGER);
            } else {
                verifyOrigin("hazelcast-spring", loadClass(NATIVE_MANAGER));
            }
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

        SpringApplication app = new SpringApplication(annotationExcluded ? ExcludedApplication.class : Application.class);
        Object supplied = mode.equals("l2-backoff") ? supplyCustomizer(app, customizer) : null;
        CacheManager applicationManager = mode.equals("nocache-backoff") ? new ConcurrentMapCacheManager() : null;
        if (applicationManager != null) {
            app.addInitializers(context -> ((GenericApplicationContext) context)
                    .registerBean("applicationCacheManager", CacheManager.class, () -> applicationManager));
        }
        app.setWebApplicationType(WebApplicationType.NONE);
        app.setBannerMode(Banner.Mode.OFF);
        app.setLogStartupInfo(false);

        var options = new ArrayList<String>();
        if (cacheExcluded && !annotationExcluded) {
            options.add("--spring.autoconfigure.exclude=" + toolkitConfig);
        } else if (!noCache) {
            // The original probes use a proxy, not the live instance JCache requires.
            String exclusions = configPackage + "HazelcastJCacheAutoConfiguration";
            if (disabled) {
                exclusions += "," + toolkitConfig;
            }
            if (l2Excluded) {
                exclusions += "," + configPackage + "HazelcastHibernateL2AutoConfiguration";
            }
            options.add("--spring.autoconfigure.exclude=" + exclusions);
        }
        String clusterName = "maven-starter-" + nonce;
        options.add("--hazelcast.toolkit.cluster-name=" + clusterName);
        options.add("--logging.level.root=" + (l2Probe || noCache ? "ERROR" : "OFF"));
        boolean live = mode.equals("nocache-live");
        HazelcastInstance instance = live ? startMember(clusterName) : Application.SUPPLIED_INSTANCE;
        try {
            app.addInitializers(context -> context.getBeanFactory().registerSingleton("probeHazelcastInstance", instance));
            try (var context = app.run(options.toArray(String[]::new))) {
                require(!missingSpring, "Native mode started without hazelcast-spring");
                require(context.getBean(HazelcastInstance.class) == instance, "Expected the supplied HazelcastInstance");
                if (disabled || cacheExcluded) {
                    require(context.getBeanNamesForType(HazelcastClientFactory.class).length == 0,
                            "Toolkit factory was present despite auto-configuration exclusion");
                    if (cacheExcluded) {
                        require(context.getBeanNamesForType(HzToolkitProperties.class).length == 0,
                                "Toolkit properties were present despite auto-configuration exclusion");
                    }
                } else {
                    Class<?> owner = noCache && !boot.equals("4")
                            ? loadClass(configPackage + "HazelcastToolkitWithoutJCacheAutoConfiguration")
                            : configuration;
                    verifyOrigin(starter, owner);
                    HazelcastClientFactory factory = toolkitBean(context, HazelcastClientFactory.class, owner);
                    HzToolkitProperties properties = toolkitBean(context, HzToolkitProperties.class, owner);
                    verifyOrigin(RUNTIME, factory.getClass(), properties.getClass());
                    require(clusterName.equals(properties.getClusterName()), "Toolkit cluster-name property was not bound");
                    if (noCore || l2Probe || noCache) {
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
                    if (noCache) {
                        var expectedMode = nativeCache ? HzToolkitProperties.SpringCache.Mode.NATIVE
                                : HzToolkitProperties.SpringCache.Mode.JCACHE;
                        require(properties.getSpringCache().getMode() == expectedMode, "Wrong bound Spring Cache mode");
                        require(!properties.getHibernate().getL2().isEnabled(), "Unexpected enabled Hibernate L2");
                        require(properties.getMetrics().getDiagnosticEndpoint().isEnabled() == diagnostics,
                                "Wrong bound diagnostics setting");
                    }
                }
                if (noCache) {
                    verifyNoCache(context, starter, configPackage, mode.equals("nocache-excluded") ? toolkitConfig : null,
                            nativeCache, applicationManager, instance, live, nonce);
                }
            } catch (BeanCreationException failure) {
                Throwable cause = failure.getMostSpecificCause();
                if (!missingSpring || !MISSING_SPRING_BEAN.equals(failure.getBeanName())
                        || cause.getClass() != IllegalStateException.class
                        || !MISSING_SPRING_MESSAGE.equals(cause.getMessage())) {
                    throw failure;
                }
            }
            if (live) {
                require(instance.getLifecycleService().isRunning(), "Spring shut down the supplied member");
            }
        } finally {
            if (live) {
                instance.shutdown();
                require(!instance.getLifecycleService().isRunning(), "Supplied member did not shut down");
            }
        }
        if (disabled) {
            System.err.println("MISSING_TOOLKIT_BEAN " + boot + " " + nonce);
            System.exit(1);
        } else {
            System.out.println("STARTER_OK " + boot + " " + nonce + (noCore || l2Probe || noCache ? " " + mode : ""));
        }
    }

    private static void requireProperty(String name, String expected, String mode) {
        require(Objects.equals(expected, System.getProperty(name)), "Wrong system property " + name + " for " + mode);
    }

    private static void verifyNoCache(ConfigurableApplicationContext context, String starter, String configPackage,
                                      String exclusion, boolean nativeCache, CacheManager applicationManager,
                                      HazelcastInstance instance, boolean live, String nonce) throws Exception {
        require(Objects.equals(exclusion, context.getEnvironment().getProperty("spring.autoconfigure.exclude")),
                "Unexpected auto-configuration exclusions");
        for (String bean : new String[]{"jCacheManager", "springCacheManager", "hzToolkitMetricsController",
                "hazelcastNearCacheMetricsBinder"}) {
            require(!context.containsBean(bean), "Unexpected toolkit bean " + bean);
        }
        if (applicationManager != null || !nativeCache) {
            require(!context.containsBean(NATIVE_BEAN), "Unexpected toolkit native cache manager");
            if (applicationManager != null) {
                require(context.getBean(CacheManager.class) == applicationManager, "Application cache manager replaced");
            }
            return;
        }
        Class<?> nativeType = loadClass(NATIVE_MANAGER);
        Class<?> owner = loadClass(configPackage
                + "HazelcastNativeSpringCacheAutoConfiguration$NativeSpringCacheConfiguration");
        verifyOrigin(starter, owner);
        CacheManager manager = toolkitBean(context, CacheManager.class, owner);
        require(manager == context.getBean(NATIVE_BEAN) && manager.getClass() == nativeType,
                "Expected the named native Hazelcast Spring Cache manager");
        require(nativeType.getMethod("getHazelcastInstance").invoke(manager) == instance,
                "Native Spring Cache manager did not use the supplied instance");
        if (live) {
            var cluster = instance.getCluster();
            require(cluster.getMembers().size() == 1
                            && cluster.getLocalMember().getAddress().getInetAddress().isLoopbackAddress(),
                    "Expected an isolated loopback member");
            String mapName = "native-" + nonce;
            String key = "key-" + nonce;
            String value = "value-" + nonce;
            var cache = manager.getCache(mapName);
            require(cache != null, "Native Spring Cache manager did not create cache " + mapName);
            var map = instance.<String, String>getMap(mapName);
            require(cache.get(key) == null && !map.containsKey(key), "Probe key already present");
            cache.put(key, value);
            require(value.equals(cache.get(key, String.class)) && value.equals(map.get(key)),
                    "Native Spring Cache write was not visible through the supplied member's map");
            cache.evict(key);
            require(cache.get(key) == null && !map.containsKey(key), "Native Spring Cache eviction did not reach the map");
        }
    }

    private static HazelcastInstance startMember(String clusterName) {
        var config = new Config().setClusterName(clusterName);
        config.setProperty("hazelcast.shutdownhook.enabled", "false");
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        config.setProperty("hazelcast.operation.thread.count", "3");
        config.setProperty("hazelcast.operation.generic.thread.count", "2");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        return Hazelcast.newHazelcastInstance(config);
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
        throw new IllegalStateException("Unexpected class on probe classpath: " + name);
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
    }
}
