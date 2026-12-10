# 07 · Observability and runtime security

Everything listed here is produced by running code and checked by tests (`ObservabilityTest`, `RateLimitAndRevocationTest`, `ReliabilityTest`). No figure is estimated or synthesised.

## Metrics

`GET /actuator/prometheus` (anonymous; in the `prod` profile actuator listens on the internal port `STRATUM_MANAGEMENT_PORT`, 9091 by default). Every metric carries `application="stratum"`.

| Metric | Type | Tags | Source |
|---|---|---|---|
| `stratum.transactions.accepted` | counter | type | API accepted a transaction (after commit) |
| `stratum.transactions.finished` | counter | type, status | COMPLETED, FAILED or COMPENSATED (after commit) |
| `stratum.transaction.duration` | timer + histogram | type, status | first execution to final state |
| `stratum.transactions.parked` | counter | type | each entry into PENDING_RECOVERY |
| `stratum.transactions.current` | gauge | status | non-final transactions, refreshed from PostgreSQL every 15 s |
| `stratum.saga.step` | timer + histogram, span | step, direction (forward / compensate), outcome (SUCCEEDED / REJECTED / FAILED) | each step attempt |
| `stratum.service.call` | timer + histogram, span | service, outcome (ANSWERED / REJECTED / FAILED), code | each call through `ServiceGateway` |
| `resilience4j_circuitbreaker_*`, `resilience4j_bulkhead_*` | gauges, counters | name = service | Resilience4j's own metrics |
| `stratum.events.consumed` | counter | consumer, event_type, status | each consumer delivery, as in `event_log` |
| `stratum.outbox.backlog` | gauge | status (pending / failed) | refreshed every 15 s |
| `stratum.deadletters.open` | gauge | | refreshed every 15 s |
| `http.server.requests`, `spring.kafka.*`, JVM, Hikari, executor | Spring Boot defaults | | |

Counters and timers for database work are recorded after the transaction commits, so rolled-back work is never counted. Gauges are read from the database on a schedule, never during a scrape.

The transaction counter is called `accepted`, not `created`: Prometheus treats a `_created` suffix as reserved and drops it.

## Traces

Micrometer Tracing with the OpenTelemetry bridge, exported over OTLP when `STRATUM_OTLP_ENABLED=true` (`STRATUM_OTLP_ENDPOINT`, sampling `STRATUM_TRACE_SAMPLING`).

One trace covers a transaction end to end:

1. HTTP server span for `POST /api/v1/transactions`.
2. The outbox row stores the W3C `traceparent` of that request.
3. The relay publishes later, on its own thread, inside a span whose parent is the stored context. The Kafka producer span (template observation) joins the request's trace.
4. The listener span (container observation) continues it on the consumer side; Saga step spans and service call spans are its children.

The stored `traceparent` is never copied onto the Kafka record directly; the producer span injects its own, so the hierarchy stays correct.

## Logs

* `dev` / `test`: one line per event, with `[correlationId] [traceId]`.
* `prod`: one JSON object per line (Logstash encoder). The MDC fields `correlationId`, `userId`, `traceId` and `spanId` are top-level fields.
* Exceptions are logged with stack traces; API responses never contain them (RFC 9457 bodies with a correlation id instead).

## Audit trail

`audit_logs` is append-only (a database trigger rejects UPDATE and DELETE). Each row has actor, action, resource, details, client IP, `correlation_id` and `trace_id`, so an audit entry leads straight to its logs and trace. `GET /api/v1/audit-logs` (AUDIT_READ) filters by actor, action, resource and time.

Audited actions include: logins (succeeded, failed with reason, account locked), logout, transaction creation and every state change, recovery requests, fault profile and retry policy changes, dead-letter replay and discard.

## Rate limits and token revocation (Redis)

* Fixed one-minute windows: login 10 per client IP, writes 120 and reads 600 per user, anonymous refresh/logout 120 per IP. INCR and EXPIRE run in one Lua script. Details in [05 API](05-api.md#rate-limits-redis-fixed-window-per-minute).
* Logout puts the access token's `jti` on a deny-list that expires with the token.
* Disabling a user or changing their roles revokes every access token they hold (a per-user cutoff in Redis, compared with the token's millisecond `iat_ms` claim), so permissions baked into an older token stop working at once instead of up to 15 minutes later. Both checks cost one Redis `MGET` per request.
* After a failed Redis call, the limiter and the deny-list skip Redis for 5 s (`RedisPause`), so an outage does not add a timeout to every request.
* Redis holds nothing that matters for correctness. If it is unreachable (300 ms timeout), the limiter and the deny-list fail open and log a warning: requests keep working, limits are not enforced, and a signed-out access token stays valid for the rest of its 15 minutes.

## Security headers

API responses carry `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'`, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer` and no-store cache headers on authenticated responses. HSTS is sent on HTTPS requests. The console's own CSP is set by its nginx (`frontend/nginx.conf`): `script-src 'self'` with no inline script, `style-src 'self' 'unsafe-inline'` for style attributes set at runtime, `connect-src 'self'` (the API is proxied on the same origin), `frame-ancestors 'none'`.
