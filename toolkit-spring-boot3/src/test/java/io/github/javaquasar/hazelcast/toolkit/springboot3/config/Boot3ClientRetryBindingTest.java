package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.ClientRetryBindingTestSupport;

class Boot3ClientRetryBindingTest extends ClientRetryBindingTestSupport {

    Boot3ClientRetryBindingTest() {
        super(HazelcastToolkitAutoConfiguration.class);
    }
}
