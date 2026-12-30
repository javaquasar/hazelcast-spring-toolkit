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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private final Set<Socket> sockets = new HashSet<>();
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

    synchronized void block() {
        open = false;
        sockets.forEach(this::closeSocket);
        sockets.clear();
    }

    synchronized void reopen() {
        if (closed) {
            throw new IllegalStateException("Relay is closed");
        }
        open = true;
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
        sockets.add(downstream);
        sockets.add(upstream);
        opened++;
        threads.execute(() -> pump(downstream, upstream));
        threads.execute(() -> pump(upstream, downstream));
    }

    private void pump(Socket from, Socket to) {
        try {
            from.getInputStream().transferTo(to.getOutputStream());
        } catch (IOException ignored) {
            // Either peer or the gate can close a live stream.
        } finally {
            synchronized (this) {
                if (sockets.remove(from)) {
                    sockets.remove(to);
                    closeSocket(from);
                    closeSocket(to);
                }
            }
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
            block();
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
        if (!failures.isEmpty()) {
            var failure = new UncheckedIOException("Loopback relay failed", failures.get(0));
            failures.stream().skip(1).forEach(failure::addSuppressed);
            throw failure;
        }
    }
}
