package sample.tracing;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.config.Config;
import com.hazelcast.config.MapConfig;
import com.hazelcast.config.MapStoreConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static java.util.concurrent.TimeUnit.SECONDS;
import static sample.tracing.LookupControls.*;

@State(Scope.Thread)
@Fork(value = 5, jvmArgsAppend = {"-Xms512m", "-Xmx512m", "-XX:+UseG1GC"})
@Threads(1)
public class LoopbackLookup {
    private static final String MAP = "books";
    private static final String LOOPBACK = "127.0.0.1";
    private static final String LOGGING_TYPE = "hazelcast.logging.type";

    @Param({"hit", "miss"}) public String result;
    @Param({"direct", "plain", "recording"}) public String mode;

    private Trial trial;
    private Function<String, CompletionStage<String>> read;
    private BookLookup lookup;
    private String key;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        key = key(result);
        trial = Trial.start(resources -> {
            // Hazelcast's bootstrap logger runs before the member logging config is available.
            String previous = System.setProperty(LOGGING_TYPE, "none");
            resources.add(() -> {
                if (previous == null) System.clearProperty(LOGGING_TYPE);
                else System.setProperty(LOGGING_TYPE, previous);
            });
            String cluster = "lookup-jmh-" + UUID.randomUUID();
            var member = start(resources, "member", () -> Hazelcast.newHazelcastInstance(memberConfig(cluster)));
            var memberMap = bounded("member-map", () -> member.<String, String>getMap(MAP), unused -> {});
            await(memberMap.setAsync(HIT, TITLE));
            var address = member.getCluster().getLocalMember().getAddress();
            check(LOOPBACK.equals(address.getHost()) && address.getPort() > 0, "Member is not bound to loopback");

            var client = start(resources, "client", () -> HazelcastClient.newHazelcastClient(
                    clientConfig(cluster, address.getPort())));
            check(client.getCluster().getMembers().size() == 1
                    && client.getCluster().getMembers().iterator().next().getAddress().equals(address),
                    "Client did not connect to the isolated member");
            var map = bounded("client-map", () -> client.<String, String>getMap(MAP), unused -> {});
            read = map::getAsync;
            var worker = "direct".equals(mode) ? null : resources.worker("lookup-worker");
            verify(mode, worker, (id, observed) -> read.apply(id), null,
                    () -> memberMap.getLocalMapStats().getGetOperationCount());
            lookup = worker == null ? null : LookupControls.lookup(worker, read, resources.provider(mode, null));
            result(HIT, find(HIT));
            result(MISS, find(MISS));
            if (worker != null) idle(worker);
            OperationCount.track(() -> memberMap.getLocalMapStats().getGetOperationCount());
            resources.add(() -> check(client.getLifecycleService().isRunning(), "Client disconnected during trial"));
        });
    }

    @Benchmark
    public Optional<String> lookup() throws Exception {
        return find(key);
    }

    @TearDown(Level.Trial)
    public void tearDown() throws Exception {
        trial.finish();
    }

    private Optional<String> find(String id) throws Exception {
        return lookup == null ? direct(read, id) : lookup.find(id, BUDGET);
    }

    private static Config memberConfig(String cluster) {
        var config = new Config().setClusterName(cluster);
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.setProperty(LOGGING_TYPE, "none");
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        config.setProperty("hazelcast.shutdownhook.enabled", "false");
        config.setProperty("hazelcast.wait.seconds.before.join", "0");
        config.setProperty("hazelcast.operation.thread.count", "2");
        config.setProperty("hazelcast.operation.generic.thread.count", "2");
        config.getJetConfig().setEnabled(false);
        config.addMapConfig(new MapConfig(MAP).setTimeToLiveSeconds(0).setMaxIdleSeconds(0)
                .setMapStoreConfig(new MapStoreConfig().setEnabled(false)));
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface(LOOPBACK);
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
        return config;
    }

    private static ClientConfig clientConfig(String cluster, int port) {
        var config = new ClientConfig().setClusterName(cluster);
        config.setProperty(LOGGING_TYPE, "none");
        config.setProperty("hazelcast.client.invocation.timeout.seconds", Long.toString(BUDGET.toSeconds()));
        var network = config.getNetworkConfig().setConnectionTimeout(1_000).setRedoOperation(false)
                .addAddress(LOOPBACK + ":" + port);
        network.getAutoDetectionConfig().setEnabled(false);
        config.getConnectionStrategyConfig().setReconnectMode(ReconnectMode.OFF)
                .getConnectionRetryConfig().setClusterConnectTimeoutMillis(BUDGET.toMillis());
        return config;
    }

    private static HazelcastInstance start(Trial resources, String name, Supplier<HazelcastInstance> action)
            throws Exception {
        var instance = bounded(name + "-start", action, late -> late.getLifecycleService().terminate());
        resources.add(() -> bounded(name + "-stop", () -> {
            instance.shutdown();
            check(!instance.getLifecycleService().isRunning(), "Hazelcast " + name + " did not stop");
            return null;
        }, unused -> {}));
        return instance;
    }

    private static <T> T bounded(String name, Supplier<T> action, Consumer<T> abandoned) throws Exception {
        var done = new CompletableFuture<T>();
        launch(name, () -> {
            try {
                T result = action.get();
                if (!done.complete(result)) abandoned.accept(result);
            } catch (Throwable failure) {
                done.completeExceptionally(failure);
            }
        });
        try {
            return done.get(30, SECONDS);
        } catch (TimeoutException | InterruptedException failure) {
            // A startup that wins the race after the caller gives up still needs to release its instance.
            if (!done.completeExceptionally(failure)) {
                done.thenAccept(result -> launch(name + "-abandoned", () -> abandoned.accept(result)));
            }
            throw failure;
        }
    }

    private static void launch(String name, Runnable action) {
        var thread = new Thread(action, "lookup-" + name);
        thread.setDaemon(true);
        thread.start();
    }
}
