package sample.tracing;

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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Function;

import static sample.tracing.LookupControls.*;

@State(Scope.Thread)
@Fork(value = 5, jvmArgsAppend = {"-Xms512m", "-Xmx512m", "-XX:+UseG1GC"})
@Threads(1)
public class LocalLookup {
    @Param({"hit", "miss"}) public String result;
    @Param({"plain", "unsampled", "recording", "export"}) public String mode;
    @Param({"inline", "async"}) public String completion;

    private Trial trial;
    private BookLookup lookup;
    private String key;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        key = key(result);
        trial = Trial.start(resources -> {
            var worker = resources.worker("lookup-worker");
            var completer = switch (completion) {
                case "inline" -> null;
                case "async" -> resources.worker("lookup-completer");
                default -> throw new IllegalArgumentException("Unknown completion: " + completion);
            };
            Function<String, CompletionStage<String>> read = completer == null
                    ? id -> CompletableFuture.completedFuture(value(id))
                    : id -> new DeferredRead(completer, value(id));
            verify(mode, worker, completer == null ? (id, observed) -> read.apply(id)
                    : (id, observed) -> new DeferredRead(completer, value(id)) {
                        @Override public CompletableFuture<String> whenComplete(
                                BiConsumer<? super String, ? super Throwable> callback) {
                            return super.whenComplete((value, failure) -> {
                                observed.callbackThread = Thread.currentThread();
                                observed.callbackCount++;
                                callback.accept(value, failure);
                            });
                        }
                    }, completer, null);
            lookup = LookupControls.lookup(worker, read, resources.provider(mode, null));
            result(HIT, lookup.find(HIT, BUDGET));
            result(MISS, lookup.find(MISS, BUDGET));
            idle(worker);
            if (completer != null) idle(completer);
        });
    }

    @Benchmark
    public Optional<String> lookup() throws Exception {
        return lookup.find(key, BUDGET);
    }

    @TearDown(Level.Trial)
    public void tearDown() throws Exception {
        trial.finish();
    }

    private static String value(String id) {
        return HIT.equals(id) ? TITLE : null;
    }

    private static class DeferredRead extends CompletableFuture<String> implements Runnable {
        private final Executor completer;
        private final String value;

        DeferredRead(Executor completer, String value) {
            this.completer = completer;
            this.value = value;
        }

        @Override public CompletableFuture<String> whenComplete(BiConsumer<? super String, ? super Throwable> callback) {
            // Only make the future eligible to complete after BookLookup's callback is registered.
            var stage = super.whenComplete(callback);
            completer.execute(this);
            return stage;
        }

        @Override public void run() {
            complete(value);
        }
    }
}
