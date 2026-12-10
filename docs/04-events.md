# 04 · Event contracts and processing

## Topics

| Topic | Producer | Consumers | Partitions (dev) | Key |
|---|---|---|---|---|
| `stratum.transaction.created.v1` | Transaction | Orchestration | 6 | transaction id |
| `stratum.transaction.validated.v1` | Orchestration | none yet (published for downstream subscribers) | 6 | transaction id |
| `stratum.payment.authorized.v1` | Orchestration | none yet | 6 | transaction id |
| `stratum.inventory.reserved.v1` | Orchestration | none yet | 6 | transaction id |
| `stratum.transaction.completed.v1` | Orchestration | Analytics | 6 | transaction id |
| `stratum.transaction.failed.v1` | Orchestration | Analytics | 6 | transaction id |
| `stratum.transaction.compensated.v1` | Orchestration | Notification (ORDER_CANCELLED), Analytics | 6 | transaction id |
| `<topic>-<consumer>-retry-0..n` | Spring Kafka `@RetryableTopic` | the consumer that failed | 6 | unchanged |
| `<topic>-<consumer>-dlt` | Spring Kafka | that consumer's DLT handler → `dead_letter_events` | 6 | unchanged |

Retry and dead-letter topics carry the consumer name, so a failure in one consumer group never re-delivers the message to the others. Order confirmations are written by the Saga's NOTIFICATION step, so `transaction.completed` has no notification consumer. Every consumer writes one `event_log` row per delivery (PROCESSED, DUPLICATE, RETRYING, FAILED or DEAD_LETTERED); that table feeds the Event Monitor.

The schema version is part of the topic name. A breaking change creates `…v2` and both are produced during migration; additive changes stay on the same version and consumers ignore unknown fields (`FAIL_ON_UNKNOWN_PROPERTIES = false`).

Replication factor is 1 in local compose (single broker) and documented as 3 with `min.insync.replicas=2` for any real cluster.

## Envelope

Every event is JSON with one envelope, modelled as a Java record `EventEnvelope<T>`:

```json
{
  "eventId": "01938f2c-5b7e-7c1a-9d3e-2f6a1b4c8e01",
  "eventType": "transaction.completed",
  "eventVersion": 1,
  "occurredAt": "2026-12-09T19:40:12.481Z",
  "producer": "stratum-orchestration",
  "correlationId": "5d0e…",
  "transactionId": "0193…",
  "data": { }
}
```

Kafka headers duplicate `eventId`, `eventType`, `correlationId` and W3C `traceparent` so consumers can route, de-duplicate and continue the trace without parsing the body.

## Payloads (`data`)

| Event | Fields |
|---|---|
| transaction.created | `reference`, `type`, `customerId`, `amount`, `currency`, `itemCount`, `scenario` |
| transaction.validated | `customerId`, `customerStatus` |
| payment.authorized | `authorizationId`, `amount`, `currency` |
| inventory.reserved | `reservations: [{sku, quantity}]` |
| transaction.completed | `reference`, `type`, `durationMs`, `stepCount`, `retryCount` |
| transaction.failed | `failedStep`, `failureCode`, `failureClass`, `willCompensate` |
| transaction.compensated | `compensatedSteps: [stepType]`, `durationMs` |

No payload contains credentials, card data or full customer records. Payment events carry the synthetic token reference only.

## Transactional outbox

**The dual-write problem.** If the service commits the database and then publishes to Kafka, a crash between the two leaves a state change with no event. If it publishes first, a rollback leaves an event for a change that never happened. Neither order is safe.

**The fix.** The event is written as a row in `outbox_events` inside the same database transaction as the business change. Either both commit or neither does. A separate relay publishes committed rows.

Relay algorithm (`OutboxRelay`, every 250 ms, batches of 200, draining a backlog without waiting for the next tick):

```sql
SELECT pg_try_advisory_xact_lock(:relayKey);      -- only one relay runs at a time; others skip the round

SELECT o.* FROM outbox_events o
 WHERE o.status = 'PENDING' AND o.next_attempt_at <= now()
   AND NOT EXISTS (                                -- an earlier event of the same transaction is stuck
       SELECT 1 FROM outbox_events e
        WHERE e.aggregate_id = o.aggregate_id AND e.created_at < o.created_at
          AND (e.status = 'FAILED' OR (e.status = 'PENDING' AND e.next_attempt_at > now())))
 ORDER BY o.created_at, o.id
 LIMIT 200
 FOR UPDATE OF o SKIP LOCKED;
```

