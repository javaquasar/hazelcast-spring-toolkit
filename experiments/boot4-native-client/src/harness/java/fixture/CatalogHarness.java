package fixture;

import catalog.model.Book;
import catalog.model.BookCodec;
import com.hazelcast.client.Client;
import com.hazelcast.client.ClientListener;
import com.hazelcast.config.ClassFilter;
import com.hazelcast.config.Config;
import com.hazelcast.config.InMemoryFormat;
import com.hazelcast.config.JavaSerializationFilterConfig;
import com.hazelcast.config.MapConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.nio.serialization.HazelcastSerializationException;
import com.hazelcast.nio.serialization.genericrecord.GenericRecord;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;

/** Runs the catalog protocol against an isolated, harness-owned JVM member. */
public final class CatalogHarness {
    private static final long TEN_SECONDS = SECONDS.toNanos(10);
    private static final long JVM_STARTUP_BUDGET = SECONDS.toNanos(40);
    private static final long CHILD_BUDGET = SECONDS.toNanos(60);
    private static final long QUIET_WINDOW = SECONDS.toNanos(1);
    private static final String ISBN = "9780000000002";
    private static final String CONNECTED = "CONNECTED";
    private static final String OK = "CLIENT_OK";
    private static final String EOF = "EOF";
    private static final String EVENT_MISSING = "CATALOG_EVENT_MISSING";
    private static final String INDEX_MISSING = "CATALOG_INDEX_MISSING";
    private static final String INDEX_DRIFT = "CATALOG_INDEX_DRIFT";
    private static final Pattern DIAGNOSTIC = Pattern.compile(
            "(?:(?:Caused by: |Exception in thread \"main\" )?[\\w.$]+(?:Exception|Error): "
                    + "(CATALOG_[A-Z_]+)(?:[ :].*)?|(CATALOG_[A-Z_]+))");
    private static final String TOOLKIT = "io.github.javaquasar.hazelcast.toolkit.";
    private static final String SNAPSHOT = "(\\d+\\.\\d+\\.\\d+)-(?:SNAPSHOT|[0-9]{8}\\.[0-9]{6}-[0-9]+)\\.jar";
    private static final List<Origin> ORIGINS = List.of(
            new Origin("com.hazelcast.core.Hazelcast", "hazelcast-5\\.7\\.0\\.jar"),
            new Origin("org.springframework.boot.SpringApplication", "spring-boot-4\\.0\\.0\\.jar"),
            new Origin("org.springframework.context.ApplicationContext", "spring-context-7\\.0\\.1\\.jar"),
            new Origin("org.reflections.Reflections", "reflections-0\\.10\\.2\\.jar"),
            new Origin(TOOLKIT + "springboot4.config.HazelcastToolkitAutoConfiguration",
                    "hazelcast-toolkit-spring-boot4-" + SNAPSHOT),
            new Origin(TOOLKIT + "scan.api.ClassScanner", "hazelcast-toolkit-scan-api-" + SNAPSHOT),
            new Origin(TOOLKIT + "scan.reflections.ReflectionsClassScanner",
                    "hazelcast-toolkit-scan-reflections-" + SNAPSHOT));

    private CatalogHarness() {}

