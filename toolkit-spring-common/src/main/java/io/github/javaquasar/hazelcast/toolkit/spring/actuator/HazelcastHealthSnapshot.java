package io.github.javaquasar.hazelcast.toolkit.spring.actuator;

import com.hazelcast.cluster.Cluster;
import com.hazelcast.cluster.Member;
import com.hazelcast.config.Config;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleService;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** A single passive health observation, independent of the Boot Actuator version. */
public record HazelcastHealthSnapshot(boolean up, Map<String, Object> details) {

    public HazelcastHealthSnapshot {
        details = Map.copyOf(details);
    }

    public static final class Monitor implements AutoCloseable {
        private final HazelcastInstance instance;
        private final LifecycleService lifecycle;
        private UUID registration;
        private volatile boolean disconnected;

        public Monitor(HazelcastInstance instance) {
            this.instance = instance;
            lifecycle = read(instance::getLifecycleService, null);
            if (lifecycle != null && !read(() -> instance.getLocalEndpoint() instanceof Member, false)) {
                registration = read(() -> lifecycle.addLifecycleListener(event -> {
                    switch (event.getState()) {
                        case CLIENT_DISCONNECTED -> disconnected = true;
                        case CLIENT_CONNECTED -> disconnected = false;
                        default -> { }
                    }
                }), null);
            }
        }

        public HazelcastHealthSnapshot capture(boolean requireDataMember) {
            return HazelcastHealthSnapshot.capture(instance, requireDataMember, disconnected, true);
        }

        HazelcastHealthSnapshot summary(boolean requireDataMember) {
            // A monitor installed during an outage did not see CLIENT_DISCONNECTED. A 5.7
            // client can retain stale membership while it has no local connection.
            boolean offline = disconnected || read(() ->
                    instance.getLocalEndpoint() instanceof com.hazelcast.client.Client client
                            && client.getSocketAddress() == null, true);
            return HazelcastHealthSnapshot.capture(instance, requireDataMember, offline, false);
        }

        @Override
        public synchronized void close() {
            if (registration != null) {
                read(() -> lifecycle.removeLifecycleListener(registration), false);
                registration = null;
            }
        }
    }

    private static HazelcastHealthSnapshot capture(HazelcastInstance instance, boolean requireDataMember,
                                                    boolean disconnected, boolean includeDetails) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (includeDetails) {
            details.put("instanceName", instance.getName());
        }
        String mode = disconnected ? "client" : read(() -> {
            if (instance.getLocalEndpoint() instanceof Member local) {
                details.put("liteMember", local.isLiteMember());
                return "member";
            }
            return "client";
        }, "unknown");
        details.put("mode", mode);
        if (includeDetails) {
            details.put("clusterName", clusterName(instance));
        }

        boolean running = read(() -> instance.getLifecycleService().isRunning(), false);
        details.put("lifecycleRunning", running);
        // A disconnected client may retain the entire last membership view.
        Cluster cluster = disconnected ? null : read(instance::getCluster, null);
        if (includeDetails) {
            details.put("clusterState", cluster == null ? "unknown" :
                    read(() -> String.valueOf(cluster.getClusterState()), "unknown"));
        }

        Membership members = Membership.inspect(cluster);
        details.put("memberCount", members.total());
        details.put("dataMemberCount", members.data());
        details.put("liteMemberCount", members.lite());
        if ("client".equals(mode)) {
            details.put("connected", running && members.total() > 0);
        }

        if (!running) {
            details.put("reason", "LIFECYCLE_NOT_RUNNING");
        } else if (disconnected) {
            details.put("reason", "CLIENT_DISCONNECTED");
        } else if (members.total() < 0) {
            details.put("reason", "MEMBERSHIP_UNAVAILABLE");
        } else if (members.total() == 0) {
            details.put("reason", "NO_MEMBERS");
        } else if (requireDataMember && members.data() == 0) {
            details.put("reason", "NO_DATA_MEMBERS");
        }
        return new HazelcastHealthSnapshot(!details.containsKey("reason"), details);
    }

    private record Membership(int total, int data, int lite) {
        private static final Membership UNAVAILABLE = new Membership(-1, -1, -1);

        static Membership inspect(Cluster cluster) {
            if (cluster == null) {
                return UNAVAILABLE;
            }
            try {
                int data = 0;
                int lite = 0;
                for (Member member : cluster.getMembers()) {
                    if (member.isLiteMember()) {
                        lite++;
                    } else {
                        data++;
                    }
                }
                return new Membership(data + lite, data, lite);
            } catch (RuntimeException ex) {
                return UNAVAILABLE;
            }
        }
    }

    private static <T> T read(Supplier<T> lookup, T fallback) {
        try {
            return lookup.get();
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private static String clusterName(HazelcastInstance instance) {
        String memberName = read(() -> {
            Config config = instance.getConfig();
            return config != null ? config.getClusterName() : null;
        }, null);
        if (memberName != null) {
            return memberName;
        }
        try {
            Method getClientConfig = findMethod(instance.getClass(), "getClientConfig");
            Object clientConfig = getClientConfig.invoke(instance);
            Method getClusterName = findMethod(clientConfig.getClass(), "getClusterName");
            Object clusterName = getClusterName.invoke(clientConfig);
            return clusterName != null ? clusterName.toString() : "unknown";
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "unknown";
        }
    }

    private static Method findMethod(Class<?> type, String name) throws NoSuchMethodException {
        Method method = type.getMethod(name);
        method.setAccessible(true);
        return method;
    }
}
