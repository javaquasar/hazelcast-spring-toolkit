package io.github.javaquasar.hazelcast.toolkit.spring.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.ConfigurationPropertyState;
import org.springframework.boot.context.properties.source.IterableConfigurationPropertySource;
import org.springframework.core.env.Environment;

import java.util.List;
import java.util.Set;

import static io.github.javaquasar.hazelcast.toolkit.hazelcast.internal.MemberMapSettings.PREFIX;

/** Check the winning list source even if a conditional instance bean has backed off. */
public final class MemberMapConfiguration {
    private static final ConfigurationPropertyName ROOT = ConfigurationPropertyName.of(PREFIX);
    private static final Set<ConfigurationPropertyName> FIELDS = Set.of(
            ConfigurationPropertyName.of("name"), ConfigurationPropertyName.of("time-to-live-seconds"),
            ConfigurationPropertyName.of("max-idle-seconds"), ConfigurationPropertyName.of("eviction.size"),
            ConfigurationPropertyName.of("eviction.policy"));

    private MemberMapConfiguration() {
    }

    public static BeanFactoryPostProcessor check(Environment environment, Class<?> toolkitConfiguration,
                                                 boolean flattenedEmptyList) {
        return beans -> {
            StartupPropertyDiagnostics.install(beans, toolkitConfiguration, environment);
            if (!declared(environment, flattenedEmptyList)) return;
            String mode = environment.getProperty("hazelcast.toolkit.instance.mode", "CLIENT");
            if (!"member".equalsIgnoreCase(mode)) {
                throw new IllegalStateException(PREFIX + " requires MEMBER mode, not " + mode);
            }
            if (environment.getProperty("hazelcast.toolkit.member.lite-member", Boolean.class, false)) {
                throw new IllegalStateException(PREFIX + " requires a non-lite data member");
            }
            requireManaged(beans, toolkitConfiguration, "hazelcastMemberInstance", "hazelcastMemberInstance", "HazelcastInstance");
            requireManaged(beans, toolkitConfiguration, "hazelcastMemberFactory", "managedMemberFactory", "HazelcastMemberFactory");
            requireManaged(beans, toolkitConfiguration, "hzToolkitProperties", "hzToolkitProperties", "HzToolkitProperties");
        };
    }

    private static void requireManaged(ConfigurableListableBeanFactory beans, Class<?> owner,
                                       String name, String method, String type) {
        if (beans.containsBeanDefinition(name)) {
            var definition = beans.getBeanDefinition(name);
            String factory = definition.getFactoryBeanName();
            if (method.equals(definition.getFactoryMethodName()) && factory != null
                    && beans.isTypeMatch(factory, owner)) {
                return;
            }
        }
        throw new IllegalStateException(PREFIX + " requires a toolkit-managed " + type);
    }

    // Spring replaces lists as a whole. Checking lower priority sources would
    // reject valid overrides or accidentally combine two different policies.
    private static boolean declared(Environment environment, boolean flattenedEmptyList) {
        for (var source : ConfigurationPropertySources.get(environment)) {
            var root = source.getConfigurationProperty(ROOT);
            var state = source.containsDescendantOf(ROOT);
            if (root != null) {
                Object value = root.getValue();
                // Boot 3 and 4 flatten an empty YAML sequence to the empty string.
                if (state != ConfigurationPropertyState.PRESENT &&
                        (value instanceof List<?> list && list.isEmpty() || flattenedEmptyList && "".equals(value))) {
                    return false;
                }
                throw new IllegalArgumentException(PREFIX + " requires a list of records");
            }
            if (state == ConfigurationPropertyState.ABSENT) continue;
            if (!(source instanceof IterableConfigurationPropertySource iterable)) {
                if (state == ConfigurationPropertyState.PRESENT ||
                        source.getConfigurationProperty(ConfigurationPropertyName.of(PREFIX + "[0].name")) != null) {
                    throw new IllegalArgumentException(PREFIX + " requires an enumerable property source");
                }
                continue;
            }
            boolean found = false;
            for (var key : iterable) {
                if (!ROOT.isAncestorOf(key)) continue;
                found = true;
                int index = ROOT.getNumberOfElements();
                if (!key.isNumericIndex(index) || key.getNumberOfElements() <= index + 1
                        || !FIELDS.contains(key.subName(index + 1))) {
                    throw new IllegalArgumentException(key + " is not a supported " + PREFIX + " field");
                }
                var property = source.getConfigurationProperty(key);
                Object raw = property == null ? null : property.getValue();
                String value = raw instanceof String text ? environment.resolvePlaceholders(text) : String.valueOf(raw);
                String field = key.getLastElement(ConfigurationPropertyName.Form.UNIFORM);
                boolean textField = field.equals("name") || field.equals("policy");
                if (textField ? !(raw instanceof String) : !value.matches("[0-9]+")) {
                    throw new IllegalArgumentException(key + (textField ? " requires a string" : " requires a non-negative integer"));
                }
            }
            if (found) return true;
        }
        return false;
    }
}
