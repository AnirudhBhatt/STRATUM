# 01 · Product requirements and architecture

Status: Phase 1 baseline · Owner: STRATUM core team

## 1. What STRATUM is

STRATUM orchestrates multi-step business transactions across several logical services and gives operators a precise view of how each transaction executed, where it failed, and how it was recovered.

The demonstration business scenario is **order fulfilment** for a synthetic retailer. One business transaction touches six logical services:

| Logical service | Role in the scenario | Runtime nature |
|---|---|---|
| Customer Service | Validates the customer is active and within credit limits | **Simulated** in-process adapter backed by real tables |
| Order Service | Creates and cancels orders | **Simulated** in-process adapter backed by real tables |
| Payment Service | Authorizes and voids payments | **Simulated** in-process adapter, synthetic tokens only |
| Inventory Service | Reserves and releases stock with row locks | **Simulated** in-process adapter backed by real tables |
| Notification Service | Generates customer notifications | **Real Kafka consumer** that writes notification records; no email is sent |
| Analytics Service | Aggregates throughput and outcome rollups | **Real Kafka consumer** that writes hourly rollups |
| Orchestration Engine | Runs the Saga, owns transaction state | Real |

"Simulated" means: the business logic and the data are real (rows are locked, stock is decremented, authorizations are recorded), but the service runs inside the STRATUM process and its latency and failure behaviour can be shaped by a **fault profile** that an operator controls. Every API response and UI surface that shows a simulated service carries `simulated: true`. STRATUM never claims to talk to an external payment processor, CRM or warehouse.

## 2. Requirements baseline

### Functional
1. Authenticated users create order-fulfilment transactions with an `Idempotency-Key`.
2. The orchestration engine executes a Saga; each step is persisted with timing, attempts, failure detail and compensation state.
3. Permanent failures trigger compensation in reverse order. Transient failures are retried with exponential backoff, then parked in `PENDING_RECOVERY`.
4. Every state change emits a versioned event through a transactional outbox to Kafka.
5. Consumers are idempotent; failing messages flow through retry topics to a dead-letter topic, and dead letters are inspectable and replayable.
6. Logical services report health (availability, latency, error rate, volume, circuit state); operators can inject faults to rehearse incidents.
7. A rule engine raises explainable alerts with investigation guidance and a resolution workflow.
8. Analytics derive from recorded data only. Nothing on a dashboard is hardcoded.
9. Every state transition, recovery action, configuration change and login is audited.
10. Four roles (Administrator, Operations Engineer, Analyst, Viewer) are enforced in the backend.

### Non-functional targets (to be measured, not assumed)
| Concern | Target | How it will be verified |
|---|---|---|
| Create transaction API | p95 < 150 ms at 100 req/s on a laptop compose stack | k6 scenario `create-load.js` |
| Read transaction detail | p95 < 60 ms | k6 `read-load.js` |
| Event delivery lag (outbox → consumer) | p95 < 2 s | `stratum.outbox.lag` (written → published) and `event_log.lag_ms` (occurred → consumed), measured in `docs/11-performance.md` |
| Duplicate request safety | 0 duplicate transactions under 50 concurrent identical requests | Testcontainers concurrency test |
| Recovery | Every stalled transaction detected within 2 × stall threshold | Integration test with fake clock |

These are targets. Results are recorded in `docs/11-performance.md` only after k6 runs.

## 3. Architecture style

A **modular monolith** with Kafka for asynchronous work. One deployable Spring Boot application, eight modules with enforced boundaries, one PostgreSQL database with per-module table ownership.

Why not microservices: the interesting engineering problems (dual writes, idempotency, compensation, stalled work, duplicate delivery) all appear inside one process as soon as Kafka sits between the steps. Splitting into many deployables would add network plumbing without adding new correctness problems to solve. Module boundaries are kept clean so a module could be extracted later.

Module boundaries are checked by an ArchUnit test (Phase 2): a module may call another module only through that module's public `api` package (a Spring bean or a record), never its repositories or entities.

### Modules

