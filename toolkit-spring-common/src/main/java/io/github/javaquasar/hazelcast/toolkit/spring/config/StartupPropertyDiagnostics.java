package io.github.javaquasar.hazelcast.toolkit.spring.config;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.InstantiationAwareBeanPostProcessor;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.CompositePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SimpleCommandLinePropertySource;

import java.util.logging.Level;
import java.util.logging.Logger;

final class StartupPropertyDiagnostics {
    private static final Logger LOG = Logger.getLogger(StartupPropertyDiagnostics.class.getName());
    private static final String CLIENT_BEAN = "hazelcastInstance";
    private static final String MEMBER_BEAN = "hazelcastMemberInstance";
    private static final String SHARED_SEEDS = "hazelcast.toolkit.network.seed-members";

    private StartupPropertyDiagnostics() {
    }

    static void install(ConfigurableListableBeanFactory beans, Class<?> owner, Environment environment) {
        if (!(environment instanceof ConfigurableEnvironment configurable) || !LOG.isLoggable(Level.WARNING)) {
            return;
        }
        boolean client = isManaged(beans, owner, CLIENT_BEAN);
        boolean member = isManaged(beans, owner, MEMBER_BEAN);
        if (!client && !member) {
            return;
        }
        // Defer lookups until the selected instance is actually created, including at AOT runtime.
        beans.addBeanPostProcessor(new InstantiationAwareBeanPostProcessor() {
            @Override
            public Object postProcessBeforeInstantiation(Class<?> beanClass, String beanName) {
                if (client && CLIENT_BEAN.equals(beanName)) {
                    warn(configurable, true);
                } else if (member && MEMBER_BEAN.equals(beanName)) {
                    warn(configurable, false);
                }
                return null;
            }
        });
    }

    private static boolean isManaged(ConfigurableListableBeanFactory beans, Class<?> owner, String name) {
        if (!beans.containsBeanDefinition(name)) {
            return false;
        }
        var definition = beans.getBeanDefinition(name);
        String factory = definition.getFactoryBeanName();
        String method = definition.getFactoryMethodName();
        // Generated Boot 4 definitions keep the factory bean name but use an instance supplier.
        if (factory == null || (method != null && !name.equals(method))) {
            return false;
        }
        Class<?> factoryType = beans.getType(factory, false);
        return factoryType != null && owner.isAssignableFrom(factoryType);
    }

    private static void warn(ConfigurableEnvironment environment, boolean client) {
        warnIfPresent(environment, "hazelcast.toolkit.instance-mode", false,
                "hazelcast.toolkit.instance.mode (client, member or none)");
        warnIfPresent(environment, "hazelcast.toolkit.network.cluster-members", true, SHARED_SEEDS + " (shared)");
        if (client) {
            warnIfPresent(environment, "hazelcast.client.network.seed-members", true,
                    "hazelcast.client.network.cluster-members (client only) or " + SHARED_SEEDS + " (shared)");
        }
    }

    private static void warnIfPresent(ConfigurableEnvironment environment, String name, boolean indexed, String correction) {
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (contains(source, name) || (indexed && contains(source, name + "[0]"))) {
                LOG.warning("Ignored " + name + "; use " + correction + ".");
                return;
            }
        }
    }

    private static boolean contains(PropertySource<?> source, String name) {
        try {
            if (ConfigurationPropertySources.isAttachedConfigurationPropertySource(source)) {
                return false;
            }
            if (source instanceof CompositePropertySource composite) {
                return composite.getPropertySources().stream().anyMatch(nested -> contains(nested, name));
            }
            // Includes YAML and system environment, using exact keys rather than resolving values or aliases.
            if (source instanceof MapPropertySource map) {
                return map.getSource().containsKey(name);
            }
            // Only Spring's own command-line implementation guarantees presence without reading a value.
            return source.getClass() == SimpleCommandLinePropertySource.class && source.containsProperty(name);
        } catch (RuntimeException ignored) {
            // A custom backing map can fail even on containsKey. Diagnostics must never report that exception.
            return false;
        }
    }
}
