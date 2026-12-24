package io.github.javaquasar.hazelcast.toolkit.example.boot3;

import io.github.javaquasar.hazelcast.toolkit.test.HazelcastTestCluster;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(initializers = IsolatedClientTest.ClusterInitializer.class)
abstract class IsolatedClientTest {
    static class ClusterInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext context) {
            var cluster = HazelcastTestCluster.embedded();
            var beans = context.getBeanFactory();
            beans.registerSingleton("testCluster", cluster);
            ((org.springframework.beans.factory.support.DefaultSingletonBeanRegistry) beans)
                    .registerDisposableBean("testCluster", cluster::close);
            TestPropertyValues.of(cluster.properties()).and(
                    "hazelcast.toolkit.client.retry.cluster-connect-timeout-millis=10000").applyTo(context);
        }
    }
}
