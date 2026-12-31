package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.OptionalCacheMetricsTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;

class Boot3OptionalCacheMetricsTest extends OptionalCacheMetricsTestSupport {

    Boot3OptionalCacheMetricsTest() {
        super(Starter.class, Excluded.class, HazelcastToolkitAutoConfiguration.class,
                HazelcastJCacheAutoConfiguration.class,
                (context, properties) -> context.getBean(HibernatePropertiesCustomizer.class).customize(properties));
    }

    @Test
    void diagnosticsHonorToolkitExclusions() {
        assertDiagnosticsHonorToolkitExclusions();
    }

    @ImportAutoConfiguration({
            HazelcastToolkitAutoConfiguration.class, HazelcastToolkitWithoutJCacheAutoConfiguration.class,
            HazelcastJCacheAutoConfiguration.class, HazelcastNativeSpringCacheAutoConfiguration.class,
            HazelcastHibernateL2AutoConfiguration.class, HazelcastDiagnosticsAutoConfiguration.class
    })
    static class Starter {
    }

    @ImportAutoConfiguration(classes = {
            HazelcastToolkitAutoConfiguration.class, HazelcastToolkitWithoutJCacheAutoConfiguration.class,
            HazelcastDiagnosticsAutoConfiguration.class
    }, exclude = HazelcastToolkitAutoConfiguration.class)
    static class Excluded {
    }
}
