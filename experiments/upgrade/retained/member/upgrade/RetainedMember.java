package upgrade;

import com.hazelcast.cache.HazelcastCacheManager;
import com.hazelcast.cache.HazelcastCachingProvider;
import com.hazelcast.cache.HazelcastMemberCachingProvider;
import com.hazelcast.cache.ICache;
import com.hazelcast.client.Client;
import com.hazelcast.client.ClientListener;
import com.hazelcast.client.ClientService;
import com.hazelcast.cluster.Member;
import com.hazelcast.config.CacheConfig;
import com.hazelcast.config.Config;
import com.hazelcast.config.InMemoryFormat;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.internal.serialization.impl.compact.CompactGenericRecord;
import com.hazelcast.nio.serialization.genericrecord.GenericRecord;

import javax.cache.Cache;
import javax.cache.expiry.EternalExpiryPolicy;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class RetainedMember {
    private static final String LOOPBACK = "127.0.0.1";
    private static final Set<String> FIELDS = Set.of("sequenceId", "writerNonce", "valueRevision",
            "challengeText", "recordTags");

    private RetainedMember() {
    }

    public static void main(String[] args) throws Exception {
        check(Runtime.version().feature() == 17, "Expected Java 17");
        if (args.length != 3 || !args[0].matches("[A-Za-z0-9._-]{1,128}") || !args[1].matches("[0-9a-f]{32}")
                || !args[2].matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid retained member arguments");
        }
        check(RetainedMember.class.getClassLoader().getResource("upgrade/model/RetainedValue.class") == null
                        && RetainedMember.class.getClassLoader().getResource("upgrade/model/RetainedSerializer.class") == null,
                "Application model or serializer on the member classpath");

        var instance = Hazelcast.newHazelcastInstance(config(args[0]));
        try (var commands = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            var provider = new HazelcastMemberCachingProvider();
            try (var rawManager = provider.getCacheManager(provider.getDefaultURI(), provider.getDefaultClassLoader(),
                    HazelcastCachingProvider.propertiesByInstanceItself(instance))) {
                check(rawManager instanceof HazelcastCacheManager
                                && ((HazelcastCacheManager) rawManager).getHazelcastInstance() == instance,
                        "JCache manager is not bound to the fixture member");
                var member = instance.getCluster().getLocalMember();
                int port = member.getAddress().getPort();
                UUID uuid = member.getUuid();
                check(port > 0, "Member did not bind to a loopback port");
                var cacheManager = (HazelcastCacheManager) rawManager;
                String cacheName = "retained-" + args[1];
                check(cacheManager.getCache(cacheName) == null, "Retained cache already exists before baseline");
                var clients = new ClientDrain(instance);
                try {
                    String identity = " member=" + uuid + " port=" + port
                            + " pid=" + ProcessHandle.current().pid();
                    verifyMember(instance, uuid, port);
                    emit("phase=ready" + identity);
                    String phase = "ready";
                    String baselineWriter = null;
                    String candidateWriter = null;
                    Cache<Object, Object> retained = null;
                    for (String line; (line = commands.readLine()) != null && !line.equals("stop"); ) {
                        String[] command = line.split(" ", -1);
                        String next = command[0];
                        switch (next) {
                            case "baseline" -> {
                                check(phase.equals("ready"), "Unexpected baseline checkpoint");
                                baselineWriter = writer(command);
                            }
                            case "candidate" -> {
                                check(phase.equals("baseline"), "Unexpected candidate checkpoint");
                                candidateWriter = writer(command);
                                check(!candidateWriter.equals(baselineWriter), "Reused baseline writer");
                            }
                            case "remove" -> check(command.length == 1 && phase.equals("candidate"),
                                    "Unexpected removal checkpoint");
                            case "rollback" -> check(command.length == 1 && (phase.equals("candidate")
                                    || phase.equals("remove")), "Unexpected rollback checkpoint");
                            default -> throw new IllegalArgumentException("Invalid retained member command");
                        }

                        verifyMember(instance, uuid, port);
                        clients.awaitEmpty();
                        var cache = cacheManager.<Object, Object>getCache(cacheName);
                        check(cache != null && !cache.isClosed() && cache.getCacheManager() == cacheManager,
                                "Missing existing cache or wrong owner on member");
                        check(retained == null || cache == retained, "Retained cache proxy changed on member");
                        retained = cache;
                        check(cache instanceof ICache<?, ?>, "Unexpected native cache on member");
                        verifyConfiguration((ICache<?, ?>) cache);

                        if (next.equals("remove")) {
                            inspect(cache, args[1], args[2], baselineWriter, candidateWriter, false);
                            check(cache.remove("data-" + args[1]), "Failed to remove candidate data");
                        }
                        boolean missing = next.equals("remove") || phase.equals("remove");
                        String observation = inspect(cache, args[1], args[2], baselineWriter, candidateWriter, missing);
                        verifyMember(instance, uuid, port);
                        int connected = instance.getClientService().getConnectedClients().size();
                        check(connected == 0, "A client connected during a member checkpoint");
                        emit("phase=" + next + identity + observation + " clients=" + connected);
                        phase = next;
                    }
                } finally {
                    clients.close();
                }
            }
        } finally {
            instance.shutdown();
        }
    }

    private static Config config(String cluster) {
        var config = new Config().setClusterName(cluster).setLiteMember(false);
        config.setProperty("hazelcast.socket.bind.any", "false");
        config.setProperty("hazelcast.wait.seconds.before.join", "0");
        config.getJetConfig().setEnabled(false);
        var network = config.getNetworkConfig();
        network.setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface(LOOPBACK);
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        return config;
    }

    private static void verifyMember(HazelcastInstance instance, UUID uuid, int port) {
        var cluster = instance.getCluster();
        Member local = cluster.getLocalMember();
        check(instance.getLifecycleService().isRunning() && !local.isLiteMember()
                        && cluster.getMembers().equals(Set.of(local))
                        && local.getUuid().equals(uuid) && local.getAddress().getHost().equals(LOOPBACK)
                        && local.getAddress().getPort() == port
                        && Hazelcast.getAllHazelcastInstances().equals(Set.of(instance)),
                "Expected one live, non-lite fixture member");
    }

    private static void verifyConfiguration(ICache<?, ?> cache) {
        var config = cache.getConfiguration(CacheConfig.class);
        check(config.isStoreByValue() && config.getInMemoryFormat() == InMemoryFormat.BINARY
                        && !config.isReadThrough() && !config.isWriteThrough() && config.getCacheLoaderFactory() == null
                        && config.getCacheWriterFactory() == null
                        && config.getExpiryPolicyFactory().create() instanceof EternalExpiryPolicy,
                "Unexpected retained cache configuration on member");
    }

    private static String inspect(Cache<Object, Object> cache, String sequence, String challenge,
                                  String baselineWriter, String candidateWriter, boolean missing) throws Exception {
        Object data = cache.get("data-" + sequence);
        String dataDigest;
        if (missing) {
            check(data == null, "Candidate data is still present in negative control");
            dataDigest = "absent";
        } else {
            dataDigest = candidateWriter == null ? digest(data, sequence, challenge, baselineWriter, "A", 1)
                    : digest(data, sequence, challenge, candidateWriter, "B", 2);
        }
        String controlDigest = digest(cache.get("control-" + sequence), sequence, challenge, baselineWriter, "C", 1);
        var nativeCache = (ICache<?, ?>) cache;
        int size = nativeCache.size();
        check(size == (missing ? 1 : 2), "Unexpected retained entry count on member");
        // On this singleton every mutation is local. Exact totals plus both key digests
        // distinguish a read from a rewrite of the same value between checkpoints.
        var stats = nativeCache.getLocalCacheStatistics();
        long puts = stats.getCachePuts();
        long removals = stats.getCacheRemovals();
        check(puts == (candidateWriter == null ? 2 : 3) && removals == (missing ? 1 : 0)
                        && stats.getCacheEvictions() == 0,
                "Unexpected retained mutations: puts=" + puts + " removals=" + removals);
        return " size=" + size + " data=" + dataDigest + " control=" + controlDigest
                + " puts=" + puts + " removals=" + removals;
    }

    private static String digest(Object value, String sequence, String challenge, String writer,
                                 String kind, int revision) throws Exception {
        check(value instanceof CompactGenericRecord compact && compact.getSchema().getTypeName().equals("retained-upgrade-v1"),
                "Expected the explicit Compact type as a member GenericRecord");
        var record = (GenericRecord) value;
        check(record.getFieldNames().equals(FIELDS), "Unexpected Compact fields on the member");
        String actualSequence = record.getString("sequenceId");
        String actualWriter = record.getString("writerNonce");
        int actualRevision = record.getInt32("valueRevision");
        String text = record.getString("challengeText");
        String[] tags = record.getArrayOfString("recordTags");
        check(sequence.equals(actualSequence) && writer.equals(actualWriter) && revision == actualRevision
                        && (kind + ":" + challenge).equals(text) && Arrays.equals(tags, new String[]{sequence, kind}),
                "Wrong Compact field values on the member");
        String fields = String.join("\n", "retained-v1", actualSequence, actualWriter, Integer.toString(actualRevision),
                text, String.join("\n", tags), "");
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(fields.getBytes(StandardCharsets.UTF_8)));
    }

    private static String writer(String[] command) {
        check(command.length == 2 && command[1].matches("[A-Za-z0-9._-]{1,128}"), "Expected a writer run ID");
        return command[1];
    }

    private static void emit(String line) {
        System.out.println("RETAINED " + line);
        System.out.flush();
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static final class ClientDrain implements ClientListener, AutoCloseable {
        private final ClientService service;
        private final UUID listener;

        ClientDrain(HazelcastInstance instance) {
            service = instance.getClientService();
            listener = service.addClientListener(this);
        }

        synchronized void awaitEmpty() throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!service.getConnectedClients().isEmpty()) {
                long remaining = deadline - System.nanoTime();
                check(remaining > 0, "Client still connected after its phase");
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
        }

        @Override
        public void clientConnected(Client client) {
        }

        @Override
        public synchronized void clientDisconnected(Client client) {
            notifyAll();
        }

        @Override
        public void close() {
            service.removeClientListener(listener);
        }
    }
}
