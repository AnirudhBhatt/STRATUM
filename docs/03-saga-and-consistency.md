# 03 · Transaction lifecycle, Saga and consistency

## Transaction state machine

```mermaid
stateDiagram-v2
  [*] --> CREATED : POST /transactions
  CREATED --> VALIDATING : Saga claims (guarded update)
  VALIDATING --> PROCESSING : customer valid
  VALIDATING --> FAILED : validation rejected (permanent, nothing to undo)
  PROCESSING --> COMPLETED : all steps succeeded
  PROCESSING --> COMPENSATING : permanent failure in a step
  PROCESSING --> PENDING_RECOVERY : transient failure, retries exhausted / stall detected
  COMPENSATING --> COMPENSATED : all compensations succeeded
  COMPENSATING --> PENDING_RECOVERY : a compensation failed
  PENDING_RECOVERY --> VALIDATING : recover RESUME, customer not yet validated
  PENDING_RECOVERY --> PROCESSING : recover RESUME (auto or manual)
  PENDING_RECOVERY --> COMPENSATING : recover COMPENSATE, or auto-recovery budget exhausted
  VALIDATING --> PENDING_RECOVERY : stall detected
  COMPLETED --> [*]
  FAILED --> [*]
  COMPENSATED --> [*]
```

Transitions live in one Java enum (`TransactionStatus`) with an explicit allowed-target set per state. Every change goes through `TransactionStateMachine.transition(tx, target, reason)`, which:

1. rejects any edge not in the table with `IllegalStateTransitionException` (→ HTTP 409),
2. persists with the `@Version` check, so two workers cannot both move the same row,
3. writes an `audit_logs` row and the matching outbox event in the same DB transaction.

`POST /transactions/{id}/retry` is allowed only from `FAILED` with `failure_class = TRANSIENT` or from `PENDING_RECOVERY`. Permanent failures are never retried, because retrying a declined payment or a suspended customer cannot succeed and, against a real processor, could create duplicate side effects.

## Saga definitions

The step plan depends on the transaction type and is fixed when the transaction is created, so later configuration changes never alter an in-flight Saga.

| # | Step | Service | `ORDER_FULFILLMENT` | `DIGITAL_ORDER` | Compensation | Kind |
|---|---|---|---|---|---|---|
| 1 | CUSTOMER_VALIDATION | Customer | ✓ | ✓ | none (read-only) | validation |
| 2 | ORDER_CREATION | Order | ✓ | ✓ | cancel order | compensable |
| 3 | PAYMENT_AUTHORIZATION | Payment | ✓ | ✓ | void authorization | compensable |
| 4 | INVENTORY_RESERVATION | Inventory | ✓ | skipped | release reservation | compensable, **pivot** |
| 5 | NOTIFICATION | Notification | ✓ | ✓ | none | retriable after pivot |

After the pivot step succeeds the Saga only moves forward: a notification failure is retried and, if it keeps failing, the transaction goes to `PENDING_RECOVERY` rather than reversing a paid, reserved order.

### Step contract

Every step is **idempotent** keyed on the transaction id. Re-running `ORDER_CREATION` after a crash finds the existing order (unique `orders.transaction_id`) and returns it. This is what makes at-least-once execution safe.

Failure classification lives with the simulated service, which throws either `TransientServiceException` (timeouts, simulated 503, circuit open) or `PermanentServiceException` (payment declined, customer suspended, insufficient stock). Only the transient type is retried, by the Saga executor, with the operator-editable policy from `retry_policies`.

### Service gateway (resilience around every call)

Every step and every compensation calls its service through `ServiceGateway`, in this order:

1. **Circuit breaker** (Resilience4j, one per service, count-based window of 20 calls, opens at 50 % failures after at least 10 calls, half-open probe after 10 s). An open circuit fails the call at once with `CIRCUIT_OPEN`, which is transient, so the step backs off and retries or parks.
2. **Bulkhead** (Resilience4j semaphore, 20 concurrent calls per service, no waiting). A full bulkhead fails with `BULKHEAD_FULL`.
3. **Fault profile** of a simulated service: injected latency, injected 503 (`SIMULATED_FAULT`) at the configured rate, or `SERVICE_UNAVAILABLE` when the operator set it DOWN.
4. **Deadline**: the service's `timeout_ms`. A call that overruns fails with `TIMEOUT` and its database work is rolled back.

