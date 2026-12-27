package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.ConfigurationCompatibilityBindingTestSupport;

class Boot3ConfigurationCompatibilityBindingTest extends ConfigurationCompatibilityBindingTestSupport {

    Boot3ConfigurationCompatibilityBindingTest() {
        super(HazelcastToolkitAutoConfiguration.class, HazelcastToolkitWithoutJCacheAutoConfiguration.class,
                HazelcastJCacheAutoConfiguration.class);
    }
}
