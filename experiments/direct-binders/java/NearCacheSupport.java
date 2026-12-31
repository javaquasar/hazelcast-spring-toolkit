package direct;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.config.NearCacheConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

import static direct.Evidence.require;

final class NearCacheSupport {
    static final String MAP = "orders";
    static final String CACHE = "inventory";
    static final String PREFIX = "hazelcast.toolkit.near.cache.";

    static HazelcastInstance member(String cluster) {
        var config = new Config().setClusterName(cluster);
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        network.getJoin().getAutoDetectionConfig().setEnabled(false);
        network.getJoin().getMulticastConfig().setEnabled(false);
        return Hazelcast.newHazelcastInstance(config);
    }

    static HazelcastInstance client(HazelcastInstance member, String cluster) {
        var config = new ClientConfig().setClusterName(cluster);
        int port = member.getCluster().getLocalMember().getAddress().getPort();
        config.getNetworkConfig().addAddress("127.0.0.1:" + port);
        for (String name : new String[]{MAP, CACHE}) config.addNearCacheConfig(new NearCacheConfig(name));
        return HazelcastClient.newHazelcastClient(config);
    }

    static String measure(MeterRegistry registry, String name, String kind, LongSupplier stats, Runnable read) {
        var tags = Tags.of("cache", name, "kind", kind);
        Evidence.meters(registry, PREFIX, tags, Set.of("enabled", "owned.entries", "owned.entry.memory.bytes"),
                Set.of("hits", "misses", "invalidations", "evictions", "expirations"));
        require(registry.get(PREFIX + "enabled").tags(tags).gauge().value() == 1, "Near Cache disabled");
        return Evidence.hits(registry.get(PREFIX + "hits").tags(tags).functionCounter(), stats, () -> {
            for (int i = 0; i < 5; i++) read.run();
        });
    }

    // Observe the actual registration ID and successful removal while forwarding to the real client.
    static final class ListenerCheck {
        private UUID id;
        private boolean removed;

        HazelcastInstance watch(HazelcastInstance client) {
            return (HazelcastInstance) Proxy.newProxyInstance(client.getClass().getClassLoader(),
                    new Class<?>[]{HazelcastInstance.class}, (proxy, method, args) -> {
                        try {
                            Object result = method.invoke(client, args);
                            switch (method.getName()) {
                                case "addDistributedObjectListener" -> {
                                    require(id == null, "Duplicate listener registration");
                                    id = (UUID) result;
                                }
                                case "removeDistributedObjectListener" -> {
                                    require(!removed && args[0].equals(id) && Boolean.TRUE.equals(result),
                                            "Listener was not removed from the client");
                                    removed = true;
                                }
                                default -> { }
                            }
                            return result;
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }

        void verify(MeterRegistry registry) {
            require(id != null && removed && registry.getMeters().isEmpty(), "Binder did not release listener/meters");
        }
    }
}
