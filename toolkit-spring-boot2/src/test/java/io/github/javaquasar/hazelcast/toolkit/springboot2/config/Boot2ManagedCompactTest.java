package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.compact.ManagedCompactTestSupport;

class Boot2ManagedCompactTest extends ManagedCompactTestSupport {
    Boot2ManagedCompactTest() {
        super(HazelcastToolkitAutoConfiguration.class);
    }
}
