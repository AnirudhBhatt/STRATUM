# 08 · Failure drills

Each drill breaks one part of the running stack and records what STRATUM does. The script is [`scripts/load/failure-drills.py`](../scripts/load/failure-drills.py) (Python standard library only). Every drill puts the stack back as it found it, also when a check fails.

```bash
export STRATUM_DRILL_PASSWORD=...                         # demo password, dev profile
python3 scripts/load/failure-drills.py                            # all drills
python3 scripts/load/failure-drills.py kafka redis                # a subset
# The crash drill needs commands that kill and start the backend:
STRATUM_KILL_BACKEND="pkill -9 -f stratum-backend" STRATUM_START_BACKEND="./start-backend.sh" \
  python3 scripts/load/failure-drills.py crash
```

Results below are from 2026-12-10 on the setup in [11 Performance](11-performance.md): one backend instance and single-node PostgreSQL, Redis and Kafka containers. Downstream services are simulated in-process, and faults in them are injected through their fault profiles.

## Results

| Drill | What was broken | What STRATUM did | Checks |
|---|---|---|---|
| Payment provider down | PAYMENT fault profile set to DOWN, 12 orders created | The API kept accepting orders. Each order retried payment and then was parked in PENDING_RECOVERY with `SERVICE_UNAVAILABLE`, or `CIRCUIT_OPEN` once the breaker had opened. No order was reported COMPLETED. After the profile was set back to NORMAL, automatic recovery completed **all 12 orders 30 s later**, and a new order completed in 1.0 s. | 6/6 |
| Kafka broker stopped | `docker stop` on the broker for about 20 s, 5 orders created | All 5 were accepted (202, slowest 12 ms) and waited in CREATED. The outbox held their events (`pending: 5`). `/actuator/health` stayed 200, because the API can still accept work. All 5 completed **5.3 s after the broker restarted**. | 4/4 |
| Redis stopped | `docker stop` on Redis | Sign-in, create and read kept working, because the rate limiter and token deny-list fail open. After the first failed call they stop asking Redis for 5 s, so reads stayed fast: **p95 of 20 reads 43 ms**. The order completed in 0.5 s. | 4/4 |
| PostgreSQL restarted with Sagas in flight | PAYMENT given 2 s latency, 5 orders created, database stopped for about 8 s | The API answered **503 `DATABASE_UNAVAILABLE` in 3.0 s**, with `Retry-After: 5` and no internal details. Reads worked again 2.0 s after the database returned. Four interrupted Sagas were parked by stall detection, and automatic recovery completed **all 5** (93 s after the database returned). | 4/4 |
| Backend killed mid-Saga | PAYMENT given 2 s latency, 3 orders created, backend killed with SIGKILL while they were in PROCESSING, then restarted | Healthy again 9.9 s after the kill. Stall detection parked the 3 orders at 69 s, and automatic recovery completed all 3 **99 s after the kill**. Each order has exactly **one** payment authorization: the step ran twice (attempts 2), and the simulated provider is idempotent per transaction. | 3/3 |

The recovery times follow from the configuration: stall threshold 60 s, scan every 15 s, first automatic attempt 30 s after parking (`stratum.recovery.*`). The 2 × stall-threshold detection target from docs/01-architecture.md was met: the crash was detected at 69 s.

## Found and fixed by the drills

| Drill | Before | Fix | After |
|---|---|---|---|
| PostgreSQL down | Requests hung for 20 s or more. The Hikari default waits 30 s for a connection, and the outage then surfaced as a generic 500. | `spring.datasource.hikari.connection-timeout: 3000`. A new handler maps `DataAccessResourceFailureException` and `CannotCreateTransactionException` to 503 `DATABASE_UNAVAILABLE` with `Retry-After`, logged as a warning without a stack trace. Covered by `DatabaseOutageResponseTest`. | 503 in 3.0 s |
| Redis down | Every request waited for the 300 ms Redis command timeout once or twice before failing open: 0.3 to 0.6 s per request. | `RedisPause`: after a failed Redis call, the rate limiter and the deny-list skip Redis for 5 s and log once per pause. `RateLimitAndRevocationTest` now requires < 150 ms per request with Redis down. | p95 43 ms |
| Backend crash | New orders waited 25 s or more in CREATED after a restart. The dead consumer kept its Kafka partitions until the 45 s default session timeout ran out. | `session.timeout.ms: 10000`, `heartbeat.interval.ms: 3000`. Saga steps run on the listener thread, while heartbeats run on their own thread, so a long step is not affected. | Partitions reassigned within about 10 s |

## Trade-offs to know

* With Redis down, a signed-out access token stays usable until it expires (at most 15 minutes), and rate limits are not enforced. Keeping the API up was chosen over refusing every request (docs/07-observability.md).
* With Kafka down, health stays UP and orders queue in the outbox. The outbox summary (`pending`, `oldestPendingAgeMs`) and the `stratum.outbox.backlog` gauge show the backlog. A sustained backlog needs an alert in the deployment's monitoring.
* Interrupted Sagas wait for stall detection (60 s) before recovery. A shorter threshold would recover faster, but it could park Sagas that are slow and still alive. The heartbeat and the `isRunningHere` check guard against that on a single instance.
