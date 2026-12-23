package io.github.javaquasar.hazelcast.toolkit.springboot4.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.compact.ManagedCompactTestSupport;

class Boot4ManagedCompactTest extends ManagedCompactTestSupport {
    Boot4ManagedCompactTest() {
        super(HazelcastToolkitAutoConfiguration.class);
    }
}
