package probe;

import com.hazelcast.config.Config;
import com.hazelcast.config.InMemoryFormat;
import com.hazelcast.config.MapConfig;
import com.hazelcast.core.Hazelcast;
import probe.model.Letter;
import probe.model.LetterCodec;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

import static java.util.concurrent.TimeUnit.SECONDS;
import static probe.ClientApp.check;

/** Parent owns the loopback member. Child stdout/stdin are the readiness barrier, not the tested map. */
public final class Harness {
    private static final Map<String, String> FAILURES = Map.of(
            "omitCompact", "Missing generated Letter registration",
            "omitListener", "Missing listener event",
            "drift", "Compact index does not match configured roots or profiles",
            "stalled", "STALL ");

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        check(Runtime.version().feature() == 17, "Expected Java 17 member");
        String token = UUID.randomUUID().toString();
        String cluster = "probe-" + token;
        var cfg = new Config().setClusterName(cluster);
        cfg.setProperty("hazelcast.shutdownhook.enabled", "false");
        cfg.setProperty("hazelcast.socket.server.bind.any", "false");
        cfg.setProperty("hazelcast.operation.thread.count", "3");
        cfg.setProperty("hazelcast.operation.generic.thread.count", "2");
        cfg.addMapConfig(new MapConfig("letters").setInMemoryFormat(InMemoryFormat.BINARY));
        var network = cfg.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        network.getJoin().getAutoDetectionConfig().setEnabled(false);
        network.getJoin().getMulticastConfig().setEnabled(false);
        network.getJoin().getTcpIpConfig().setEnabled(false);
        var codec = new LetterCodec("wire:");
        ClientApp.denyFallback(cfg.getSerializationConfig());
        cfg.getSerializationConfig().getCompactSerializationConfig().addSerializer(codec);

        var member = Hazelcast.newHazelcastInstance(cfg);
        try {
            var commands = new ArrayList<String>();
            boolean plain = mode.equals("plain");
            if (mode.equals("plain") || mode.equals("native")) {
                commands.add(Path.of(args[1]).toAbsolutePath().toString());
            } else {
                commands.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
                commands.add("-Dspring.aot.enabled=" + mode.equals("aot"));
                if (args.length > 1 && !args[1].equals("omitListener")) {
                    commands.add(args[1].equals("drift") ? "-Dhazelcast.toolkit.compact.base-package=other"
                            : "-Dprobe." + args[1] + "=true");
                }
                commands.addAll(List.of("-cp", System.getProperty("java.class.path"), ClientApp.class.getName()));
            }
            String address = "127.0.0.1:" + member.getCluster().getLocalMember().getAddress().getPort();
            System.out.println("ENDPOINT=" + address);
            commands.addAll(List.of(cluster, address, token));
            if (mode.equals("native")) commands.add("native");
            long started = System.nanoTime();
            var process = new java.util.concurrent.CompletableFuture<Process>();
            var reaper = new Thread(() -> {
                var running = process.join();
                if (running != null) running.destroyForcibly().onExit().join();
            }, "probe-reaper");
            var signals = new LinkedBlockingQueue<String>();
            String expected = mode.equals("aot") && args.length > 1 ? FAILURES.get(args[1]) : null;
            Runtime.getRuntime().addShutdownHook(reaper);
            try {
                var child = new ProcessBuilder(commands).redirectErrorStream(true).start();
                process.complete(child);
                var reader = new Thread(() -> forward(child.inputReader(), signals, expected), "probe-output");
                reader.setDaemon(true);
                reader.start();
                String ready = signals.poll(30, SECONDS);
                if (expected != null && !args[1].equals("omitListener")) {
                    check("REJECTED".equals(ready), "Missing expected failure: " + expected);
                    if (args[1].equals("stalled")) {
                        check(!child.waitFor(1, SECONDS), "Child should be stalled");
                    } else {
                        check(child.waitFor(10, SECONDS) && child.exitValue() != 0, "Startup did not fail");
                    }
                    System.out.println("EXPECTED_FAILURE " + expected);
                    return;
                }
                check(ready != null && ready.startsWith("READY " + token + " "), "Client not ready: " + ready);
                var clients = member.getClientService().getConnectedClients();
                check(clients.size() == 1 && ready.endsWith(" " + clients.iterator().next().getUuid()),
                        "Unexpected client identity");
                System.out.println("READY_MS=" + (System.nanoTime() - started) / 1_000_000);
                if (plain) {
                    check(token.equals(member.getMap("control").get("request")), "Wrong string on member");
                } else {
                    var letters = member.<String, Letter>getMap("letters");
                    check(new Letter(token).equals(letters.get("request")), "Wrong Compact request");
                    letters.set("reply", new Letter("answer:" + token));
                    check(codec.reads.get() > 0 && codec.writes.get() > 0, "Member codec bypassed");
                    member.getMap("events").put(token, "event");
                    if (args.length > 1 && args[1].equals("omitListener")) {
                        member.getMap("other-events").put(token, "control");
                    }
                }
                var writer = child.outputWriter();
                writer.write("reply:" + token + "\n");
                writer.flush();
                if (expected != null) {
                    check("REJECTED".equals(signals.poll(25, SECONDS)), "Missing expected failure: " + expected);
                    check(child.waitFor(10, SECONDS) && child.exitValue() != 0, "Unexpected child success");
                    System.out.println("EXPECTED_FAILURE " + expected);
                    return;
                }
                check(ready.replace("READY ", "CLIENT_OK ").equals(signals.poll(25, SECONDS)), "Client proof missing");
                check(child.waitFor(10, SECONDS) && child.exitValue() == 0, "Child shutdown failed");
                long limit = System.nanoTime() + SECONDS.toNanos(10);
                while (!member.getClientService().getConnectedClients().isEmpty()) {
                    check(System.nanoTime() < limit, "Client did not disconnect");
                    Thread.sleep(50);
                }
            } finally {
                process.complete(null);
                var child = process.join();
                if (child != null && child.isAlive()) {
                    child.destroyForcibly();
                    check(child.waitFor(10, SECONDS), "Child survived termination");
                }
                Runtime.getRuntime().removeShutdownHook(reaper);
            }
        } finally {
            member.shutdown();
        }
        System.out.println("MEMBER_OK " + mode + " " + token);
    }

    private static void forward(BufferedReader reader, LinkedBlockingQueue<String> signals, String expected) {
        try (reader) {
            for (String line; (line = reader.readLine()) != null;) {
                System.out.println(line);
                if (expected != null && line.contains(expected)) signals.add("REJECTED");
                if (line.startsWith("READY ") || line.startsWith("CLIENT_OK ")) signals.add(line);
            }
        } catch (IOException failure) {
            System.err.println(failure.getMessage());
        } finally {
            signals.add("EOF");
        }
    }
}