Why a deadline and not Resilience4j's TimeLimiter: the step's business effect and its recorded result must commit in one database transaction, which is bound to the calling thread. TimeLimiter runs the call on another thread, outside that transaction. The gateway therefore times the call on the caller's thread and treats an overrun as a failure, the same conclusion a client that stopped waiting would reach. Injected latency longer than the deadline is cut short at the deadline.

Business rejections count as successful calls for the breaker and for health: the service answered correctly. Only timeouts, outages, injected faults and open circuits count as failures.

## Sequence: successful transaction

```mermaid
sequenceDiagram
  autonumber
  actor U as Operator (UI)
  participant API as TransactionController
  participant TS as TransactionService
  participant DB as PostgreSQL
  participant R as Outbox relay
  participant K as Kafka
  participant O as Orchestration consumer
  participant S as Saga executor (listener thread)
  participant SIM as Simulated services
  participant N as Notification consumer
  participant A as Analytics consumer

  U->>API: POST /api/v1/transactions (Idempotency-Key)
  API->>TS: create(command, user)
  TS->>DB: BEGIN · insert idempotency, transaction CREATED, steps, outbox(transaction.created), audit · COMMIT
  API-->>U: 202 Accepted + Location
  R->>DB: SELECT … FOR UPDATE SKIP LOCKED
  R->>K: publish transaction.created (key = txId)
  R->>DB: mark PUBLISHED
  K->>O: transaction.created
  O->>S: submit(txId)
  S->>DB: CREATED → VALIDATING (version check)
  loop each step
    S->>SIM: execute (circuit breaker, timeout, retry)
    SIM->>DB: domain write (order / authorization / reservation)
    S->>DB: step SUCCEEDED + outbox(step event) + heartbeat
  end
  S->>DB: PROCESSING → COMPLETED + outbox(transaction.completed)
  R->>K: publish transaction.completed
  K->>N: transaction.completed
  N->>DB: processed_events + notification row
  K->>A: transaction.completed
  A->>DB: processed_events + analytics_hourly upsert
```

## Sequence: inventory fails after payment, compensation succeeds

```mermaid
sequenceDiagram
  autonumber
  participant S as Saga executor
  participant ORD as Order (sim)
  participant PAY as Payment (sim)
  participant INV as Inventory (sim)
  participant DB as PostgreSQL

  S->>ORD: create order
  ORD-->>S: orderId
  S->>PAY: authorize
  PAY-->>S: authorizationId
  S->>INV: reserve
  INV-->>S: PermanentServiceException(INSUFFICIENT_STOCK)
  S->>DB: step 4 FAILED (PERMANENT) · PROCESSING → COMPENSATING · outbox(transaction.failed)
  Note over S: compensate succeeded compensable steps in reverse order
  S->>PAY: void authorization
  PAY-->>S: voided
  S->>DB: step 3 COMPENSATED
  S->>ORD: cancel order
  ORD-->>S: cancelled
  S->>DB: step 2 COMPENSATED · COMPENSATING → COMPENSATED · outbox(transaction.compensated)
```

If a compensation call fails after its own retries, the step is marked `COMPENSATION_FAILED`, the transaction moves to `PENDING_RECOVERY`, and the rule engine raises a **CRITICAL** `COMPENSATION_FAILED` alert that names the stuck step. An operator can retry compensation from the recovery screen once the service is healthy. Compensations are idempotent (voiding an already voided authorization is a no-op), so retrying them is safe.

## Sequence: duplicate request

```mermaid
sequenceDiagram
  participant C1 as Request A
  participant C2 as Request B (same key, concurrent)
  participant TS as TransactionService
  participant DB as PostgreSQL

  par
    C1->>TS: create(key K)
    TS->>DB: INSERT idempotency (user, K) ✓
  and
    C2->>TS: create(key K)
    TS->>DB: INSERT idempotency (user, K) ✗ unique violation
  end
  TS-->>C1: 202 new transaction T
  TS->>DB: (B) rollback, then SELECT record for (user, K)
  alt same request hash
    TS-->>C2: 200 existing transaction T (Idempotent-Replayed: true)
  else different body
    TS-->>C2: 422 IDEMPOTENCY_KEY_REUSED
  end
```

