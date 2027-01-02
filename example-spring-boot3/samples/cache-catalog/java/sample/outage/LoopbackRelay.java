package sample.outage;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.cluster.Address;
import com.hazelcast.spi.discovery.DiscoveryNode;
import com.hazelcast.spi.discovery.SimpleDiscoveryNode;
import com.hazelcast.spi.discovery.integration.DiscoveryService;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Test-only TCP gate. All gate changes and socket registration share one lock. */
final class LoopbackRelay implements AutoCloseable {
    private static final String LOOPBACK = "127.0.0.1";

    private final ServerSocket listener;
    private final InetSocketAddress target;
    private final ExecutorService threads = Executors.newCachedThreadPool(task -> {
        var thread = new Thread(task, "cache-catalog-relay");
        thread.setDaemon(true);
        return thread;
    });
    private record Pair(long id, Socket downstream, Socket upstream) {}
    private final Map<Long, Pair> active = new LinkedHashMap<>();
    private final List<String> timeline = new ArrayList<>();
    private final long start = System.nanoTime();
    private final List<IOException> failures = new ArrayList<>();
    private boolean open = true;
    private boolean closed;
    private long opened;
    private long rejected;

    LoopbackRelay(int targetPort) throws IOException {
        if (targetPort <= 0 || targetPort > 65535) {
            throw new IllegalArgumentException("Expected a bound target port: " + targetPort);
        }
        target = new InetSocketAddress(LOOPBACK, targetPort);
        listener = new ServerSocket(0, 50, target.getAddress());
        threads.execute(this::accept);
    }

    String address() {
        return LOOPBACK + ":" + listener.getLocalPort();
    }

    void route(ClientConfig client) {
        var privateAddress = new Address(target);
        var publicAddress = new Address(new InetSocketAddress(LOOPBACK, listener.getLocalPort()));
        // A fixed translation, not network discovery: reconnect can use learned member addresses.
        client.setProperty("hazelcast.discovery.enabled", "true");
        client.setProperty("hazelcast.discovery.public.ip.enabled", "true");
        var network = client.getNetworkConfig().setSmartRouting(false).setAddresses(List.of());
        network.getAutoDetectionConfig().setEnabled(false);
        network.getDiscoveryConfig().setDiscoveryServiceProvider(settings -> new DiscoveryService() {
            @Override
            public Iterable<DiscoveryNode> discoverNodes() {
                return List.of(new SimpleDiscoveryNode(privateAddress, publicAddress));
            }

            @Override
            public Map<String, String> discoverLocalMetadata() {
                return Map.of();
            }

            @Override
            public void start() {
            }

            @Override
            public void destroy() {
            }
        });
    }

    synchronized void block(long original) {
        if (!open || !active.containsKey(original)) {
            throw new AssertionError("inconclusive: original reader lost before block: " + original);
        }
        block();
    }

    synchronized void block() {
        open = false;
        trace("BLOCK");
        List.copyOf(active.values()).forEach(pair -> finish(pair, "BLOCK"));
    }

    synchronized void reopen() {
        if (closed) {
            throw new IllegalStateException("Relay is closed");
        }
        open = true;
        trace("REOPEN");
    }

    synchronized void trace(String event) {
        timeline.add("seq=" + (timeline.size() + 1) + " ns=" + (System.nanoTime() - start) + " " + event);
    }

    synchronized List<String> history() {
        return List.copyOf(timeline);
    }

    synchronized long checkpoint(String phase, InetSocketAddress reader) {
        if (!open || active.size() != 1) {
            throw new AssertionError("inconclusive: " + phase + " active pairs=" + active.keySet());
        }
        var pair = active.values().iterator().next();
        if (!pair.upstream().getLocalSocketAddress().equals(reader)) {
            throw new AssertionError("inconclusive: reader endpoint " + reader + " does not own pair " + pair.id());
        }
        trace(phase + " " + pair.id() + " " + reader.getPort());
        return pair.id();
    }

    synchronized boolean hasDownstream(int port) {
        return active.values().stream().anyMatch(pair -> pair.downstream().getPort() == port);
    }

    synchronized long openedConnections() {
        return opened;
    }

    synchronized long rejectedConnections() {
        return rejected;
    }

    synchronized boolean awaitRejectionAfter(long previous, long timeout, TimeUnit unit)
            throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        long remaining;
        while (!closed && rejected <= previous && (remaining = deadline - System.nanoTime()) > 0) {
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        return rejected > previous;
    }

    private void accept() {
        try {
            while (true) {
                attach(listener.accept());
            }
        } catch (IOException failure) {
            synchronized (this) {
                if (!closed) {
                    failures.add(failure);
                }
            }
        }
    }

    private synchronized void attach(Socket downstream) {
        if (!open) {
            rejected++;
            trace("REJECT " + downstream.getPort());
            closeSocket(downstream);
            notifyAll();
            return;
        }
        var upstream = new Socket();
        try {
            upstream.connect(target, 1_000);
            upstream.setTcpNoDelay(true);
            downstream.setTcpNoDelay(true);
        } catch (IOException failure) {
            failures.add(failure);
            closeSocket(downstream);
            closeSocket(upstream);
            return;
        }
        var pair = new Pair(++opened, downstream, upstream);
        active.put(pair.id(), pair);
        trace("OPEN " + pair.id() + " " + downstream.getPort() + " " + upstream.getLocalPort());
        threads.execute(() -> pump(pair, downstream, upstream));
        threads.execute(() -> pump(pair, upstream, downstream));
    }

    private void pump(Pair pair, Socket from, Socket to) {
        String reason = "EOF";
        try {
            from.getInputStream().transferTo(to.getOutputStream());
        } catch (IOException ignored) {
            reason = "ERROR";
        } finally {
            finish(pair, reason);
        }
    }

    private synchronized void finish(Pair pair, String reason) {
        if (active.remove(pair.id()) != null) {
            trace("CLOSE " + pair.id() + " " + reason);
            closeSocket(pair.downstream());
            closeSocket(pair.upstream());
        }
    }

    private void closeSocket(Socket socket) {
        try {
            socket.close();
        } catch (IOException failure) {
            failures.add(failure);
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            open = false;
            List.copyOf(active.values()).forEach(pair -> finish(pair, "TEARDOWN"));
            notifyAll();
            try {
                listener.close();
            } catch (IOException failure) {
                failures.add(failure);
            }
        }
        threads.shutdownNow();
        try {
            if (!threads.awaitTermination(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Loopback relay threads did not terminate");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while closing loopback relay", failure);
        }
        trace("CLOSED");
        if (!failures.isEmpty()) {
            var failure = new UncheckedIOException("Loopback relay failed", failures.get(0));
            failures.stream().skip(1).forEach(failure::addSuppressed);
            throw failure;
        }
    }
}
