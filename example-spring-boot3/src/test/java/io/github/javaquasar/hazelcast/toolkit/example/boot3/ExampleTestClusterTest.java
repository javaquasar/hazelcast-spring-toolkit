package io.github.javaquasar.hazelcast.toolkit.example.boot3;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration;
import io.github.javaquasar.hazelcast.toolkit.test.HazelcastTestCluster;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class ExampleTestClusterTest {
    @Test
    @Timeout(90)
    void parallelContextsAndRestartKeepSameNamedMapsIsolated() throws Exception {
        try (var first = HazelcastTestCluster.embedded(); var second = HazelcastTestCluster.embedded()) {
            var ready = new CountDownLatch(1);
            var restarted = new CountDownLatch(1);
            var other = CompletableFuture.runAsync(() -> runner(second).run(context -> {
                var map = context.getBean(HazelcastInstance.class).<String, String>getMap("shared-name");
                map.put("same-key", "second");
                ready.countDown();
                assertThat(restarted.await(40, TimeUnit.SECONDS)).isTrue();
                assertThat(map.get("same-key")).isEqualTo("second");
            }));
            try {
                runner(first).run(context -> {
                    var map = context.getBean(HazelcastInstance.class).<String, String>getMap("shared-name");
                    assertThat(ready.await(20, TimeUnit.SECONDS)).isTrue();
                    assertThat(map.get("same-key")).isNull();
                    map.put("same-key", "first");
                });
                runner(first).run(context -> {
                    var map = context.getBean(HazelcastInstance.class).<String, String>getMap("shared-name");
                    assertThat(map.get("same-key")).isEqualTo("first");
                    map.put("same-key", "restarted");
                });
            } finally {
                restarted.countDown();
                other.get(20, TimeUnit.SECONDS);
            }
        }
    }

    private static ApplicationContextRunner runner(HazelcastTestCluster cluster) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class,
                        HazelcastToolkitAutoConfiguration.class))
                .withPropertyValues(cluster.properties().entrySet().stream()
                        .map(entry -> entry.getKey() + "=" + entry.getValue()).toArray(String[]::new))
                .withPropertyValues("spring.application.name=identical-name",
                        "hazelcast.toolkit.client.retry.cluster-connect-timeout-millis=10000");
    }
}
