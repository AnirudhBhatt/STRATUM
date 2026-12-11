# 00 · Roadmap and phase status

| Phase | Scope | Status |
|---|---|---|
| 1 | Product and architecture: requirements, lifecycle, modules, schema, API and event contracts, diagrams, design direction | Done |
| 2 | Backend foundation: Spring Boot project, Maven, PostgreSQL + Flyway, security (JWT, Argon2, RBAC), transaction persistence, validation, error model, ArchUnit boundaries | Done |
| 3 | Orchestration: state machine, Saga executor, steps, compensation, idempotency, concurrency protection | Done |
| 4 | Events: Kafka, outbox relay, consumers, processed-event markers, retry topics, DLT | Done |
| 5 | Reliability: Resilience4j, retry policies, stall detection, recovery, service health, fault profiles | Done |
| 6 | Security and observability: audit, structured logs, metrics, tracing, rate limiting | Done |
| 7 | Frontend design system: tokens, type, navigation, components, themes | Done |
| 8 | Product pages: overview, explorer, detail, events, services, alerts, analytics, admin | Done |
| 9 | 3D topology and 2D alternative | Done |
| 10 | Integration, k6 load tests, failure drills, design review | Done |
| 11 | Docker, CI, documentation, demo scenarios | Done |

## Phase 1 verification

* `V1__baseline_schema.sql` applied cleanly to PostgreSQL 16 (29 tables, all constraints, indexes and the audit trigger).
* Every requirement in the master brief maps to a module, table, endpoint or event in docs 01–05.
* Open decisions resolved in ADR table (01-architecture.md §5).

## Phase 2 plan

1. `backend/pom.xml`: Spring Boot 3.4.x parent (upgraded to 4.1.3 after Phase 11), Java 21; starters web, security, data-jpa, validation, actuator, cache; flyway-core + flyway-database-postgresql; jjwt; bouncycastle (Argon2); springdoc; logstash-logback-encoder; test: spring-boot-starter-test, spring-security-test, testcontainers postgresql, archunit.
2. Profiles `dev`, `test`, `prod`; all secrets from environment variables; `.env.example` with placeholders.
3. `V2__reference_data.sql`: roles, permissions, role mapping, service registry, dependencies, retry policies, synthetic customers and products. Demo users are created at startup in `dev` only, from environment-provided passwords.
4. Auth module: login, refresh rotation with reuse detection, logout, `/auth/me`, lockout, `JwtAuthenticationFilter`.
5. Transaction module: entities, `TransactionStatus` transition table, create with idempotency, list with filters and paging, detail and steps endpoints (orchestration arrives in Phase 3, so new transactions stay `CREATED`).
6. Common: Problem Details advice, correlation-id filter, paging response record, UUIDv7 generator, `Clock` bean.
7. Tests: state transition unit tests, MockMvc auth and RBAC tests, Testcontainers test for duplicate idempotency key under 50 concurrent requests.

## Phase 2 verification

* `mvn test`: 59 tests, 0 failures, run against PostgreSQL 16 in Testcontainers.
* Covered: state machine (every edge), duplicate idempotency key, 50 concurrent identical requests → exactly one transaction and one outbox event, invalid requests, rollback on business-rule failure, login, lockout, refresh rotation and reuse detection, logout, tampered JWT, role restrictions for all four roles, append-only audit log, oversell constraint, module boundaries (ArchUnit).
* Packaged jar started in the `dev` profile against PostgreSQL: Flyway applied V1 and V2, demo users seeded, login → create (202) → list worked, OpenAPI served at `/v3/api-docs`.

### Deferred on purpose
* Redis access-token deny-list and rate limiting → Phase 6 (with the rest of Redis).
* Outbox relay → Phase 4. Rows are already written atomically with each transaction, and stay `PENDING` until the relay exists.
* `/transactions/{id}/timeline`, `/retry`, `/recover` → Phases 3 and 5, when there is execution history to show and recover.

## Phase 3 verification

