package io.github.javaquasar.hazelcast.toolkit.spring.actuator;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.cluster.Member;
import com.hazelcast.config.CompactSerializationConfig;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.util.ClassUtils;

import java.lang.reflect.InvocationTargetException;
import java.util.EnumSet;
import java.util.Map;

/** Fixed-size, read-only view. Never serialize health details or configuration directly. */
public final class HazelcastToolkitDiagnostics implements AutoCloseable {
    private final HazelcastHealthSnapshot.Monitor monitor;
    private final SingletonBeanRegistry singletons;
    private final boolean requireDataMember;
    private final Configuration configuration;

    public HazelcastToolkitDiagnostics(HazelcastInstance instance, ListableBeanFactory beans,
                                       HzToolkitProperties properties) {
        Object registry = beans instanceof ConfigurableApplicationContext context ? context.getBeanFactory() : beans;
        singletons = registry instanceof SingletonBeanRegistry existing ? existing : null;
        requireDataMember = properties.getHealth().isRequireDataMember();
        configuration = Configuration.inspect(instance);
        monitor = new HazelcastHealthSnapshot.Monitor(instance);
    }

    public Map<String, Object> read() {
        var health = monitor.summary(requireDataMember);
        var details = health.details();
        var providers = EnumSet.noneOf(Provider.class);
        var listeners = Map.of("map", 0, "topic", 0, "reliableTopic", 0);
        if (singletons != null) {
            for (String name : singletons.getSingletonNames()) {
                if (!singletons.containsSingleton(name)) {
                    continue;
                }
                Object bean = singletons.getSingleton(name);
                if (bean instanceof HzListenersAutoRegistrar registrar) {
                    listeners = registrar.registrationCounts();
                } else if (bean instanceof org.springframework.cache.CacheManager) {
                    providers.add(springProvider(bean));
                } else if (JCACHE != null && JCACHE.isInstance(bean)) {
                    providers.add(Provider.JCACHE);
                }
            }
        }
        return Map.of("status", health.up() ? "UP" : "DOWN",
                "mode", details.get("mode"),
                "memberCount", details.get("memberCount"),
                "dataMemberCount", details.get("dataMemberCount"),
                "liteMemberCount", details.get("liteMemberCount"),
                "routing", configuration.routing(),
                "cacheProviders", providers.stream().map(Enum::name).toList(),
                "listeners", listeners,
                "compact", Map.of("registrations", configuration.compactCount()));
    }

    private enum Provider { JCACHE, HAZELCAST_NATIVE, SPRING_OTHER }

    private static final Class<?> JCACHE = optionalType("javax.cache.CacheManager");
    private static final Class<?> SPRING_JCACHE = optionalType("org.springframework.cache.jcache.JCacheCacheManager");
    private static final Class<?> NATIVE = optionalType("com.hazelcast.spring.cache.HazelcastCacheManager");

    private static Class<?> optionalType(String name) {
        try {
            return ClassUtils.forName(name, HazelcastToolkitDiagnostics.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError unavailable) {
            return null;
        }
    }

    private static Provider springProvider(Object bean) {
        if (NATIVE != null && NATIVE.isInstance(bean)) {
            return Provider.HAZELCAST_NATIVE;
        }
        return SPRING_JCACHE != null && SPRING_JCACHE.isInstance(bean) ? Provider.JCACHE : Provider.SPRING_OTHER;
    }

    // Capture only startup configuration, including user customizations, outside the read operation.
    private record Configuration(String routing, int compactCount) {
        static Configuration inspect(HazelcastInstance instance) {
            try {
                if (instance.getLocalEndpoint() instanceof Member) {
                    return new Configuration("NOT_APPLICABLE",
                            count(instance.getConfig().getSerializationConfig().getCompactSerializationConfig()));
                }
            } catch (RuntimeException ignored) {
                // Disconnected instances may still expose local client configuration.
            }
            try {
                var method = instance.getClass().getMethod("getClientConfig");
                if (method.trySetAccessible() && method.invoke(instance) instanceof ClientConfig client) {
                    // The getter's JVM return type changed in 5.6. Preserve the exact enum name.
                    var routing = client.getNetworkConfig().getClusterRoutingConfig();
                    var mode = (Enum<?>) routing.getClass().getMethod("getRoutingMode").invoke(routing);
                    return new Configuration(mode.name(),
                            count(client.getSerializationConfig().getCompactSerializationConfig()));
                }
            } catch (InvocationTargetException failure) {
                if (failure.getCause() instanceof Error error) {
                    throw error;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // External instances may hide client configuration.
            }
            return new Configuration("UNKNOWN", -1);
        }

        private static int count(CompactSerializationConfig config) {
            // Hazelcast 5.7 does not expose a public count. Never inspect registration keys or values.
            try {
                var field = CompactSerializationConfig.class.getDeclaredField("classToRegistration");
                if (field.trySetAccessible() && field.get(config) instanceof Map<?, ?> entries) {
                    return entries.size();
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Closed modules or another Hazelcast layout.
            }
            return -1;
        }
    }

    @Override
    public void close() {
        monitor.close();
    }
}
