# Typed order events

From the repository root with Java 17:

```bash
./gradlew :toolkit-spring-boot3:test --tests sample.orders.TopicEventsSampleTest --rerun
```

[TopicEventsSampleTest](test/sample/orders/TopicEventsSampleTest.java)
starts a disposable member on loopback, refreshes the Spring context
before sending, checks both projections, closes the context and stops
the member. It needs no external cluster. These files are test inputs,
not part of any published toolkit module or example application JAR.

| Injected service | Transport and topic | Expected result |
|---|---|---|
| `orders` | ordinary `orders` | Two deliveries of `event-1`, one applied order |
| `reliableOrders` | reliable `orders` | One delivery of `event-2`, one applied order |

## Connect an application

1. Share [OrderPlaced](java/sample/orders/OrderPlaced.java) and its explicit
   serializer between producer and consumer. Before creating each member
   or client, call
   `config.getSerializationConfig().getCompactSerializationConfig().addSerializer(new OrderPlaced.Serializer())`.
   The wire type is `sample.order-placed.v1`; fields are `event_id`,
   `order_id`, `ordinal` and nullable `note`. The serializer is not
   installed by the publisher. A reader without it can receive a
   `GenericRecord`. The projection rejects unexpected representations.
2. Import [OrderPublishers](java/sample/orders/OrderPublishers.java)
   into the sending context. Supply the intended `HazelcastInstance`
   under the name `ordersClient` or adapt the qualifier. For an
   externally managed bean disable inferred destruction with
   `@Bean(destroyMethod = "")`. Keep lifecycle ownership with the creator.
3. Inject one [OrderService](java/sample/orders/OrderService.java) by
   qualifier. For example, call
   `orders.place(new OrderPlaced("event-1", "order-1", 1, null))`.
   The [publisher](java/sample/orders/OrderEventPublisher.java) resolves
   one topic per call and invokes `publish` once. It does not fan out,
   retry, select another client or translate an ambiguous failure.
4. Register the corresponding [listener](java/sample/orders/OrderListeners.java)
   as a Spring bean in the receiving starter context. The starter owns
   the subscription, not the topic. Use separate projections if running
   both transports. A member can send before a receiver is ready; ensure
   subscription readiness when the first event matters.

For the Boot 3 paired-client experiment, build the publisher with
`OrderEventPublisher.ordinary(() -> registry.client("orders"))`.
Resolve the binding on every call. Caching a client or topic would
bypass detach. A call begun after detach fails; an in-flight call
cannot be recalled. No fallback to the peer is implied.

## Delivery and recovery

Ordinary topics do not replay gaps. Expect ordering for sequential
sends by one publishing member, not global order across publishers.
Reliable topics use ringbuffer sequence order and bounded retention.
This listener starts at `-1` (new events), rejects loss, treats callback
errors as terminal and does not persist sequence notifications.
A restored connection alone does not establish subscription readiness.

The [projection](java/sample/orders/OrderProjection.java) records
deliveries before deduplicating by stable event ID. Both histories are
in memory and unbounded for this short test only. In production, make
the event ID unique in persistent storage and update the projection
in the same transaction. Use an application outbox if database writes
and event publication must survive a crash together. Neither a return
from `publish` nor a stored sequence is proof of processing.

The [staged consumer tests](../../../gradle/consumer-tests/java/io/github/javaquasar/hazelcast/toolkit/consumer/TopicEventCompatibilityTest.java)
exercise these same classes with a separate Java client. See the
[verification plan](../../../docs/plan-0.38.0.md#verification-and-stop-conditions)
for the JVM matrix. The example makes no native-image support claim.
