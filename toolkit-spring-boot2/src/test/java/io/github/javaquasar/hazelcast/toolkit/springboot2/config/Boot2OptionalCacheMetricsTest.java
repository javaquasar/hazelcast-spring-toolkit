package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.OptionalCacheMetricsTestSupport;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;

class Boot2OptionalCacheMetricsTest extends OptionalCacheMetricsTestSupport {

    Boot2OptionalCacheMetricsTest() {
        super(Starter.class, Excluded.class, HazelcastToolkitAutoConfiguration.class,
                HazelcastJCacheAutoConfiguration.class,
                (context, properties) -> context.getBean(HibernatePropertiesCustomizer.class).customize(properties));
    }

    @ImportAutoConfiguration({
            HazelcastToolkitAutoConfiguration.class, HazelcastToolkitWithoutJCacheAutoConfiguration.class,
            HazelcastJCacheAutoConfiguration.class, HazelcastNativeSpringCacheAutoConfiguration.class,
            HazelcastHibernateL2AutoConfiguration.class
    })
    static class Starter {
    }

    @ImportAutoConfiguration(classes = {
            HazelcastToolkitAutoConfiguration.class, HazelcastToolkitWithoutJCacheAutoConfiguration.class,
    }, exclude = HazelcastToolkitAutoConfiguration.class)
    static class Excluded {
    }
}
