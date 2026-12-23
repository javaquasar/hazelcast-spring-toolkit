package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.compact.ManagedCompactTestSupport;

class Boot3ManagedCompactTest extends ManagedCompactTestSupport {
    Boot3ManagedCompactTest() {
        super(HazelcastToolkitAutoConfiguration.class);
    }
}
