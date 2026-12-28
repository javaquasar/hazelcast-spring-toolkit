package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.HibernateL2OptionalJCacheTestSupport;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;

import javax.persistence.EntityManagerFactory;

class Boot2HibernateL2OptionalJCacheTest
        extends HibernateL2OptionalJCacheTestSupport<HibernatePropertiesCustomizer> {

    Boot2HibernateL2OptionalJCacheTest() {
        super(HazelcastHibernateL2AutoConfiguration.class, HibernatePropertiesCustomizer.class,
                EntityManagerFactory.class, HibernatePropertiesCustomizer::customize,
                properties -> properties.put("application.l2", true),
                HazelcastToolkitAutoConfiguration.class,
                HazelcastToolkitWithoutJCacheAutoConfiguration.class,
                HazelcastJCacheAutoConfiguration.class, HazelcastHibernateL2CustomizerAutoConfiguration.class,
                HazelcastHibernateL2WithoutJCacheAutoConfiguration.class);
    }
}
