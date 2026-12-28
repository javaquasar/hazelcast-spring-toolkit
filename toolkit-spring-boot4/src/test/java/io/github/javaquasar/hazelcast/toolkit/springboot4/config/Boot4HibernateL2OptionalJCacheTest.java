package io.github.javaquasar.hazelcast.toolkit.springboot4.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.HibernateL2OptionalJCacheTestSupport;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;

import jakarta.persistence.EntityManagerFactory;

class Boot4HibernateL2OptionalJCacheTest
        extends HibernateL2OptionalJCacheTestSupport<HibernatePropertiesCustomizer> {

    Boot4HibernateL2OptionalJCacheTest() {
        super(HazelcastHibernateL2AutoConfiguration.class, HibernatePropertiesCustomizer.class,
                EntityManagerFactory.class, HibernatePropertiesCustomizer::customize,
                properties -> properties.put("application.l2", true),
                HazelcastToolkitAutoConfiguration.class,
                HazelcastJCacheAutoConfiguration.class, HazelcastHibernateL2CustomizerAutoConfiguration.class,
                HazelcastHibernateL2WithoutJCacheAutoConfiguration.class);
    }
}
