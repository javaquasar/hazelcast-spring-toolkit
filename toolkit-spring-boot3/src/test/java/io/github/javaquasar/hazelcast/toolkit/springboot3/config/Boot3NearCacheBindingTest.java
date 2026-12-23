package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.NearCacheBindingTestSupport;

class Boot3NearCacheBindingTest extends NearCacheBindingTestSupport {

    Boot3NearCacheBindingTest() {
        super(HazelcastToolkitAutoConfiguration.class);
    }
}
