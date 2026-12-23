package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.ClientRetryBindingTestSupport;

class Boot2ClientRetryBindingTest extends ClientRetryBindingTestSupport {

    Boot2ClientRetryBindingTest() {
        super(HazelcastToolkitAutoConfiguration.class);
    }
}
