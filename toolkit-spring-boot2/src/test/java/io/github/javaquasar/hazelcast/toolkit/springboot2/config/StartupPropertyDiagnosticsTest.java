package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import io.github.javaquasar.hazelcast.toolkit.spring.test.StartupPropertyDiagnosticsTestSupport;

class StartupPropertyDiagnosticsTest extends StartupPropertyDiagnosticsTestSupport {
    StartupPropertyDiagnosticsTest() {
        super(HazelcastToolkitAutoConfiguration.class, HazelcastToolkitWithoutJCacheAutoConfiguration.class);
    }
}