    public static void main(String[] args) {
        try {
            run(args);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            System.err.println("CATALOG_HARNESS_INTERRUPTED");
            System.exit(1);
        } catch (Exception failure) {
            // Child output and external exception messages are not evidence and may contain data.
            System.err.println(failure instanceof Failure ? failure.getMessage()
                    : "CATALOG_HARNESS_FAILED " + failure.getClass().getSimpleName());
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        require(Runtime.version().feature() == 17, "CATALOG_MEMBER_REQUIRES_JAVA_17");
        require(args.length == 4, "CATALOG_BAD_ARGUMENT_COUNT");
        String mode = args[0];
        String scenario = args[1];
        require(Set.of("jvm", "aot", "native").contains(mode), "CATALOG_BAD_MODE");
        require(Set.of("success", "missingCodec", "wrongMap", "missingIndex", "drift").contains(scenario),
                "CATALOG_BAD_CASE");
        require(!scenario.equals("missingIndex") || mode.equals("aot"), "CATALOG_MISSING_INDEX_REQUIRES_AOT");
        require(!scenario.equals("drift") || !mode.equals("jvm"), "CATALOG_DRIFT_REQUIRES_GENERATED_MODE");
        Path output = Path.of(args[3]);
        require(Files.notExists(output, NOFOLLOW_LINKS), "CATALOG_REPORT_PATH_NOT_NEW");

        var commands = command(mode, scenario, Path.of(args[2]));
        String nonce = UUID.randomUUID().toString();
        String cluster = "catalog-" + UUID.randomUUID();
        boolean missingCodec = scenario.equals("missingCodec");
        BookCodec codec = missingCodec ? null : new BookCodec("catalog:");
        System.out.println("CATALOG_START_MEMBER " + mode + " " + scenario);
        var member = Hazelcast.newHazelcastInstance(memberConfig(cluster, codec));
        int port;
        Exchange evidence;
        try {
            port = member.getCluster().getLocalMember().getAddress().getPort();
            require(port > 0, "CATALOG_MEMBER_PORT_NOT_ASSIGNED");
            commands.addAll(List.of(cluster, "127.0.0.1:" + port, nonce, ISBN));
            System.out.println("CATALOG_START_EXCHANGE");
            evidence = exchange(member, commands, mode, scenario, nonce, codec);
        } finally {
            boolean interrupted = Thread.interrupted();
            try {
                System.out.println("CATALOG_STOP_MEMBER");
                member.shutdown();
                require(!member.getLifecycleService().isRunning(), "CATALOG_MEMBER_STILL_RUNNING");
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        Files.writeString(output, String.format(Locale.ROOT,
                "{\"mode\":\"%s\",\"case\":\"%s\",\"nonce\":\"%s\",\"client\":\"%s\","
                        + "\"port\":%d,\"ready_ms\":%d,\"outcome\":\"pass\","
                        + "\"exit\":%d,\"diagnostic\":\"%s\",\"departed\":%b,\"callbacks\":%d}%n",
                mode, scenario, nonce, evidence.client(), port, evidence.readyMs(),
                evidence.exit(), evidence.diagnostic(), evidence.departed(), evidence.callbacks()),
                UTF_8, CREATE_NEW, WRITE);
    }

    private static List<String> command(String mode, String scenario, Path path) throws Exception {
        var command = new ArrayList<String>();
        if (mode.equals("native")) {
            require(Files.isRegularFile(path) && Files.isExecutable(path), "CATALOG_NATIVE_EXECUTABLE_MISSING");
            verifyOrigins(List.of());
            command.add(path.toAbsolutePath().toString());
        } else {
            List<String> lines = Files.readAllLines(path, UTF_8);
            require(lines.size() == 1 && !lines.get(0).isEmpty()
                    && lines.get(0).equals(lines.get(0).stripTrailing()), "CATALOG_BAD_CLASSPATH_FILE");
            var entries = new ArrayList<Path>();
            for (String part : lines.get(0).split(Pattern.quote(File.pathSeparator), -1)) {
                require(!part.isEmpty() && Path.of(part).isAbsolute(), "CATALOG_CLASSPATH_NOT_ABSOLUTE");
                entries.add(Path.of(part));
            }
            verifyOrigins(entries);
            String java = File.separatorChar == '\\' ? "java.exe" : "java";
            command.add(Path.of(System.getProperty("java.home"), "bin", java).toString());
            command.add("-Dspring.aot.enabled=" + mode.equals("aot"));
            if (scenario.equals("drift")) command.add("-Dhazelcast.toolkit.compact.base-package=other");
            command.addAll(List.of("-cp", lines.get(0), "catalog.CatalogClient"));
        }
        if (mode.equals("native") && scenario.equals("drift")) {
            command.add("-Dhazelcast.toolkit.compact.base-package=other");
        }
        return command;
    }

    private static void verifyOrigins(List<Path> childClasspath) throws Exception {
        String toolkitVersion = null;
        for (Origin origin : ORIGINS) {
            String reason = "CATALOG_DEPENDENCY_ORIGIN_MISMATCH " + origin.type();
            Class<?> type;
            try {
                type = Class.forName(origin.type(), false, CatalogHarness.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError unavailable) {
                throw new Failure(reason);
            }
            var source = type.getProtectionDomain().getCodeSource();
            require(source != null && source.getLocation() != null
                    && source.getLocation().getProtocol().equals("file"), reason);
            Path loaded = Path.of(source.getLocation().toURI());
            var archive = Pattern.compile(origin.archive()).matcher(loaded.getFileName().toString());
            require(Files.isRegularFile(loaded) && archive.matches(), reason);
            if (origin.type().startsWith(TOOLKIT)) {
                String version = archive.group(1);
                require(toolkitVersion == null || toolkitVersion.equals(version), "CATALOG_MIXED_TOOLKIT_VERSIONS");
                toolkitVersion = version;
            }

            if (!childClasspath.isEmpty()) {
                // Inspect explicit local entries only. Do not initialize classes or follow JAR Class-Path URLs.
                String classFile = origin.type().replace('.', '/') + ".class";
                Path expected = null;
                for (Path entry : childClasspath) {
                    if (containsClass(entry, classFile)) {
                        require(expected == null, reason);
                        expected = entry;
                    }
                }
                require(expected != null && Files.isSameFile(loaded, expected), reason);
            }
        }
    }

    private static boolean containsClass(Path entry, String classFile) throws IOException {
        if (Files.isDirectory(entry)) return Files.isRegularFile(entry.resolve(classFile));
        if (!Files.isRegularFile(entry)) return false;
        try (var jar = new JarFile(entry.toFile(), false, ZipFile.OPEN_READ, Runtime.version())) {
            return jar.getJarEntry(classFile) != null;
        }
    }

    private static Config memberConfig(String cluster, BookCodec codec) {
        var config = new Config().setClusterName(cluster);
        config.setProperty("hazelcast.shutdownhook.enabled", "false");
        config.setProperty("hazelcast.logging.type", "none");
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        config.setProperty("hazelcast.operation.thread.count", "3");
        config.setProperty("hazelcast.operation.generic.thread.count", "2");
        config.setProperty("hazelcast.operation.call.timeout.millis", "10000");
        config.getMetricsConfig().setEnabled(false);
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        network.getJoin().getAutoDetectionConfig().setEnabled(false);
        network.getJoin().getMulticastConfig().setEnabled(false);
        network.getJoin().getTcpIpConfig().setEnabled(false);
        for (String map : List.of("catalog-requests", "catalog-replies", "catalog-ready", "catalog-wrong-ready")) {
            config.addMapConfig(new MapConfig(map).setInMemoryFormat(InMemoryFormat.BINARY));
        }
        var compact = config.getSerializationConfig().getCompactSerializationConfig();
        compact.setZeroConfigFilter(new JavaSerializationFilterConfig()
                .setBlacklist(new ClassFilter().addClasses(Book.class.getName())));
        if (codec != null) compact.addSerializer(codec);
        return config;
    }

    private static Exchange exchange(HazelcastInstance member, List<String> command, String mode, String scenario,
                                     String nonce, BookCodec codec) throws Exception {
        var clients = member.getClientService();
        var trace = new ClientTrace();
        clients.addClientListener(trace);
        String startupFailure = switch (scenario) {
            case "missingIndex" -> INDEX_MISSING;
            case "drift" -> INDEX_DRIFT;
            default -> null;
        };
        try (var child = new Child(mode, nonce)) {
            if (startupFailure != null) {
                child.start(command);
                child.finish(false, startupFailure, null, child.started);
                require(trace.arrivals.poll(QUIET_WINDOW, NANOSECONDS) == null
                        && !trace.overflow && trace.departures.isEmpty() && clients.getConnectedClients().isEmpty(),
                        "CATALOG_UNEXPECTED_PRECONNECT_CLIENT");
                return new Exchange("", 0, child.process.exitValue(), startupFailure, false, 0);
            }

            IMap<String, Object> requests = member.getMap("catalog-requests");
            IMap<String, Book> replies = member.getMap("catalog-replies");
            boolean wrongMap = scenario.equals("wrongMap");
            IMap<String, String> ready = member.getMap(wrongMap ? "catalog-wrong-ready" : "catalog-ready");
            child.start(command);
            var connected = child.awaitConnection();
            UUID uuid = connected.client();
            require(uuid.equals(trace.arrivals.poll(remaining(child.startupDeadline(),
                    "CATALOG_CONNECT_DEADLINE"), NANOSECONDS)), "CATALOG_MEMBER_DID_NOT_OBSERVE_CLIENT");
            var live = clients.getConnectedClients();
            require(live.size() == 1 && live.iterator().next().getUuid().equals(uuid),
                    "CATALOG_MEMBER_CLIENT_MISMATCH");

            Object request = awaitRequest(requests, nonce, child.operationDeadline());
            Book reply = new Book(ISBN, "title:" + nonce);
            if (scenario.equals("missingCodec")) {
                require(request instanceof GenericRecord, "CATALOG_REQUEST_DID_NOT_REQUIRE_MEMBER_CODEC");
                expectMissingCodec(replies, nonce, reply, child.operationDeadline());
                System.err.println("CATALOG_MEMBER_CODEC_MISSING");
                child.finish(false, EVENT_MISSING, null, System.nanoTime());
            } else {
                require(new Book(ISBN, "lookup").equals(request), "CATALOG_BAD_REQUEST");
                require(codec.reads() > 0, "CATALOG_MEMBER_CODEC_READ_BYPASSED");
                long writeDeadline = child.operationDeadline();
                await(replies.setAsync(nonce, reply), writeDeadline);
                require(codec.writes() > 0, "CATALOG_MEMBER_CODEC_WRITE_BYPASSED");
                long readDeadline = child.operationDeadline();
                require(reply.equals(await(replies.getAsync(nonce), readDeadline)), "CATALOG_REPLY_NOT_AVAILABLE");

                long deliveryStarted = System.nanoTime();
                long deliveryDeadline = child.operationDeadline();
                await(ready.setAsync(nonce, "ready"), deliveryDeadline);
                child.finish(!wrongMap, wrongMap ? EVENT_MISSING : OK, uuid,
                        wrongMap ? System.nanoTime() : deliveryStarted + QUIET_WINDOW);
            }
            require(uuid.equals(trace.departures.poll(TEN_SECONDS, NANOSECONDS))
                    && !trace.overflow && trace.departures.isEmpty() && trace.arrivals.isEmpty()
                    && clients.getConnectedClients().isEmpty(), "CATALOG_MEMBER_DID_NOT_OBSERVE_DEPARTURE");
            String diagnostic = switch (scenario) {
                case "missingCodec" -> "CATALOG_MEMBER_CODEC_MISSING";
                case "wrongMap" -> EVENT_MISSING;
                default -> "";
            };
            return new Exchange(uuid.toString(), NANOSECONDS.toMillis(connected.at() - child.started),
                    child.process.exitValue(), diagnostic, true, child.callbacks);
        }
    }

    private static Object awaitRequest(IMap<String, Object> requests, String nonce, long deadline) throws Exception {
        for (;;) {
            Object value = await(requests.getAsync(nonce), deadline);
            if (value != null) return value;
            NANOSECONDS.sleep(Math.min(MILLISECONDS.toNanos(20), remaining(deadline, "CATALOG_REQUEST_MISSING")));
        }
    }

    private static void expectMissingCodec(IMap<String, Book> replies, String nonce, Book reply, long deadline)
            throws Exception {
        try {
            await(replies.setAsync(nonce, reply), deadline);
        } catch (ExecutionException | HazelcastSerializationException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof HazelcastSerializationException && cause.getMessage() != null
                        && cause.getMessage().startsWith("'" + Book.class.getName()
                        + "' cannot be serialized with zero configuration Compact serialization")) {
                    return;
                }
            }
            throw new Failure("CATALOG_UNEXPECTED_MEMBER_SERIALIZATION_FAILURE");
        }
        throw new Failure("CATALOG_MEMBER_UNEXPECTEDLY_SERIALIZED_BOOK");
    }

    private static <T> T await(CompletionStage<T> operation, long deadline) throws Exception {
        return operation.toCompletableFuture().get(remaining(deadline, "CATALOG_OPERATION_DEADLINE"), NANOSECONDS);
    }

    private static long remaining(long deadline, String reason) {
        long nanos = deadline - System.nanoTime();
        require(nanos > 0, reason);
        return nanos;
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new Failure(reason);
    }

    private static final class Failure extends IllegalStateException {
        Failure(String reason) {
            super(reason);
        }
    }

    private record Exchange(String client, long readyMs, int exit, String diagnostic, boolean departed, int callbacks) {}

    private record Origin(String type, String archive) {}

    private record Signal(String kind, UUID client, long at) {}

    private static final class ClientTrace implements ClientListener {
        final BlockingQueue<UUID> arrivals = new ArrayBlockingQueue<>(1);
        final BlockingQueue<UUID> departures = new ArrayBlockingQueue<>(1);
        volatile boolean overflow;

        @Override
        public void clientConnected(Client client) {
            if (!arrivals.offer(client.getUuid())) overflow = true;
        }

        @Override
        public void clientDisconnected(Client client) {
            if (!departures.offer(client.getUuid())) overflow = true;
        }
    }

    private static final class Child implements AutoCloseable {
        private final String mode;
        private final String nonce;
        private final BlockingQueue<Signal> output = new ArrayBlockingQueue<>(32);
        private final Thread hook = new Thread(this::reap, "catalog-child-reaper");
        private volatile boolean overflow;
        private Process process;
        private Thread reader;
        private boolean closing;
        private long started;
        private int callbacks;

        Child(String mode, String nonce) {
            this.mode = mode;
            this.nonce = nonce;
            Runtime.getRuntime().addShutdownHook(hook);
        }

        synchronized void start(List<String> command) throws IOException, InterruptedException {
            if (closing || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            started = System.nanoTime();
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            process.getOutputStream().close();
            reader = new Thread(this::readOutput, "catalog-child-output");
            reader.setDaemon(true);
            reader.start();
        }

        Signal awaitConnection() throws InterruptedException {
            long deadline = startupDeadline();
            var signal = output.poll(remaining(deadline, "CATALOG_CONNECT_DEADLINE"), NANOSECONDS);
            require(signal != null && signal.kind().equals(CONNECTED) && signal.at() - deadline <= 0,
                    "CATALOG_EXPECTED_CONNECTED");
            return signal;
        }

        long startupDeadline() {
            return started + (mode.equals("native") ? TEN_SECONDS : JVM_STARTUP_BUDGET);
        }

        long operationDeadline() {
            long now = System.nanoTime();
            long childTimeLeft = started + CHILD_BUDGET - now;
            require(childTimeLeft > 0, "CATALOG_CHILD_DEADLINE");
            return now + Math.min(TEN_SECONDS, childTimeLeft);
        }

        void finish(boolean success, String expected, UUID uuid, long earliest) throws InterruptedException {
            long deadline = started + CHILD_BUDGET;
            require(process.waitFor(remaining(deadline, "CATALOG_CHILD_DEADLINE"), NANOSECONDS),
                    "CATALOG_CHILD_DID_NOT_EXIT");
            NANOSECONDS.timedJoin(reader, remaining(deadline, "CATALOG_OUTPUT_DEADLINE"));
            require(!reader.isAlive() && !overflow, "CATALOG_CHILD_OUTPUT_INCOMPLETE");
            var tail = output.stream().filter(s -> !s.kind().equals(EOF)).toList();
            require((process.exitValue() == 0) == success, "CATALOG_WRONG_CHILD_EXIT");
            require(callbacks == (success ? 1 : 0), "CATALOG_WRONG_CALLBACK_COUNT");
            require(!tail.isEmpty() && (!success || tail.size() == 1)
                    && tail.stream().allMatch(s -> s.kind().equals(expected)
                    && (!success || uuid.equals(s.client())) && s.at() - earliest >= 0),
                    "CATALOG_WRONG_CHILD_OUTCOME_EXPECTED_" + expected);
        }

        private void readOutput() {
            try (var stream = process.inputReader(UTF_8)) {
                for (String line; (line = stream.readLine()) != null;) {
                    if (line.startsWith(CONNECTED) || line.startsWith(OK)) {
                        boolean connected = line.startsWith(CONNECTED);
                        String kind = connected ? CONNECTED : OK;
                        String prefix = (connected ? kind + " " + mode : kind) + " " + nonce + " ";
                        if (!connected && line.endsWith(" callbacks=1")) {
                            callbacks = 1;
                            line = line.substring(0, line.length() - " callbacks=1".length());
                        }
                        UUID uuid = line.startsWith(prefix) ? parseUuid(line.substring(prefix.length())) : null;
                        record(uuid == null ? "BAD_PROTOCOL" : kind, uuid);
                    } else {
                        var diagnostic = DIAGNOSTIC.matcher(line.strip());
                        if (diagnostic.matches()) {
                            record(diagnostic.group(1) != null ? diagnostic.group(1) : diagnostic.group(2), null);
                        } else if (line.contains("MissingReflectionRegistrationError")) {
                            System.err.println("CATALOG_MISSING_REFLECTION_HINT");
                        } else if (line.contains("MissingResourceRegistrationError")) {
                            System.err.println("CATALOG_MISSING_RESOURCE_HINT");
                        }
                    }
                }
            } catch (IOException failure) {
                record("OUTPUT_IO_ERROR", null);
            } finally {
                record(EOF, null);
            }
        }

        private void record(String kind, UUID uuid) {
            if (!output.offer(new Signal(kind, uuid, System.nanoTime()))) overflow = true;
        }

        private static UUID parseUuid(String text) {
            try {
                UUID uuid = UUID.fromString(text);
                return uuid.toString().equals(text) && !uuid.equals(new UUID(0, 0)) ? uuid : null;
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }

        private synchronized void reap() {
            closing = true;
            if (process == null || !process.isAlive()) return;
            process.destroyForcibly();
            long deadline = System.nanoTime() + TEN_SECONDS;
            boolean interrupted = false;
            try {
                while (process.isAlive()) {
                    try {
                        require(process.waitFor(remaining(deadline, "CATALOG_CHILD_REAP_DEADLINE"), NANOSECONDS),
                                "CATALOG_CHILD_SURVIVED_TERMINATION");
                    } catch (InterruptedException caught) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }

        @Override
        public void close() {
            reap();
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException shuttingDown) {
                // The JVM has already begun running the same guarded cleanup.
            }
        }
    }
}
