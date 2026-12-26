package io.github.javaquasar.hazelcast.toolkit.springboot4.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.ConfigurationCompatibilityBindingTestSupport;

class Boot4ConfigurationCompatibilityBindingTest extends ConfigurationCompatibilityBindingTestSupport {

    Boot4ConfigurationCompatibilityBindingTest() {
        super(HazelcastToolkitAutoConfiguration.class, HazelcastJCacheAutoConfiguration.class);
    }
}
