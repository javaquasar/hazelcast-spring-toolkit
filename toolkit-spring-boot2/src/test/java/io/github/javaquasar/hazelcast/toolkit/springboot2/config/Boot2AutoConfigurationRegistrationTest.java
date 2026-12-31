package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class Boot2AutoConfigurationRegistrationTest {

    @Test
    void publicFactoriesRetainDeclaredBindingPrefixes() throws NoSuchMethodException {
        Class<?> original = HazelcastToolkitAutoConfiguration.class;
        assertThat(original.getDeclaredMethod("hazelcastClientProperties")
                .getAnnotation(ConfigurationProperties.class).prefix()).isEqualTo("hazelcast.client");
        assertThat(original.getDeclaredMethod("hzToolkitProperties")
                .getAnnotation(ConfigurationProperties.class).prefix()).isEqualTo("hazelcast.toolkit");
    }

    @Test
    void springFactoriesRegistersAllBoot2AutoConfigurations() throws IOException {
        Properties properties = new Properties();
        try (InputStream stream = getClass().getClassLoader()
                .getResourceAsStream("META-INF/spring.factories")) {
            assertThat(stream).as("META-INF/spring.factories").isNotNull();
            properties.load(stream);
        }

        String value = properties.getProperty("org.springframework.boot.autoconfigure.EnableAutoConfiguration");
        assertThat(value).isNotBlank();

        Set<String> registeredConfigurations = new LinkedHashSet<>(Arrays.asList(value.split("\\s*,\\s*")));
        assertThat(registeredConfigurations).containsExactly(
                HazelcastToolkitAutoConfiguration.class.getName(),
                HazelcastToolkitWithoutJCacheAutoConfiguration.class.getName(),
                HazelcastJCacheAutoConfiguration.class.getName(),
                HazelcastDiagnosticsAutoConfiguration.class.getName(),
                HazelcastNativeSpringCacheAutoConfiguration.class.getName(),
                HazelcastHibernateL2AutoConfiguration.class.getName(),
                HazelcastHibernateL2CustomizerAutoConfiguration.class.getName(),
                HazelcastHibernateL2WithoutJCacheAutoConfiguration.class.getName(),
                HazelcastHealthAutoConfiguration.class.getName(),
                HazelcastToolkitEndpointAutoConfiguration.class.getName(),
                HazelcastActuatorAutoConfiguration.class.getName()
        );
    }
}