| Module | Package | Owns tables | Public surface |
|---|---|---|---|
| Identity & Access | `com.stratum.auth` | users, roles, permissions, role_permissions, user_roles, refresh_tokens | `CurrentUser`, `AuthController` |
| Transaction Management | `com.stratum.transaction` | transactions, transaction_steps, idempotency_records | `TransactionService`, state machine |
| Orchestration | `com.stratum.orchestration` | (writes steps through `transaction`) and the simulated domain tables customers, orders, products, inventory_items, inventory_reservations, payment_authorizations | `SagaExecutor`, `SagaDefinition` |
| Event Processing | `com.stratum.event` | outbox_events, processed_events, event_log, dead_letter_events, notifications | `OutboxWriter`, relay, consumers |
| Reliability & Service Health | `com.stratum.reliability` | service_registry, service_dependencies, service_health_records, recovery_attempts, retry_policies | fault profiles, `ServiceMetrics`, health snapshots, retry policies, recovery attempts (the stall detector, `RecoveryService` and `ServiceGateway` live in orchestration, which calls this module) |
| Operational Intelligence | `com.stratum.analytics` | alerts, alert_events, analytics_hourly | rule engine, analytics queries |
| Audit & Observability | `com.stratum.audit`, `com.stratum.observability` | audit_logs | `AuditRecorder`, audit API, backlog gauges |
| Shared kernel | `com.stratum.common` | none | error model, paging, clock, ids |

## 4. System diagram

```mermaid
flowchart LR
  subgraph Client
    UI[React + TypeScript SPA<br/>Three.js topology]
  end

  subgraph STRATUM[STRATUM Spring Boot application]
    direction TB
    SEC[Security filter chain<br/>JWT · RBAC · rate limit]
    API[REST controllers /api/v1]
    TX[Transaction Management<br/>state machine · idempotency]
    ORCH[Orchestration Engine<br/>Saga executor · Kafka listener]
    SIM[Simulated services<br/>Customer · Order · Payment · Inventory]
    R4J[Service gateway<br/>circuit breaker · bulkhead · deadline]
    OUTBOX[Outbox relay<br/>advisory-locked poller]
    CONS[Kafka consumers<br/>orchestration · notification · analytics · event log]
    REL[Reliability<br/>stall detector · recovery]
    INTEL[Operational Intelligence<br/>alert rules · analytics]
    AUD[Audit recorder]
  end

  PG[(PostgreSQL 16)]
  KAFKA[(Apache Kafka<br/>KRaft)]
  REDIS[(Redis 7)]
  OTEL[OpenTelemetry Collector]
  PROM[Prometheus]
  GRAF[Grafana]
  JAEGER[Jaeger]

  UI -->|HTTPS JSON| SEC --> API
  API --> TX
  TX -->|same DB tx| PG
  TX -->|outbox row, same DB tx| PG
  OUTBOX -->|poll| PG
  OUTBOX -->|publish| KAFKA
  KAFKA --> CONS
  CONS --> ORCH
  ORCH --> R4J --> SIM
  SIM --> PG
  ORCH --> TX
  REL --> PG
  REL --> ORCH
  INTEL --> PG
  AUD --> PG
  SEC -->|rate limit counters,<br/>revoked token ids| REDIS
  INTEL -->|cached aggregates| REDIS
  STRATUM -->|OTLP traces| OTEL --> JAEGER
  PROM -->|scrape /actuator/prometheus| STRATUM
  GRAF --> PROM
```

### Request-to-completion data flow

1. `POST /api/v1/transactions` → one database transaction writes the `idempotency_records` row, the `transactions` row (status `CREATED`), its planned `transaction_steps`, an `audit_logs` row, and an `outbox_events` row for `transaction.created`. Returns `202 Accepted`.
2. The outbox relay publishes `transaction.created` to Kafka (key = transaction id, so all events of one transaction stay ordered on one partition).
3. The orchestration consumer receives it and runs the Saga on the listener thread (listener concurrency bounds how many Sagas run at once). It claims the transaction with a guarded state transition `CREATED → VALIDATING`; a second delivery of the same event fails the guard and is recorded as a duplicate.
4. Each Saga step calls a simulated service through the service gateway (circuit breaker, bulkhead, fault profile, deadline). Each step result and the matching outbox event commit together.
5. Outcome events (`transaction.completed`, `.failed`, `.compensated`) are consumed by the Analytics rollup, and `transaction.compensated` also by the Notification consumer, which records the ORDER_CANCELLED notification. Both are idempotent through `processed_events`.

