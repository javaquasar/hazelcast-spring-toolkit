package io.github.javaquasar.hazelcast.toolkit.springboot4.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.NearCacheBindingTestSupport;

class Boot4NearCacheBindingTest extends NearCacheBindingTestSupport {

    Boot4NearCacheBindingTest() {
        super(HazelcastToolkitAutoConfiguration.class);
    }
}
