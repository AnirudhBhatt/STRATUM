# 02 · Database design

Source of truth: `backend/src/main/resources/db/migration/V1__baseline_schema.sql` (Flyway).
Hibernate runs with `ddl-auto=validate` in every profile; it never creates schema.
The baseline was applied to a clean PostgreSQL 16 instance during Phase 1 and creates 29 tables without errors.

## Entity relationship diagram

```mermaid
erDiagram
  users ||--o{ user_roles : has
  roles ||--o{ user_roles : grants
  roles ||--o{ role_permissions : includes
  permissions ||--o{ role_permissions : in
  users ||--o{ refresh_tokens : owns

  users ||--o{ transactions : "created_by"
  customers ||--o{ transactions : places
  transactions ||--|{ transaction_steps : "executes"
  transactions ||--o| idempotency_records : "keyed by"
  users ||--o{ idempotency_records : scopes
  transactions ||--o| orders : "creates (1:1)"
  transactions ||--o| payment_authorizations : "authorizes (1:1)"
  transactions ||--o{ inventory_reservations : reserves
  products ||--|| inventory_items : stocked
  products ||--o{ inventory_reservations : "reserved in"
  transactions ||--o{ notifications : notifies
  transactions ||--o{ recovery_attempts : "recovered by"
  transactions ||--o{ alerts : "related to"

  service_registry ||--o{ service_dependencies : "depends on"
  service_registry ||--o{ service_health_records : snapshots
  service_registry ||--o{ alerts : "related to"
  alerts ||--o{ alert_events : history

  outbox_events }o--|| transactions : "aggregate_id (logical)"
  event_log }o--o| transactions : "transaction_id (logical)"
  dead_letter_events }o--o| users : "resolved_by"
  processed_events }o--|| outbox_events : "event_id (logical)"
  audit_logs }o--o| users : actor

  transactions {
    uuid id PK
    varchar reference UK
    varchar type
    varchar status
    uuid customer_id FK
    numeric amount
    uuid correlation_id
    varchar failure_class
    timestamptz heartbeat_at
    bigint version
  }
  transaction_steps {
    uuid id PK
    uuid transaction_id FK
    smallint sequence
    varchar step_type
    varchar status
    boolean compensable
    smallint attempts
  }
  outbox_events {
    uuid id PK
    varchar event_type
    varchar topic
    jsonb payload
    varchar status
    timestamptz next_attempt_at
  }
  idempotency_records {
    uuid id PK
    uuid user_id FK
    varchar idempotency_key
    char request_hash
  }
```

"Logical" relationships are deliberately not foreign keys: outbox rows, event history and processed-event markers must be writable and deletable on their own retention schedule, and an event may legitimately reference an aggregate that is later archived.

## Data ownership

| Module | Writes | Reads from others via |
|---|---|---|
| auth | users, roles, permissions, refresh_tokens | none |
| transaction | transactions, transaction_steps, idempotency_records | none |
| orchestration (simulated services) | customers, orders, payment_authorizations, products, inventory_items, inventory_reservations | `TransactionService` for state changes |
| event | outbox_events, processed_events, event_log, dead_letter_events, notifications | none |
| reliability | service_registry, service_dependencies, service_health_records, recovery_attempts, retry_policies | none (orchestration calls it, never the reverse) |
| analytics | alerts, alert_events, analytics_hourly | read-only SQL views over transactions and steps |
| audit | audit_logs | none |

Only the owner module has a JPA repository for a table. Other modules go through the owner's service.

## Correctness enforced by the database

| Risk | Constraint |
|---|---|
| Two concurrent requests with one idempotency key | `UNIQUE (user_id, idempotency_key)`; the loser catches the violation and returns the winner's transaction |
| Saga step executed twice creates two orders / authorizations | `orders.transaction_id UNIQUE`, `payment_authorizations.transaction_id UNIQUE`, `UNIQUE (transaction_id, product_id)` on reservations |
| Overselling stock | `CHECK (reserved <= on_hand)` plus `SELECT … FOR UPDATE` on the inventory row |
| Lost update on transaction status | `version` column (`@Version`) and guarded updates `WHERE status = :expected` |
| Same event processed twice by a consumer | `processed_events PRIMARY KEY (consumer_name, event_id)` inserted in the consumer's DB transaction |
| Two operators recovering one transaction | partial unique index `ux_recovery_one_inflight` |
| Alert storm from one condition | partial unique index on `fingerprint` for unresolved alerts |
| Notification sent twice | `UNIQUE (transaction_id, template)` |
| Audit tampering | trigger rejects UPDATE and DELETE on audit_logs |
| Terminal transaction without end time | `ck_tx_terminal_has_completed_at` |

## Indexing rationale

| Index | Query it serves |
|---|---|
| `ix_transactions_created_at (created_at DESC, id DESC)` | Explorer default sort; `id` tiebreak enables keyset pagination later |
| `ix_transactions_status_created` | Explorer filtered by status, newest first |
| `ix_transactions_inflight_heartbeat` (partial) | Stall detector; only in-flight rows are indexed, so the index stays tiny |
| `ix_outbox_pending (next_attempt_at, created_at) WHERE status='PENDING'` | Relay poll `… ORDER BY next_attempt_at LIMIT 100 FOR UPDATE SKIP LOCKED`; cost tracks backlog, not history |
| `ix_outbox_published_cleanup` (partial) | Retention job deleting published rows older than 7 days |
| `ix_event_log_tx` | Transaction detail event history |
| `ix_event_log_status` | Event monitor "failed / retrying" filters |
| `ix_dlq_open` (partial) | Dead-letter inbox |
| `ix_health_service_window` | Health history chart per service |
| `ix_audit_resource` | Audit trail of one transaction or alert |

Indexes on `transactions.correlation_id` and `transaction_steps(transaction_id, sequence)` (via unique constraint) serve the detail page and trace lookup.

## Transaction boundaries

| Operation | One DB transaction contains |
|---|---|
| Create transaction | idempotency record, transaction, planned steps, outbox `transaction.created`, audit row |
| Step success | step update, domain row (order / authorization / reservation), transaction heartbeat, outbox event, audit row |
| Step failure | step update, transaction status change, outbox `transaction.failed` or compensation start, audit row |
| Consumer handling | `processed_events` insert, side effect (notification, rollup, saga trigger), `event_log` row |
| Outbox relay batch | claim rows with `FOR UPDATE SKIP LOCKED`; status updates after broker ack, in a short per-batch transaction |

Isolation is PostgreSQL's default `READ COMMITTED`. Places that need stronger guarantees take explicit locks instead of raising the global level: the inventory row lock, and the optimistic version check on transactions. `SERIALIZABLE` was rejected because it would turn ordinary contention into retry storms on the hot transaction table.

## Retention

| Table | Policy |
|---|---|
| outbox_events | PUBLISHED rows deleted after 7 days; FAILED rows kept until resolved |
| processed_events | kept 14 days (longer than Kafka topic retention of 7 days, so a redelivery can never outlive its marker) |
| idempotency_records | expire after 24 h; cleanup job daily |
| event_log, service_health_records | 30 days |
| audit_logs | never deleted by the application |