## 5. Key decisions (ADR summary)

| # | Decision | Rationale | Consequence |
|---|---|---|---|
| ADR-1 | Modular monolith + Kafka | Real distributed-systems failure modes without microservice overhead | One deployable; boundaries enforced by ArchUnit |
| ADR-2 | Orchestrated Saga, not choreography | One place owns state, timeline and compensation, which is what operators need to inspect | Orchestrator is a single logical owner; scaled with partitioned consumers |
| ADR-3 | Saga triggered by Kafka, steps executed in-process | Request latency is decoupled from step latency; replays and redelivery are exercised for real | Execution is at-least-once; every step must be idempotent |
| ADR-4 | Transactional outbox with polling relay | Solves dual-write without CDC infrastructure; a PostgreSQL advisory lock keeps one relay active so per-transaction order holds across instances | Publish latency ≈ poll interval (250 ms default); relay throughput is one instance's |
| ADR-5 | Idempotency enforced by a unique constraint | Application checks race; the database does not | Duplicate concurrent requests resolve to one row; losers read the winner |
| ADR-6 | Optimistic locking on transactions, pessimistic on inventory | Transaction rows have few writers and conflicts are rare; stock rows are hot and must not oversell | `@Version` on transactions; `SELECT … FOR UPDATE` on inventory_items |
| ADR-7 | Transient vs permanent failure classification | Retrying a declined card wastes capacity and can double-charge in real systems | Permanent → compensate now; transient → retry, then `PENDING_RECOVERY` |
| ADR-8 | Redis for rate limiting, token revocation and short-lived caches only | Data that may be lost on restart without correctness impact | No business state in Redis |
| ADR-9 | Problem Details (RFC 9457) for errors | Standard, machine-readable, no stack traces | One `@RestControllerAdvice` |
| ADR-10 | Fault profiles stored in `service_registry` | Lets operators rehearse incidents from the UI; every change is audited | Simulation is explicit and visible |

## 6. Consistency model (summary, detail in 04-saga-and-consistency.md)

* Inside one module write, PostgreSQL gives ACID with `READ COMMITTED` plus explicit locks where needed.
* Across Saga steps the system is **eventually consistent**. There is no global ACID transaction. A transaction can be observed in an intermediate state (for example payment authorized, inventory not yet reserved).
* Kafka delivery is **at-least-once**. End-to-end effects are made effectively-once by idempotent consumers and idempotent steps, not by Kafka transactions.
* Compensation is a **semantic undo** (void an authorization, release a reservation, cancel an order). It can fail; failed compensation moves the transaction to `PENDING_RECOVERY` and raises a critical alert. It never silently drops.

## 7. Technology choices and why each exists

| Dependency | Purpose |
|---|---|
| Spring Boot 4.1, Java 21 | Application framework; records, sealed types, virtual threads not used for the Saga pool (bounded platform pool for back-pressure) |
| Spring Data JPA / Hibernate | Entity persistence with `@Version` optimistic locking |
| Flyway | Versioned schema; `ddl-auto=validate` in every profile |
| Spring Kafka | Producers, consumers, `@RetryableTopic`, DLT |
| Resilience4j | Circuit breaker and bulkhead per service, inside `ServiceGateway`. Retries are table-driven by the Saga executor; call deadlines are checked by the gateway (see doc 03 for why not TimeLimiter) |
| Spring Security + jjwt | Stateless JWT access tokens, rotating refresh tokens |
| Argon2 (spring-security-crypto + BouncyCastle) | Password hashing |
| Redis (Spring Data Redis) | Rate limiting, access-token revocation, analytics cache |
| Micrometer + Prometheus registry | Metrics |
| Micrometer Tracing + OpenTelemetry bridge | Traces exported over OTLP to Jaeger |
| springdoc-openapi | OpenAPI 3.1 document and Swagger UI |
| Logstash Logback encoder | JSON logs with trace and correlation ids |
| Testcontainers (Postgres, Kafka, Redis) | Integration tests against real infrastructure |
| ArchUnit | Module boundary enforcement |
| k6 | Load testing |

Lombok is not used. Records cover DTOs and events; entities have explicit accessors, which keeps state changes visible.
