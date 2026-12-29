# Give a book lookup one caller deadline

A request for a book title can fail even while the shared Hazelcast
client is healthy enough to reconnect. The caller needs to distinguish
a missing title from an unavailable service. This Java 17 sample uses
a plain map without a loader, near cache or access-based expiration.
It is test-only application code, not part of a starter or a published JAR.

## Run

From the repository root, with Java 17:

```bash
./gradlew :toolkit-spring-boot3:test --tests 'sample.books.BoundedBookReadTest' --tests '*OperationBudgetIntegrationTest' --rerun
```

On Windows use `./gradlew.bat`. The Spring test looks up "Dune" on a
controlled client. The outage tests start isolated loopback members and
clients, stop a member and check a fresh title after reconnect. The tests
also check shutdown during an outage. No external Hazelcast instance is
required.

## Wire the lookup

The [configuration](java/sample/books/BookLookupConfiguration.java)
expects an existing, qualified `booksClient` bean. Import the configuration
explicitly in an application with the sample sources on its classpath.
It owns the two submission threads, not the client. A single shared
[reader](java/sample/books/BoundedBookRead.java) admits eight requests
including calls queued for submission and provider stages still pending.
Call the reader from an interruptible request thread, never the submission
pool or a Hazelcast callback. For example, on a populated `book-titles`
map with string keys and titles:

```java
Optional<String> title = lookup.find("isbn-1", Duration.ofMillis(250));
```

For a read that is safe to repeat and may observe a different value:

```java
Optional<String> title = lookup.find("isbn-1", Duration.ofMillis(250),
        BoundedBookRead.Policy.RETRY_OFFLINE_ONCE);
```

These are alternatives, not sequential calls. Both declare
`InterruptedException` and `TimeoutException`. The 250 ms budget is
illustrative. Pass the remaining request budget, not the original
request duration after other work has already taken time.

| Observed outcome | Meaning for the caller |
|---|---|
| `Optional.empty()` | A completed lookup returned null. Only this is a miss. |
| `HazelcastClientOfflineException` | No automatic retry by default. The opt-in policy permits one more read after 20 ms if it fits. |
| `TimeoutException` | The request ran out of time. Do not retry on this signal. The invocation may still complete. |
| `InterruptedException` | The request was interrupted. The interrupt flag is restored. Stop processing. |
| `RejectedExecutionException` | No capacity. Shed load; do not bypass the limit via a synchronous call. |
| Other failures | Preserve the failure. A non-string payload is a contract error, not a miss. |

The monotonic budget includes queueing, proxy acquisition, submission,
waiting and backoff. At expiry a late result cannot become a success.
An offline error with 20 ms or less remaining is returned immediately.
A delayed wake-up after expiry is a timeout. No attempt is started while
an earlier one is pending. This counts application calls, not internal
Hazelcast retries. A JVM pause or scheduling delay can still delay return.

Queued work can be withdrawn. Once a worker claims dispatch, treat the
operation as live. Stopping the wait does not cancel the provider stage;
it holds its slot until completion. If stages never finish the sample
rejects more work rather than accumulating it. Use the supplied fixed
pool with a bounded queue and abort-on-rejection, and do not reconfigure
it. Drain callers before closing the context. The pool shuts down when
Spring closes the sample configuration. The client owner manages its
independent invocation, reconnect and shutdown policies.

## Why this is not a write policy

An increment sent to a locked key can still take effect after the
caller's dependent future times out or is cancelled. A second submission
can produce two increments. Conversely the server may have committed
before the reply was lost. Reconcile with durable application state or
a stable operation ID. Never reuse this retry rule for writes, cache
mutations, entry processors, topics, locks or multi-step projections.

See the [consumer controls](../../../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/OperationBudgetCompatibilityTest.java)
and [connection policies](../../../README.md#client-connection-resilience).
