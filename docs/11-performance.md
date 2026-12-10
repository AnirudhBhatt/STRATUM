# Performance results

Measured on 2026-12-10 (Phase 10) with the k6 scenarios in [`scripts/load/`](../scripts/load). Every number below comes from a run on the setup described here. Nothing is extrapolated, and these are not results from production hardware.

## Setup

| | |
|---|---|
| Machine | One Linux VM: 4 vCPU, 15 GB RAM. k6, the backend and all containers ran on this same machine, so they competed for CPU. |
| Backend | `stratum-backend-0.6.0-SNAPSHOT.jar`, Java 21, `dev` profile, one instance, Hikari pool of 20 |
| Infrastructure | Docker containers on the same host, each a single node: `postgres:16-alpine`, `redis:7.4-alpine`, `apache/kafka:3.9.1` (KRaft, 6 partitions, replication factor 1) |
| Services | Customer, order, payment and inventory are simulated in-process with fault profiles set to NORMAL, so their latency is close to zero. Real providers would add their own latency to every Saga. |
| Load tool | k6 v1.4.2, `constant-arrival-rate` executor, run with `--no-usage-report` |
| Rate limits | Raised for the load runs with `STRATUM_RATELIMIT_WRITESPERMINUTE=1000000` and `STRATUM_RATELIMIT_READSPERMINUTE=1000000`. One k6 user would otherwise hit the per-user limits (120 writes and 600 reads per minute) within seconds. The login limit stayed at 10 per minute per IP. |
| Orders | `DIGITAL_ORDER` with no physical stock, so a long run does not run inventory down and turn into compensations |
| JVM | Warmed with 30 s at 50 req/s before each measured run. The first run after a restart was slower: create p95 113 ms instead of about 25 to 40 ms. |

## Results against the targets

| Target (docs/01-architecture.md) | Scenario | Result | Verdict |
|---|---|---|---|
| Create transaction p95 < 150 ms at 100 req/s | `create-load.js`, 100 req/s for 2 min | 12,001 requests, all 202, 0 dropped iterations. p50 12.8 ms, **p95 24.9 ms**, p99 33.4 ms, max 109 ms | Met |
| Read transaction detail p95 < 60 ms | `read-load.js`, 200 req/s for 2 min over 50 finished transactions | 24,000 detail reads, 0 failed. p50 2.0 ms, **p95 2.5 ms**, p99 3.5 ms, max 56 ms | Met |
| Event delivery lag p95 < 2 s | During the 100 req/s create run | Outbox written → broker ack (`stratum.outbox.lag`, 48,004 events): p50 ≤ 0.18 s, **p95 ≤ 0.27 s**, p99 ≤ 0.36 s. Event occurred → consumer processed (`event_log.lag_ms`, 23,924 deliveries): p50 239 ms, **p95 349 ms**, p99 414 ms, max 655 ms | Met (after the relay fix below) |

The outbox lag percentiles are upper bounds of Prometheus histogram buckets (for example ≤ 0.27 s means the bucket that ends at 0.268 s). The consumer lag percentiles are exact, from `percentile_cont` over `event_log` rows.

## End-to-end Saga time

`saga-throughput.js` creates orders and polls each one every 250 ms until it reaches a final state. Times therefore include up to 250 ms of polling delay.

| Rate | Orders | Final state | Accepted → final as seen by the API |
|---|---|---|---|
| 20 per s for 1 min | 1,201 | all COMPLETED, none unfinished | p50 262 ms, p95 522 ms, p99 527 ms, max 542 ms |
| 100 per s for 1 min | 6,001 | all COMPLETED, none unfinished | p50 523 ms, p95 538 ms, p99 547 ms, max 808 ms |

## Beyond the target: where it saturates

| Create rate (1 min) | API p95 | API p99 | Errors | What happened behind the API |
|---|---|---|---|---|
| 200 per s | 28.8 ms | 37.7 ms | 0 | Sagas kept up |
| 400 per s | 63.1 ms | 95.1 ms | 0 | The API kept accepting, but the Saga workers fell behind. 19,439 orders were waiting in CREATED when the run ended. They drained at about 170 Sagas per second and were all COMPLETED about 2 minutes later. |

On this machine the Saga engine (6 Kafka listener threads, one per partition) completes about 170 Sagas per second. The API can accept more than that; the extra orders wait safely in the outbox and on Kafka. More partitions and instances would raise the ceiling. That has not been measured.

## Found and fixed during Phase 10

| Problem | Evidence | Fix | After |
|---|---|---|---|
| The outbox relay sent one event at a time and waited for each broker acknowledgement | At 100 req/s the outbox lag was p95 ≈ 2.9 s and max 3.4 s, which missed the 2 s target | The relay now starts every send in a batch before it waits. Events of the same transaction are chained, so their order is kept and a failure still holds back the later ones. | p95 ≤ 0.27 s |
| The `stratum.outbox.lag` timer that the docs promised did not exist | `/actuator/prometheus` had no such metric | Added as a timer with a histogram; asserted in `ObservabilityTest` | Reported above |
| Analytics scanned whole tables to filter by completion time | `/analytics/throughput?window=24h&bucket=1h` took 459 ms with 82,700 transactions | Migration `V3__analytics_window_indexes.sql` | 150 ms |

## Known limits

* `/analytics/latency` takes about 0.4 to 0.66 s to compute with 82,700 transactions, because exact percentiles sort every completed transaction and step in the window (the step query alone is about 0.43 s in `EXPLAIN ANALYZE`). The cost grows with the number of rows in the window.
  Since the hardening pass, the three heavy analytics endpoints (`throughput`, `latency`, `failure-rates`) share one result per window for 10 s (`stratum.analytics.cache-ttl`). Concurrent viewers wait for a single computation. Measured on the same data: the first call took 659 ms, and the repeat calls took 6 to 16 ms. Rollup tables would be the next step if the first call matters at higher volume.
* `/analytics/overview` takes about 120 ms at the same volume. The console refreshes it in the background.

## Reproduce

```bash
export STRATUM_LOAD_PASSWORD=...   # the demo password of the dev profile
k6 run --no-usage-report scripts/load/create-load.js                 # RATE=100 DURATION=2m by default
k6 run --no-usage-report scripts/load/read-load.js                   # RATE=200
k6 run --no-usage-report scripts/load/saga-throughput.js             # RATE=20 DURATION=1m
curl -s localhost:8080/actuator/prometheus | grep stratum_outbox_lag
```

Run the backend with the two rate-limit overrides above. Otherwise the per-user limits return 429 within seconds.
