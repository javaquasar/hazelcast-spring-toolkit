# Traced lookup experiment

This standalone Java 17 project compiles the application's
[BookLookup](../../example-spring-boot3/samples/traced-reads/java/sample/tracing/BookLookup.java)
directly. It is not a toolkit module. No collector, running cluster,
Docker, credentials or application changes are required.

## Run

From the repository root with Python 3.10+ and the Gradle wrapper:

```bash
set -euo pipefail
out=$(mktemp -d)
python3 -B -m unittest discover -s experiments/lookup-jmh -p 'test_*.py'
python3 -B experiments/lookup-jmh/measure.py smoke "$out/smoke"
# On an idle host, supply the observed machine and load before running full.
export LOOKUP_CPU="$(lscpu | grep 'Model name')"
export LOOKUP_MEMORY="$(free -h | grep Mem)"
export LOOKUP_LOAD="$(uptime)"
python3 -B experiments/lookup-jmh/measure.py full "$out/full"
```

On Windows use `python` and set the three environment variables in
PowerShell. Use a fresh destination every time. Keep both raw JMH JSON
files and `summary.json` together. Only a successful exit and a complete
summary count. The base Git SHA alone does not identify a dirty checkout:
compare the source digest as well. A run checks the checkout and resolved
dependency graph between suites. The summary records the JVM, flags,
host, fork means, standard deviation across forks, mean normalized
allocation and measured operations. Raw files include per-iteration
samples and JMH confidence estimates. Remove host paths before sharing.

| Profile | Forks per case | Warmup | Measurement | Use |
|---|---:|---|---|---|
| smoke | 1 | 1 x 200 ms | 1 x 200 ms | Discovery, setup, cleanup and evidence only |
| full | 5 | 5 x 1 s | 8 x 1 s | Local baseline on an otherwise idle machine |

One JMH caller, average time, 512 MiB fixed heap, G1, JMH 1.37, Boot
3.5.7 platform, Hazelcast 5.7.0 and OpenTelemetry 1.49.0. The runner
uses `-prof sample.tracing.OperationCount -prof gc` in that order.
JMH stops profilers in reverse order. The worker and member must still
be alive at the final allocation snapshot. Do not remove the count
profiler: it checks member reads against JMH invocations including
warmup and closes resources after the snapshot.

## Interpretation

- **Local (16):** two keys (hit and miss), inline completion or a
  separate completer after registration, plain, always-off sampling,
  recording or synchronous non-retaining export. Plain also represents
  disabled wiring. The async handoff includes scheduling.
- **Loopback (6):** the same two outcomes over a real client connection
  to one isolated member. Compare a bounded direct async read, a plain
  worker lookup and a recording lookup. Retries that never reach the
  member cannot be identified from the member's read count.
- Trial controls check both results, read counts, context and exporter
  behavior outside the timed lookup. The benchmark returns the value to
  JMH. Unexpected timeouts, rejections and cleanup failures fail the run.

Compare rows within a suite, never subtract the two suites. Allocation
is process-wide, not attributed to the tracing code. Do not make a
timing threshold out of a smoke run. See the [decision criteria](../../docs/plan-0.42.0.md#execution-and-decision)
and [performance notes](../../docs/performance.md).