* `mvn test`: 72 tests, 0 failures (13 new for orchestration).
* Saga scenarios proven against PostgreSQL: successful run with events in order; inventory failure after payment → payment voided, then order cancelled (reverse order checked); failed compensation → `PENDING_RECOVERY`, undo chain stops so the order is not cancelled while its payment is still authorized; suspended customer and credit limit → `FAILED` with no side effects; declined payment; transient outage retried with backoff then succeeds; retries exhausted → parked, not compensated; digital order skips inventory; 8 concurrent triggers of one Saga → executed once; 8 concurrent orders for 3 scarce units → exactly 3 completed, 5 compensated, stock never oversold; timeline ordered.
* With the launcher enabled, a transaction created through the API completes asynchronously.

### How Phase 3 is wired, and what Phase 4 changes
* Sagas start from an after-commit application event on a bounded worker pool (`SagaLauncher`). Phase 4 replaces this with the Kafka consumer of `transaction.created`, which also covers a crash between commit and dispatch.
* Retries use the operator-editable `retry_policies` table. Phase 5 adds Resilience4j circuit breakers, time limits and bulkheads around the same calls.

## Phase 4 verification

* `mvn test`: 79 tests, 0 failures, against PostgreSQL 16 and Apache Kafka 3.9.1 in Testcontainers (8 new).
* With the relay switched on, proven end to end on a real broker: a transaction created through the API is published by the relay, run by the Kafka Saga listener and completed; its outcome reaches the analytics rollup; a compensated transaction produces exactly one ORDER_CANCELLED notification; redelivering `transaction.created` does not run the Saga again (step attempts and orders unchanged); redelivering `transaction.compensated` is recorded as a duplicate by both consumers; a non-JSON message goes straight to both consumers' dead-letter entries with no retries and cannot be replayed; a consumer that keeps failing is delivered 3 times, then dead-lettered with its original topic and root cause; replay keeps the eventId (analytics records a duplicate, the failing consumer re-opens the entry); discard works; analysts and viewers cannot replay; replay and discard are audited; a row Kafka rejects stays pending with its error recorded and holds back the later event of the same transaction.
* A unit test keeps the listener topic constants equal to the event catalogue.

### How Phase 4 is wired
* `SagaLauncher` is gone. The Saga listener runs each Saga on its own thread, so a crash before the offset commit means redelivery, not a lost Saga.
* Stall detection for a Saga that crashed mid-way is Phase 5; until then such a transaction stays in its last state.
* `transaction.validated`, `payment.authorized` and `inventory.reserved` are published but have no consumer yet.

## Phase 5 verification

* `mvn test`: 94 tests, 0 failures, against PostgreSQL 16 and Kafka 3.9.1 in Testcontainers (15 new).
* Proven: a payment outage parks the transaction with no authorization written; an automatic attempt while still down fails and re-parks; once the service is back the next automatic attempt completes it. A circuit opens after repeated failures, fails fast with `CIRCUIT_OPEN`, shows as OPEN / DOWN in the services API, and closes after a successful probe. Declined payments never open a circuit. Calls fail at the deadline both for injected latency and for a service that overruns. Fault profiles are validated, refused for non-simulated services and for viewers, and audited. Health snapshots count measured calls exactly (6 calls, 1 failure → DEGRADED) and feed the health, metrics and topology APIs. A stalled transaction is parked and resumed from where it stopped while a live one is left alone; a lost recovery attempt is closed so recovery can start again. A failed compensation can only be finished, and finishes once the processor answers. Past the pivot only RESUME is allowed. Retry is refused for permanent failures, finished transactions and analysts. Automatic recovery resumes 3 times, then compensates, then stops. Retry policies are range-checked and audited.
* One test uses a database fixture to reach a state the simulation cannot inject directly (a notification failure after the pivot). It is labelled in the test code.

