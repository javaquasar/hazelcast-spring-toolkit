package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class Boot3AutoConfigurationRegistrationTest {

    @Test
    void publicFactoriesRetainDeclaredBindingPrefixes() throws NoSuchMethodException {
        Class<?> original = HazelcastToolkitAutoConfiguration.class;
        assertThat(original.getDeclaredMethod("hazelcastClientProperties")
                .getAnnotation(ConfigurationProperties.class).prefix()).isEqualTo("hazelcast.client");
        assertThat(original.getDeclaredMethod("hzToolkitProperties")
                .getAnnotation(ConfigurationProperties.class).prefix()).isEqualTo("hazelcast.toolkit");
    }

    @Test
    void autoConfigurationImportsRegistersAllBoot3AutoConfigurations() throws IOException {
        List<String> registeredConfigurations = readAutoConfigurationImports();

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
                HazelcastActuatorAutoConfiguration.class.getName(),
                "io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientAutoConfiguration"
        );
    }

    private List<String> readAutoConfigurationImports() throws IOException {
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(
                "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports")) {
            assertThat(stream)
                    .as("META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports")
                    .isNotNull();
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .map(String::trim)
                    .filter(line -> !line.isEmpty())
                    .filter(line -> !line.startsWith("#"))
                    .toList();
        }
    }
}
