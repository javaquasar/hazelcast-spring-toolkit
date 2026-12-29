package sample.tracing;

import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.IterationParams;
import org.openjdk.jmh.profile.InternalProfiler;
import org.openjdk.jmh.results.AggregationPolicy;
import org.openjdk.jmh.results.IterationResult;
import org.openjdk.jmh.results.Result;
import org.openjdk.jmh.results.ScalarResult;

import java.util.Collection;
import java.util.List;
import java.util.function.LongSupplier;

/** Read JMH's own count after each iteration, outside the timed lookup. */
public final class OperationCount implements InternalProfiler {
    // One caller per fork. JMH stops profilers in reverse registration order:
    // keep the worker and cluster alive until the GC snapshot has been taken.
    private static volatile LongSupplier reads;
    private static volatile AutoCloseable cleanup;
    private static volatile boolean active;
    private long operations;

    static void track(LongSupplier count) {
        long start = count.getAsLong();
        reads = () -> count.getAsLong() - start;
    }

    static void finish(AutoCloseable resources) throws Exception {
        if (active) cleanup = resources;
        else resources.close();
    }

    @Override public String getDescription() {
        return "Completed lookup operations";
    }

    @Override public void beforeIteration(BenchmarkParams benchmark, IterationParams iteration) {
        active = true;
    }

    @Override public Collection<? extends Result> afterIteration(
            BenchmarkParams benchmark, IterationParams iteration, IterationResult result) {
        operations += result.getMetadata().getAllOps();
        try {
            if (reads != null && reads.getAsLong() != operations) {
                throw new IllegalStateException("Expected one member read per JMH invocation");
            }
            return List.of(new ScalarResult("lookup.ops", result.getMetadata().getMeasuredOps(),
                    "ops", AggregationPolicy.SUM));
        } finally {
            active = false;
            if (cleanup != null) {
                try {
                    cleanup.close();
                } catch (Exception e) {
                    throw new IllegalStateException("Trial cleanup failed", e);
                } finally {
                    cleanup = null;
                    reads = null;
                }
            }
        }
    }
}
