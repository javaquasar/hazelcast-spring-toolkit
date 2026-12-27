package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.ConfigurationCompatibilityBindingTestSupport;

class Boot2ConfigurationCompatibilityBindingTest extends ConfigurationCompatibilityBindingTestSupport {

    Boot2ConfigurationCompatibilityBindingTest() {
        super(HazelcastToolkitAutoConfiguration.class, HazelcastToolkitWithoutJCacheAutoConfiguration.class,
                HazelcastJCacheAutoConfiguration.class);
    }
}
