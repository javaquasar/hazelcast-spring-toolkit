package io.github.javaquasar.hazelcast.toolkit.springboot4.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.ClientRetryBindingTestSupport;

class Boot4ClientRetryBindingTest extends ClientRetryBindingTestSupport {

    Boot4ClientRetryBindingTest() {
        super(HazelcastToolkitAutoConfiguration.class);
    }
}
