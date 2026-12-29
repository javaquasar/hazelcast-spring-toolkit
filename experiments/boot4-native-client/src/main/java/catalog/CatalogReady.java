package catalog;

import com.hazelcast.core.EntryEvent;
import com.hazelcast.map.listener.EntryAddedListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;

@HzIMapListener(map = CatalogReady.MAP, includeValue = true)
public final class CatalogReady implements EntryAddedListener<String, String> {
    static final String MAP = "catalog-ready";

    private final ArrayBlockingQueue<Boolean> events = new ArrayBlockingQueue<>(2);
    private volatile String nonce;
    private final AtomicInteger callbacks = new AtomicInteger();

    int callbacks() {
        return callbacks.get();
    }

    void expect(String nonce) {
        this.nonce = nonce;
    }

    Boolean poll(long seconds) throws InterruptedException {
        return events.poll(seconds, SECONDS);
    }

    @Override
    public void entryAdded(EntryEvent<String, String> event) {
        String expected = nonce;
        if (expected != null && expected.equals(event.getKey())) {
            callbacks.incrementAndGet();
            events.offer("ready".equals(event.getValue()));
        }
    }
}
