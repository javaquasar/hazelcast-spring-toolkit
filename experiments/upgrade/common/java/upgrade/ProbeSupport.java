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
import java.util.Map;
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

    static final class Direct {
        private final String phase;
        private final String sequence;
        private Map<String, String> evidence;

        private Direct(String phase, String sequence) {
            this.phase = phase;
            this.sequence = sequence;
        }

        static Direct fromProperties() {
            String phase = System.getProperty("upgrade.phase");
            String sequence = System.getProperty("upgrade.sequence");
            if (phase == null && sequence == null) return null;
            if (phase == null || !phase.matches("baseline|candidate|rollback")
                    || sequence == null || !sequence.matches("[0-9a-f]{32}")) {
                throw new IllegalArgumentException("Expected a direct phase and a 32-digit lowercase hexadecimal sequence");
            }
            return new Direct(phase, sequence);
        }

        void exercise(HazelcastInstance instance, HazelcastInstance member) {
            if (evidence != null) throw new AssertionError("Direct recovery already exercised");
            assertThat(instance.getLifecycleService().isRunning()).isTrue();
            assertThat(Hazelcast.getAllHazelcastInstances()).as("only the fixture member is running").containsExactly(member);
            var local = member.getCluster().getLocalMember();
            assertThat(instance.getCluster().getMembers()).extracting(m -> m.getUuid()).containsExactly(local.getUuid());
            assertThat(instance.getCluster().getMembers()).extracting(m -> m.getAddress()).containsExactly(local.getAddress());
            assertThat(local.getAddress().getHost()).isEqualTo("127.0.0.1");
            assertThat(local.getAddress().getPort()).isBetween(1, 65535);
            var config = member.getConfig();
            var network = config.getNetworkConfig();
            assertThat(network.getPort()).as("OS-assigned port").isZero();
            assertThat(network.isPortAutoIncrement()).isFalse();
            assertThat(network.getJoin().getAutoDetectionConfig().isEnabled()).isFalse();
            assertThat(network.getJoin().getMulticastConfig().isEnabled()).isFalse();
            assertThat(network.getJoin().getTcpIpConfig().isEnabled()).isFalse();

            // The namespace deliberately excludes phase, so rollback checks the candidate's exact key.
            var cache = instance.<String, String>getMap("upgrade-cold-disposable");
            String key = sequence + ":fixture";
            String sentinelKey = sequence + ":sentinel";
            assertThat(cache.get(sentinelKey)).as("candidate sentinel before writes").isNull();
            assertThat(cache.get(key)).as("cold cache miss").isNull();
            String fixtureValue = "upgrade-fixture-v1";
            assertThat(cache.putIfAbsent(key, fixtureValue)).as("cold refill").isNull();
            assertThat(cache.get(key)).as("refilled cache readback").isEqualTo(fixtureValue);
            boolean candidate = "candidate".equals(phase);
            if (candidate) {
                assertThat(cache.putIfAbsent(sentinelKey, "candidate-only")).isNull();
                assertThat(cache.get(sentinelKey)).as("candidate sentinel readback").isEqualTo("candidate-only");
            }
            evidence = Map.of("phase", phase, "sequence", sequence, "java", Runtime.version().toString(),
                    "recovery", "miss-refilled-read", "sentinel", candidate ? "written" : "absent",
                    "cluster", config.getClusterName(), "challenge", System.getProperty("upgrade.challenge"));
        }

        Map<String, String> observations() {
            if (evidence == null) throw new AssertionError("Missing direct recovery evidence");
            return evidence;
        }
    }

    static final class Fixture implements AutoCloseable {
        private final HazelcastTestCluster cluster = HazelcastTestCluster.embedded();
        final HazelcastInstance member = Objects.requireNonNull(Hazelcast.getHazelcastInstanceByName(cluster.clusterName()));

        void exercise(Direct direct, HazelcastInstance client) {
            assertThat(client).isNotSameAs(member);
            assertThat(client.getLocalEndpoint()).isInstanceOf(com.hazelcast.client.Client.class);
            var config = member.getConfig();
            var address = member.getCluster().getLocalMember().getAddress();
            assertThat(config.getClusterName()).isEqualTo(cluster.clusterName());
            assertThat(cluster.address()).isEqualTo(address.getHost() + ":" + address.getPort());
            direct.exercise(client, member);
        }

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
            boolean running = member.getLifecycleService().isRunning();
            cluster.close();
            assertThat(running).as("fixture member survives context close").isTrue();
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
