package probe;

import com.hazelcast.core.EntryEvent;
import com.hazelcast.map.listener.EntryAddedListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import java.util.concurrent.LinkedBlockingQueue;

@HzIMapListener(map = "events", includeValue = true)
public final class Events implements EntryAddedListener<String, String> {
    final LinkedBlockingQueue<String> seen = new LinkedBlockingQueue<>();

    @Override
    public void entryAdded(EntryEvent<String, String> event) {
        seen.add(event.getKey() + ":" + event.getValue());
    }
}