### How Phase 5 is wired
* `ServiceGateway` (orchestration) wraps every step and compensation. Fault profiles, measurements, health snapshots, retry policies and recovery attempts live in the reliability module.
* Circuit breaker state is per instance; the services API shows the state on the instance that answers.
* Alerts for parked transactions and open circuits come from the alert rule engine, which Phase 8 added (see [Phase 8 verification](#phase-8-verification)).

## Phase 6 verification

* `mvn test`: 102 tests, 0 failures, against PostgreSQL 16, Kafka 3.9.1 and Redis 7.4 in Testcontainers (8 new).
* Proven: login is limited per client address and other addresses are unaffected; reads and writes are limited per user with separate budgets, with `RateLimit-*` headers and a 429 problem carrying `Retry-After`. Logout makes the access token unusable at once while the user's other sessions keep working. With Redis stopped, requests are still served quickly and the limiter fails open. One trace id runs from the create request through the outbox row, the relay, Kafka and every Saga state change written by the listener thread. Prometheus exposes transaction, Saga step, service call, event, backlog, circuit breaker and HTTP metrics. The audit API filters, sorts on an allow-list and is limited to roles with AUDIT_READ. API responses carry CSP, frame, content-type and referrer headers.
* The transaction counter is named `stratum.transactions.accepted`: Prometheus treats a `_created` suffix as reserved and drops it.

### How Phase 6 is wired
* Trace context is stored with each outbox row and restored by the relay, because the relay publishes later on its own thread. Without that, every Kafka trace would start at the relay.
* Tracing export is off by default (`STRATUM_OTLP_ENABLED`) and turned on in docker compose (Phase 11), where a collector runs.
* In the `prod` profile actuator runs on its own port (9091 by default), which should be reachable only inside the deployment network.

## Phase 7 verification

* `frontend/`: `npm run typecheck`, `npm run lint` and `npm run build` pass; `npm test` runs 25 tests (Vitest, Testing Library, jsdom), 0 failures.
* Proven: the API client sends the in-memory access token, refreshes once on a 401 and retries, shares one refresh between concurrent 401s, turns RFC 9457 problems into errors that keep the code and correlation id, and reports an unreachable API as a network error. A visitor without a session is sent to sign-in; a wrong password shows an error; a correct one opens the console. A viewer sees only the sections their permissions allow, and a direct URL to a forbidden section is refused. ⌘K / Ctrl+K opens the command palette and navigates. The theme switch applies and remembers the choice. Sign-out calls the API with the bearer token so it is revoked, then returns to sign-in. Component tests cover keyboard use of tables and segmented controls, sort state, empty and loading states, unknown metrics shown as a dash, pagination bounds and error panels.
* The built app was rendered in Chromium in both themes with no console errors, and checked by eye.
* Chart series colours were run through a colour-vision check (protan, deutan, tritan) against both surfaces and pass.

### How Phase 7 is wired
* Tokens live once in `frontend/src/styles/tokens.css`; Tailwind maps them with `@theme inline reference`, so utilities follow the `data-theme` attribute and no value is declared twice.
* The access token is kept in memory only; the refresh token stays in its HttpOnly cookie. On page load the console restores the session through `/auth/refresh`. The Vite dev server proxies `/api` to `localhost:8080`, so the cookie stays same-origin.
* Navigation is filtered by permission; the API still enforces every rule. Each section shows an honest "arrives in Phase 8" page that lists the endpoints already live behind it. Alerts and analytics have no API yet.
* The design system reference at `/design-system` (account menu or ⌘K) shows every component. Its values are sample content, declared in code and labelled on screen as not system data.
* Charts (Recharts) load only on pages that use them.

## Live run after Phase 7 (2026-12-10)

* The full stack (PostgreSQL, Kafka, Redis, backend in the dev profile, console) was started and every feature exercised against it: about 140 API and browser checks, plus the 102 backend and 25 console tests.
* Fixed: a `COMPENSATION_FAILURE` transaction could never be finished in a running system, and its recovery attempts kept counting against the Payment circuit breaker. The simulated processor now refuses the first three void requests of a transaction (the Saga's own tries) and answers any later recovery attempt, so the undo can be finished manually or by automatic recovery. Also fixed: `.env.example` lacked `STRATUM_KAFKA_BOOTSTRAP`.


## Phase 8 verification

* Backend: `mvn test` runs 107 tests, 0 failures. New: `OperationalIntelligenceTest` (analytics aggregates against known rows; a compensation failure raises one critical alert that is refreshed, not duplicated, moves through acknowledge and resolve with history and audit, and resolves itself when the undo finishes; an open circuit and parked transactions raise alerts; user administration including self-lockout and disabled sign-in; the catalogue).
* Console: `npm run typecheck`, `npm run lint` and `npm run build` pass; `npm test` runs 34 tests, 0 failures. New tests cover the recovery-action rules, filters carried in the URL, retrying a parked transaction, a viewer seeing no recovery actions, the alert workflow sending the version it read, and number formatting that never shows a missing value as zero.
* Live: with PostgreSQL, Kafka, Redis and the backend running, a browser script signed in as administrator and viewer and passed 31 checks with no console errors and no failed API calls: creating a transaction from the dialog and watching it complete; running the compensation-failure scenario, seeing it parked, retrying it from the console and watching it finish as compensated; filters from the URL; event and dead-letter drawers; setting and clearing a fault profile; acknowledging an alert; analytics, audit filters, retry policies, users and the roles matrix; and the viewer's read-only views.

### How Phase 8 is wired
* Every page reads the API through typed TanStack Query hooks in `frontend/src/lib/queries.ts`. Lists refresh every 15 s (the health-snapshot interval); a transaction's detail polls every 1.5 s until it reaches a final status. Writes refresh the sections they affect.
* Every section page loads on demand, so signing in downloads only the shell and the first page; the chart library loads only with the pages that draw charts.
* Recovery buttons follow the API's rules (resume is refused once the undo has begun; compensate is refused once the order is paid and reserved). The API stays the authority and its refusal is shown if the two ever disagree. When a circuit breaker refused the last call, the page says so and that a retry right away will fail the same way.
* Charts show only recorded values. Empty buckets are gaps, not interpolated lines, and rates with no sample show a dash.
* Alerts come from the rule engine described in doc 05; analytics read the operational tables directly, so the `analytics_hourly` table from the original schema is not used yet.

## Phase 9 verification

* Console: `npm run typecheck`, `npm run lint` and `npm run build` pass; `npm test` runs 39 tests, 0 failures. New tests cover the direction of traffic on both kinds of edge, an open circuit outranking a healthy status, the replay order of a compensated transaction, keyboard selection and spoken labels in the 2D view, and the page falling back to 2D without WebGL.
* Live: with the full stack running and a script creating transactions (including failure scenarios), a browser check passed 16 checks with no console errors and no failed API calls: the 3D view by default, keyboard-reachable labels, the inspector, following a transaction to the end, the 2D view with particles, keyboard selection, the link into Services, the remembered view, both themes, and a reduced-motion viewer with no particles and a note about event access. The 3D check ran on Chrome's software renderer (SwiftShader), not a GPU.
* Fixed during the check: clicking a 3D label selected the node and the scene's empty-space click cleared it again; the idle drift moved labels away from the pointer; the 2D layout clipped the back row.

### How Phase 9 is wired
* The page reads `/services/topology` every 5 s and, with event access, the 50 newest consumed events every 3 s. Both views draw the same graph from the stored layout, with the same status colours (an open circuit outranks a healthy status).
* The 3D chunk (three.js, R3F, drei) is about 1 MB minified (275 KB gzipped). It loads only when the 3D view is shown, and is the only chunk above Vite's 700 KB warning line.
* See "As built (Phase 9)" in doc 06 for where the scene departs from the original design notes and why.

## Phase 10 verification

* k6 against the live stack (single 4 vCPU VM, see [11 Performance](11-performance.md)). Create at 100 req/s: p95 24.9 ms (target < 150 ms). Detail read at 200 req/s: p95 2.5 ms (target < 60 ms). Event delivery: outbox p95 ≤ 0.27 s and consumer p95 349 ms (target < 2 s). End-to-end Sagas at 100 per s all completed, p95 538 ms. The Saga engine saturates at about 170 per second on this machine.
* Failure drills ([08-failure-drills.md](08-failure-drills.md)): payment down, Kafka down, Redis down, PostgreSQL restart and backend SIGKILL mid-Saga. 21/21 checks pass. Every interrupted order ended COMPLETED, with one payment authorization each.
* Integration: the Phase 8 console script (30/30) and the Phase 9 topology script (16/16) pass in Chrome against the live stack holding about 83,000 transactions.
* Backend `mvn test`: 108 tests pass. Console: 39 tests, typecheck, lint and build pass.

### What Phase 10 changed
* Outbox relay: pipelined sends within a batch, chained per transaction to keep order; new `stratum.outbox.lag` timer.
* Database outage: Hikari connection timeout 3 s, and 503 `DATABASE_UNAVAILABLE` with `Retry-After`.
* Redis outage: `RedisPause` skips Redis for 5 s after a failure, so requests no longer wait for its timeout.
* Kafka consumers: session timeout 10 s, so a crashed instance's partitions move within about 10 s.
* `V3__analytics_window_indexes.sql`: throughput analytics 459 → 150 ms at 82,700 transactions.
* Console design review: single-column grids no longer overflow at phone width (Overview, Analytics, transaction detail, Topology); alert rows wrap on narrow screens.
* Metric names in docs/04-events.md corrected to the ones actually exported.

## Phase 11 verification

* `docker compose up -d --wait` on an empty machine state: all five services healthy in 33 s. The console is served by nginx with a strict CSP, `/api` is proxied, and actuator and Swagger are not exposed on the API port. With `--profile observability`, Jaeger receives traces and Prometheus scrapes the backend.
* Against the compose stack: console browser checks 30/30, topology 16/16 (no console errors under the CSP), failure drills 21/21, and all six demo scenarios. See [09-deployment.md](09-deployment.md).
* CI workflow (`.github/workflows/ci.yml`) passes `actionlint`. It has not run on GitHub, because the project has no repository yet.
* Backend `mvn test`: 109 tests at the end of Phase 11. Console: 39 tests, typecheck, lint and build.

### What Phase 11 added
* `backend/Dockerfile` (layered, non-root JRE image), `frontend/Dockerfile` and `nginx.conf`, `docker-compose.yml` with health checks and required secrets, `deploy/prometheus.yml`.
* `demo` Spring profile and `application-demo.yml`. The simulation harness `POST /api/v1/admin/simulation/redeliver/{eventId}`, promised in docs/04-events.md but missing until now, built and tested.
* `scripts/demo/demo.py` with six scenarios, and docs [09 Deployment](09-deployment.md) and [10 Demo](10-demo.md).
* `scripts/load/failure-drills.py` works against the compose containers (configurable container names, API-based health probe).

## Hardening pass (after Phase 11)

* **Revocation on account changes:** before, a disabled or demoted user kept the permissions in their access token for up to 15 minutes. Now disabling a user or changing their roles revokes their tokens at once. Tested in `RateLimitAndRevocationTest`. Tokens without `jti` or `iat` are now refused.
* **Request body cap:** 64 KiB, answered with 413 `PAYLOAD_TOO_LARGE` before parsing. Before, there was no limit, and one huge JSON body could exhaust memory. Tested in `TransactionApiTest`.
* **Analytics:** heavy results are shared for 10 s, single-flight. Repeat loads take 6 to 16 ms instead of 0.4 to 0.66 s. Tested in `ResultCacheTest`.
* **Reviewed with no change needed:** login and lockout, refresh-token rotation and reuse detection, cookie flags, CORS, SQL (all parameterised), actuator exposure, the console's token storage (memory only), the Saga executor and the recovery service. `npm audit`: 0 known vulnerabilities. A dependency scan now runs in CI as its own job: OSV-Scanner (pinned, checksum-verified) checks `backend/pom.xml`, including transitive dependencies, and `frontend/package-lock.json` on every push and weekly. It needs no API key and fails on any known vulnerability.
* Backend `mvn test`: 113 tests pass.

## Front page and demo video (after the hardening pass)

* New public front page at `/`: a scroll-driven 3D story in five chapters, dark and minimal (see [06 Design system](06-design-system.md#front-page-landing)). The console moved behind it unchanged; `/login` links back to it. Console version 0.11.0.
* 42 console tests pass (3 new for the front page), with typecheck, lint and build clean.
* The front page was then tuned for every width: copy above the scene below 1280 px, all five services fitting across a phone, copy fading in only once settled, and wide-screen framing computed from the aspect ratio (doc 06).
* A two-minute demo recording of the front page and the console (sign-in, an order, a declined payment being compensated, the 3D topology, services, events, analytics) was made with Playwright against the local stack. It is kept outside the repository.

