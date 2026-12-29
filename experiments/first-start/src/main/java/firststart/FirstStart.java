package firststart;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberConfigCustomizer;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;

import java.util.concurrent.TimeUnit;

/** Local member example. No external Hazelcast instance or cache integration required. */
@EnableAutoConfiguration
public class FirstStart {
    @Bean
    HazelcastMemberConfigCustomizer localOnly() {
        return config -> {
            var network = config.getNetworkConfig();
            var join = network.getJoin();
            if (network.getPort() != 0 || join.getAutoDetectionConfig().isEnabled()
                    || join.getMulticastConfig().isEnabled() || join.getTcpIpConfig().isEnabled()) {
                throw new IllegalStateException("First start requires port zero and disabled discovery");
            }
            config.setProperty("hazelcast.socket.server.bind.any", "false");
            config.setProperty("hazelcast.phone.home.enabled", "false");
            network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        };
    }

    public static void main(String[] args) throws Exception {
        String first = roundTrip();
        if (first.equals(roundTrip())) throw new IllegalStateException("Expected a fresh cluster");
        System.out.println("FIRST_START_OK");
    }

    private static String roundTrip() throws Exception {
        HazelcastInstance member;
        String cluster;
        var application = new SpringApplication(FirstStart.class);
        application.addInitializers(context -> {
            if (!"member".equals(context.getEnvironment().getProperty("hazelcast.toolkit.instance.mode"))) {
                throw new IllegalStateException("First start requires member mode");
            }
        });
        try (var context = application.run()) {
            member = context.getBean(HazelcastInstance.class);
            cluster = member.getConfig().getClusterName();
            var local = member.getCluster().getLocalMember();
            if (context.getBeansOfType(HazelcastInstance.class).size() != 1
                    || !member.getLifecycleService().isRunning() || !cluster.startsWith("first-start-")
                    || member.getCluster().getMembers().size() != 1 || local.getAddress().getPort() <= 0
                    || !local.getAddress().getInetAddress().isLoopbackAddress()) {
                throw new IllegalStateException("Expected a single running local member");
            }
            var map = member.<String, String>getMap("books");
            map.setAsync("isbn", "Sample").toCompletableFuture().get(10, TimeUnit.SECONDS);
            if (!"Sample".equals(map.getAsync("isbn").toCompletableFuture().get(10, TimeUnit.SECONDS))) {
                throw new IllegalStateException("Map round trip failed");
            }
        }
        if (member.getLifecycleService().isRunning()) throw new IllegalStateException("Member was not stopped");
        return cluster;
    }
}