## Implementation notes (Phase 3)

* `SagaExecutor` drives the steps; `TransactionExecutionService` (transaction module) is the only code that changes transaction and step state. Each step's business effect and its result commit together; a failed attempt rolls the effect back and is recorded in its own small transaction, so `attempts`, the last failure and the timeline survive.
* Duplicate execution is stopped at three levels: an in-process set of running ids, the optimistic-locked `CREATED → VALIDATING` claim, and unique constraints that make every step idempotent.
* Inventory reservations lock `inventory_items` rows with `SELECT … FOR UPDATE` in product-id order, which prevents deadlocks between orders for overlapping products.
* Unexpected exceptions inside a step are treated as transient: they are retried and then parked for an operator, never compensated on a guess.

## Stalled transactions and recovery

* The executing worker updates `heartbeat_at` at every step attempt, compensation attempt and state change. The longest gap is one call (bounded by its deadline) plus one backoff, well under the stall threshold.
* The stall detector (`RecoveryScheduler`, every 15 s on each instance) finds in-flight transactions whose heartbeat is older than 60 s and moves them to `PENDING_RECOVERY` with failure code `STALLED`. The move is version-checked, so a worker that heart-beats at the same moment wins. Transactions running on the detecting instance are skipped. A recovery attempt that was in flight for a stalled transaction is closed as FAILED, so a lost recovery worker cannot block the next one.
* Automatic recovery picks up `PENDING_RECOVERY` transactions once `base-delay × 2^n` (30 s, 60 s, 120 s, ...) has passed since the last attempt or the parking. It resumes up to 3 times. The fourth and final attempt compensates if the Saga has not passed the pivot. If it has, a REJECTED attempt records that an operator must decide, and nothing more happens automatically. If compensation had already begun, every attempt is a compensation.
* Resuming moves the transaction to `VALIDATING` if the customer was never validated, otherwise to `PROCESSING`, and continues from the first unfinished step. Steps are idempotent, so a step that was mid-call when its worker died is simply run again.
* Manual recovery requires `TRANSACTION_RECOVER` and is audited:
  * `POST /transactions/{id}/retry` repeats what failed: the forward step, or the compensation if one had begun.
  * `POST /transactions/{id}/recover` with `{action, reason}`. RESUME is refused once compensation has begun (it can only be finished). COMPENSATE is refused once every step up to the pivot has succeeded (the order is paid and reserved, so it can only go forward).
  * Both are refused for any status other than `PENDING_RECOVERY` (409), and `retry` of a `FAILED` transaction is refused as permanent (422).
* Every attempt, automatic or manual, is a `recovery_attempts` row (STARTED → SUCCEEDED / FAILED, or REJECTED). A partial unique index allows one STARTED attempt per transaction, so concurrent clicks and the scheduler cannot recover the same transaction twice. The state change, the attempt row and the audit entry commit together; the Saga then continues on a separate recovery thread pool.

## Consistency model and its limits

* **No global ACID.** Each step commits on its own. Between steps, other readers can see intermediate states. The UI shows them honestly.
* **At-least-once everywhere, effectively-once by design.** Kafka redelivers on consumer crash; steps and consumers are idempotent through unique constraints and `processed_events`. Kafka exactly-once semantics are not relied on, because they cover only Kafka-to-Kafka flows, not writes to PostgreSQL.
* **Semantic compensation is not rollback.** Voiding an authorization leaves a record that an authorization existed. A real customer might already have seen a pending charge. The audit trail keeps both facts.
* **Compensation can fail.** That case is surfaced, not hidden: `PENDING_RECOVERY`, a critical alert, and a manual path.
* **Ordering is per transaction only.** Events are keyed by transaction id. There is no ordering across transactions.
* **Simulated services share the database.** In a real deployment each service would own its data store; here the simulated services' tables live in the same PostgreSQL instance, but each step still commits separately, so the Saga's consistency behaviour is the same as it would be across separate stores.
