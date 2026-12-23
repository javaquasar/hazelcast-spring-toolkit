package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.NearCacheBindingTestSupport;

class Boot2NearCacheBindingTest extends NearCacheBindingTestSupport {

    Boot2NearCacheBindingTest() {
        super(HazelcastToolkitAutoConfiguration.class);
    }
}
