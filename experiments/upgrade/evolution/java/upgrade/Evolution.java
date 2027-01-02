package upgrade;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.client.config.RoutingMode;
import com.hazelcast.client.impl.clientside.HazelcastClientProxy;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.instance.BuildInfoProvider;
import com.hazelcast.map.IMap;
import com.hazelcast.nio.serialization.FieldKind;
import com.hazelcast.nio.serialization.HazelcastSerializationException;
import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;
import com.hazelcast.version.MemberVersion;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compact.CompactClientConfigSupport;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;

import java.lang.annotation.Annotation;
import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class Evolution {
    private static final String TYPE = "upgrade.evolution";
    private static final String KEY = "entry";
    private static final String ID = "id";
    private static final String REVISION = "revision";
    private static final String LABEL = "label";
    private static final String DEFAULT_LABEL = "legacy";
    private static final String WRONG_REVISION_KIND = "Invalid field kind 'STRING' for the field: revision";
    private static final MemberVersion VERSION = MemberVersion.of(5, 7, 0);

    private Evolution() {
    }

    public static void main(String[] args) {
        if (args.length != 5 || args[1].isBlank() || args[3].isBlank()) {
            throw new IllegalArgumentException("Expected host:port cluster phase sequence memberUUID");
        }
        var address = URI.create("tcp://" + args[0]);
        if (address.getHost() == null || address.getUserInfo() != null || address.getPort() < 1
                || address.getPort() > 65535 || !args[0].equals(address.getRawAuthority())) {
            throw new IllegalArgumentException("Expected host:port");
        }
        String phase = args[2];
        Class<?> model = switch (phase) {
            case "baseline", "rollback", "rewrite" -> OldValue.class;
            case "candidate", "reject" -> NewValue.class;
            case "incompatible" -> IncompatibleValue.class;
            default -> throw new IllegalArgumentException("Unknown phase: " + phase);
        };
        UUID member = UUID.fromString(args[4]);

        var stdout = System.out;
        try {
            System.setOut(System.err);
            run(args[0], address.getPort(), args[1], phase, args[3], member, model);
        } finally {
            System.setOut(stdout);
        }
        stdout.println("SUCCESS " + phase);
    }

    private static void run(String address, int port, String cluster, String phase, String sequence,
                            UUID member, Class<?> model) {
        check(Runtime.version().feature() == 17, "Expected Java 17");
        check(VERSION.equals(BuildInfoProvider.getBuildInfo().getCodebaseVersion()), "Expected Hazelcast 5.7.0 client");
        check(HazelcastClient.getAllHazelcastClients().isEmpty() && Hazelcast.getAllHazelcastInstances().isEmpty(),
                "Unexpected local Hazelcast client or member before startup");

        var config = new ClientConfig().setClusterName(cluster);
        var network = config.getNetworkConfig();
        network.addAddress(address).setConnectionTimeout(5_000);
        network.getAutoDetectionConfig().setEnabled(false);
        network.getClusterRoutingConfig().setRoutingMode(RoutingMode.SINGLE_MEMBER);
        var connection = config.getConnectionStrategyConfig().setReconnectMode(ReconnectMode.OFF);
        connection.getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
        config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");

        // All schemas are in one binary, but only one model may own the Compact type in a client.
        var scanner = new ReflectionsClassScanner() {
            @Override
            public Set<Class<?>> findAnnotated(String basePackage, Class<? extends Annotation> annotation) {
                var discovered = super.findAnnotated(basePackage, annotation);
                check(discovered.contains(model), "Scanner did not discover " + model.getName());
                return Set.of(model);
            }
        };
        new CompactClientConfigSupport(scanner).registerCompactTypes(config.getSerializationConfig(),
                Evolution.class.getPackageName());

        var client = HazelcastClient.newHazelcastClient(config);
        try {
            check(client instanceof HazelcastClientProxy, "Expected a Hazelcast client proxy");
            var actual = ((HazelcastClientProxy) client).getClientConfig();
            check(actual.getClusterName().equals(cluster)
                            && actual.getNetworkConfig().getAddresses().equals(List.of(address))
                            && actual.getNearCacheConfigMap().isEmpty(),
                    "Unexpected cluster, address or Near Cache configuration");
            verifyClient(client, member, port);
            exercise(client.getMap("schema-" + sequence), phase, sequence);
            verifyClient(client, member, port);
        } finally {
            client.shutdown();
        }
        check(!client.getLifecycleService().isRunning() && HazelcastClient.getAllHazelcastClients().isEmpty()
                        && Hazelcast.getAllHazelcastInstances().isEmpty(),
                "Hazelcast client or member leaked");
    }

    private static void verifyClient(HazelcastInstance client, UUID member, int port) {
        var clients = HazelcastClient.getAllHazelcastClients();
        check(client.getLifecycleService().isRunning() && clients.size() == 1 && clients.contains(client)
                        && Hazelcast.getAllHazelcastInstances().isEmpty(),
                "Expected exactly one running local client and no local member");
        var members = client.getCluster().getMembers();
        check(members.size() == 1, "Expected exactly one cluster member");
        var actual = members.iterator().next();
        check(member.equals(actual.getUuid()) && !actual.localMember() && !actual.isLiteMember()
                        && actual.getAddress().getPort() == port && VERSION.equals(actual.getVersion()),
                "Unexpected cluster member: " + actual + " version=" + actual.getVersion());
    }

    private static void exercise(IMap<String, Object> map, String phase, String sequence) {
        switch (phase) {
            case "baseline" -> {
                expectValue(map, null);
                writeAndRead(map, new OldValue(sequence, 1));
            }
            case "candidate" -> {
                expectValue(map, new NewValue(sequence, 1, DEFAULT_LABEL));
                writeAndRead(map, new NewValue(sequence, 2, "new"));
            }
            case "rollback" -> expectValue(map, new OldValue(sequence, 2));
            case "rewrite" -> {
                var restored = new OldValue(sequence, 2);
                expectValue(map, restored);
                writeAndRead(map, new OldValue(restored.id(), restored.revision() + 1));
            }
            case "incompatible" -> {
                check(map.containsKey(KEY), "Missing rewritten entry");
                writeAndRead(map, new IncompatibleValue(sequence, "wrong"));
            }
            case "reject" -> rejectWrongKind(map);
            default -> throw new AssertionError("Unexpected phase: " + phase);
        }
    }

    private static void writeAndRead(IMap<String, Object> map, Object value) {
        // set does not deserialize the previous value under the new writer's schema.
        map.set(KEY, value);
        expectValue(map, value);
    }

    private static void expectValue(IMap<String, Object> map, Object expected) {
        Object actual = map.get(KEY);
        check(java.util.Objects.equals(expected, actual), "Expected " + expected + ", got " + actual);
    }

    private static void rejectWrongKind(IMap<String, Object> map) {
        try {
            map.get(KEY);
        } catch (HazelcastSerializationException failure) {
            for (Throwable cause = failure; cause instanceof HazelcastSerializationException; cause = cause.getCause()) {
                if (WRONG_REVISION_KIND.equals(cause.getMessage())) {
                    return;
                }
            }
            throw failure;
        }
        throw new AssertionError("Expected Hazelcast to reject STRING revision in the INT32 reader");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    @HzCompact(serializer = OldSerializer.class)
    public record OldValue(String id, int revision) {
    }

    @HzCompact(serializer = NewSerializer.class)
    public record NewValue(String id, int revision, String label) {
    }

    @HzCompact(serializer = IncompatibleSerializer.class)
    public record IncompatibleValue(String id, String revision) {
    }

    public abstract static class Serializer<T> implements CompactSerializer<T> {
        @Override
        public final String getTypeName() {
            return TYPE;
        }
    }

    public static final class OldSerializer extends Serializer<OldValue> {
        @Override
        public Class<OldValue> getCompactClass() {
            return OldValue.class;
        }

        @Override
        public OldValue read(CompactReader reader) {
            return new OldValue(reader.readString(ID), reader.readInt32(REVISION));
        }

        @Override
        public void write(CompactWriter writer, OldValue value) {
            writer.writeString(ID, value.id());
            writer.writeInt32(REVISION, value.revision());
        }
    }

    public static final class NewSerializer extends Serializer<NewValue> {
        @Override
        public Class<NewValue> getCompactClass() {
            return NewValue.class;
        }

        @Override
        public NewValue read(CompactReader reader) {
            String id = reader.readString(ID);
            int revision = reader.readInt32(REVISION);
            String label = reader.getFieldKind(LABEL) == FieldKind.NOT_AVAILABLE ? DEFAULT_LABEL : reader.readString(LABEL);
            return new NewValue(id, revision, label);
        }

        @Override
        public void write(CompactWriter writer, NewValue value) {
            writer.writeString(ID, value.id());
            writer.writeInt32(REVISION, value.revision());
            writer.writeString(LABEL, value.label());
        }
    }

    public static final class IncompatibleSerializer extends Serializer<IncompatibleValue> {
        @Override
        public Class<IncompatibleValue> getCompactClass() {
            return IncompatibleValue.class;
        }

        @Override
        public IncompatibleValue read(CompactReader reader) {
            return new IncompatibleValue(reader.readString(ID), reader.readString(REVISION));
        }

        @Override
        public void write(CompactWriter writer, IncompatibleValue value) {
            writer.writeString(ID, value.id());
            writer.writeString(REVISION, value.revision());
        }
    }
}
