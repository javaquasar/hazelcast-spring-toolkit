package io.github.javaquasar.hazelcast.toolkit.springboot4.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class Boot4AutoConfigurationRegistrationTest {

    @Test
    void autoConfigurationImportsRegistersAllBoot4AutoConfigurations() throws IOException {
        List<String> registeredConfigurations = readAutoConfigurationImports();

        assertThat(registeredConfigurations).containsExactly(
                HazelcastToolkitAutoConfiguration.class.getName(),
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