1. Send each row with `KafkaTemplate.send(...).get(timeout)` (idempotent producer, `acks=all`).
2. On ack: `status = PUBLISHED`, `published_at = now()`.
3. On error: `attempts += 1`, `next_attempt_at = now() + min(2^attempts × 500 ms, 60 s)`, `last_error` recorded. After 10 attempts `status = FAILED` and the rule engine raises an `OUTBOX_PUBLISH_FAILED` alert.
4. Rows of one aggregate are published in `created_at` order. If an earlier row of the same transaction failed in this batch or is waiting for a retry, later rows wait, so per-transaction order is preserved.

Why a single active relay: if two instances relayed in parallel, one could publish event 2 of a transaction while the other was still retrying event 1. The advisory lock is transaction-scoped, so a crashed relay releases it automatically. `SKIP LOCKED` keeps the relay from blocking on rows locked by other sessions (for example the retention job). The relay can still publish a row twice (broker acked, then the relay crashed before marking it), which is why every consumer is idempotent.

Retention (`OutboxMaintenance`): published outbox rows are deleted after 7 days and processed-event markers after 14 days. Both windows are longer than any realistic redelivery.

## Idempotent consumers

`IdempotentConsumer.handle` runs each consumer's effect like this, in one database transaction:

```java
int inserted = jdbc.update("insert into processed_events (consumer_name, event_id) values (?, ?) on conflict do nothing", …);
if (inserted == 0) {                       // seen before: record a DUPLICATE, no side effect
    eventLog.record(event, consumer, DUPLICATE, null);
    return;
}
effect.accept(event);                      // e.g. upsert analytics_hourly, insert the ORDER_CANCELLED notification
eventLog.record(event, consumer, PROCESSED, null);
```

The offset is committed after the DB transaction commits (`AckMode.RECORD`). A crash in between causes redelivery, which the marker turns into a no-op. A failure rolls back marker and effect together and is rethrown, so the retry topics take over.

The Saga listener (`TransactionCreatedConsumer`) needs no marker: its de-duplication is the version-checked `CREATED → VALIDATING` claim. The Saga runs on the listener thread, so the offset is committed only after the Saga has finished or parked itself, and listener concurrency (6 by default) is the number of Sagas running at once per instance. A crash mid-Saga leaves the offset uncommitted; the redelivery finds the transaction already claimed and is recorded as a duplicate, and the stalled transaction is picked up by stall detection (Phase 5).

## Retry and dead-letter

* `@RetryableTopic(attempts = 4, backoff = @Backoff(delay = 1000, multiplier = 2.0))`: three retry topics, then the DLT (tests use 3 attempts and 200 ms).
* `EventContractViolation` (body is not JSON, envelope fields missing or malformed) skips retries and goes straight to the DLT.
* The DLT handler stores the message in `dead_letter_events` with the original topic, the root-cause exception class, message, number of deliveries and payload. A message that is not JSON is kept as text. If the same event is dead-lettered again for the same consumer, the existing entry is re-opened.
* Replay keeps the original `eventId`, so consumers that already processed the event record a DUPLICATE and only the consumer that failed does real work.
* Operators can **replay** a dead letter (re-publish to the original topic through the outbox) or **discard** it with a reason. Both require `EVENT_REPLAY`, and both are audited.

## Demonstrating duplicate delivery

`POST /api/v1/admin/simulation/redeliver/{eventId}` (Administrator only: `USER_MANAGE`) re-publishes an already processed event through the outbox, unchanged and with its original `eventId`. The endpoint exists only when `stratum.demo.simulation-enabled` is true, which the dev and demo profiles set. Each use is audited as `EVENT_REDELIVERY_SIMULATED`. The Event Monitor then shows a `DUPLICATE` row for each consumer and no second notification or rollup increment. This is a test harness: the response carries `"simulated": true`, and `scripts/demo/demo.py duplicate` drives it.

## Metrics

`stratum.outbox.backlog{status=pending|failed}` (gauge), `stratum.outbox.lag` (timer with histogram, outbox row written → broker acknowledged), `stratum.events.consumed{consumer,event_type,status}` (counter), `stratum.deadletters.open` (gauge), plus Spring Kafka's native consumer metrics. Per-delivery lag from `occurredAt` to the consumer is stored in `event_log.lag_ms` and shown on the Event Monitor.
