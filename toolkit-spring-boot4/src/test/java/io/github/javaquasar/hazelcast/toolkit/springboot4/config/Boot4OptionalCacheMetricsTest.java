package io.github.javaquasar.hazelcast.toolkit.springboot4.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.OptionalCacheMetricsTestSupport;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;

class Boot4OptionalCacheMetricsTest extends OptionalCacheMetricsTestSupport {

    Boot4OptionalCacheMetricsTest() {
        super(Starter.class, Excluded.class, HazelcastToolkitAutoConfiguration.class,
                HazelcastJCacheAutoConfiguration.class,
                (context, properties) -> context.getBean(HibernatePropertiesCustomizer.class).customize(properties));
    }

    @ImportAutoConfiguration({
            HazelcastToolkitAutoConfiguration.class,
            HazelcastJCacheAutoConfiguration.class, HazelcastNativeSpringCacheAutoConfiguration.class,
            HazelcastHibernateL2AutoConfiguration.class, HazelcastDiagnosticsAutoConfiguration.class
    })
    static class Starter {
    }

    @ImportAutoConfiguration(classes = {
            HazelcastToolkitAutoConfiguration.class,
    }, exclude = HazelcastToolkitAutoConfiguration.class)
    static class Excluded {
    }
}
