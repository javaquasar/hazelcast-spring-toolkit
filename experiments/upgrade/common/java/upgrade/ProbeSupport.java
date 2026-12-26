package upgrade;

import com.hazelcast.cache.HazelcastCacheManager;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.test.HazelcastTestCluster;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.origin.OriginProvider;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.core.env.Environment;

import javax.cache.CacheManager;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

final class ProbeSupport {
    private ProbeSupport() {
    }

    static SpringApplication application(Class<?> source, WebApplicationType webType) {
        var application = new SpringApplication(source);
        application.setWebApplicationType(webType);
        application.setRegisterShutdownHook(false);
        return application;
    }

    static boolean wins(Environment environment, Class<?> app, String key, String value, String resource)
            throws IOException {
        var name = ConfigurationPropertyName.of(key);
        var expected = app.getResource("/" + resource);
        for (var source : ConfigurationPropertySources.get(environment)) {
            var property = source.getConfigurationProperty(name);
            if (property != null) {
                // Boot 3 and 4 wrap the text resource in a PropertySourceOrigin.
                var location = property.getOrigin();
                if (location instanceof OriginProvider wrapper) location = wrapper.getOrigin();
                return expected != null
                        && value.equals(environment.getProperty(key))
                        && location instanceof TextResourceOrigin origin
                        && expected.toExternalForm().equals(origin.getResource().getURL().toExternalForm());
            }
        }
        return false;
    }

    static void assertCacheOwner(CacheManager cache, HazelcastInstance instance) {
        assertThat(cache).isInstanceOf(HazelcastCacheManager.class);
        assertThat(((HazelcastCacheManager) cache).getHazelcastInstance()).isSameAs(instance);
    }

    static final class Fixture implements AutoCloseable {
        private final HazelcastTestCluster cluster = HazelcastTestCluster.embedded();
        final HazelcastInstance member = Objects.requireNonNull(Hazelcast.getHazelcastInstanceByName(cluster.clusterName()));

        String[] clientArguments(String... additional) {
            var arguments = new ArrayList<>(List.of(
                    "--hazelcast.toolkit.cluster-name=" + cluster.clusterName(),
                    "--hazelcast.toolkit.network.seed-members[0]=" + cluster.address(),
                    "--hazelcast.toolkit.client.retry.cluster-connect-timeout-millis=10000"
            ));
            arguments.addAll(List.of(additional));
            return arguments.toArray(String[]::new);
        }

        @Override
        public void close() {
            cluster.close();
            assertThat(member.getLifecycleService().isRunning()).as("fixture member stopped").isFalse();
        }
    }

    // Closed after the context, so ownership is verified even when a scenario assertion fails.
    static final class ShutdownChecks implements AutoCloseable {
        HazelcastInstance ownedInstance;
        CacheManager cache;

        @Override
        public void close() {
            boolean cacheLeftOpen = cache != null && !cache.isClosed();
            boolean instanceLeftRunning = ownedInstance != null && ownedInstance.getLifecycleService().isRunning();
            try {
                if (cacheLeftOpen) {
                    cache.close();
                }
            } finally {
                if (instanceLeftRunning) {
                    ownedInstance.shutdown();
                }
            }
            assertThat(cacheLeftOpen || instanceLeftRunning)
                    .as("context closed its JCache manager and any owned Hazelcast instance").isFalse();
        }
    }
}
