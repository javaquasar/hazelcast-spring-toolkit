package sample.books;

import com.hazelcast.client.HazelcastClientOfflineException;
import sample.catalog.TenantKey;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;

/** The caller supplies the authorized tenant and the remaining request budget. */
public final class TenantRead {
    public sealed interface Result {}
    public record Found(String title) implements Result {}
    public record Missing() implements Result {}
    public record Offline(HazelcastClientOfflineException cause) implements Result {}
    public record Expired(TimeoutException cause) implements Result {}
    public record Busy(RejectedExecutionException cause) implements Result {}

    @FunctionalInterface
    interface Lookup {
        Optional<String> find(String key, Duration remaining) throws InterruptedException, TimeoutException;
    }

    private final Lookup lookup;

    public TenantRead(BoundedBookRead reader) {
        this(reader::find);
    }

    TenantRead(Lookup lookup) {
        this.lookup = lookup;
    }

    public Result find(String tenant, String id, Duration remaining) throws InterruptedException {
        try {
            return lookup.find(TenantKey.of(tenant, id), remaining)
                    .<Result>map(Found::new).orElseGet(Missing::new);
        } catch (HazelcastClientOfflineException ex) {
            return new Offline(ex);
        } catch (TimeoutException ex) {
            return new Expired(ex);
        } catch (RejectedExecutionException ex) {
            return new Busy(ex);
        }
    }
}
