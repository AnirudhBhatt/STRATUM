# 10 · Demo walkthrough

Customer, order, payment and inventory are **simulated** inside the backend. Faults are injected through labelled scenarios and fault profiles. No real payment, CRM or warehouse system is involved.

## Setup

```bash
cp .env.example .env && docker compose up -d --build --wait
export STRATUM_DEMO_PASSWORD=...        # the value from .env
export STRATUM_DEMO_ADMIN_PASSWORD=...  # only if .env sets it
python3 scripts/demo/demo.py                    # all scenarios, about 3 minutes
python3 scripts/demo/demo.py outage             # or one at a time
```

Open http://localhost:8088 and sign in as `ops@stratum.local`. Each scenario prints the console page that shows its result. The outputs below are from a run on 2026-12-10. References and timings differ from run to run.

## Scenarios

| Scenario | What happens | What the console shows |
|---|---|---|
| `seed` | 40 orders across physical and digital products. Every 13th card is declined by the simulated processor. | Overview fills in: success rate, throughput chart, service health. Observed: 37 COMPLETED and 3 COMPENSATED (the declined cards). |
| `compensation` | Stock reservation fails after payment, using the `INVENTORY_FAILURE` scenario. | The transaction's timeline shows the payment voided and then the order cancelled, in reverse order. Status COMPENSATED. |
| `slow-payment` | The payment provider answers in about 1.5 s, inside its 2.5 s call timeout (`SLOW_PAYMENT`). | The step durations on the detail page. The order still completes. |
| `stuck-undo` | Stock fails, then the processor ignores the first void requests (`COMPENSATION_FAILURE`). | The transaction is parked in PENDING_RECOVERY with a Retry action and an explanation of the open circuit. The script waits 12 s and retries, as an operator would. It ends COMPENSATED, and the attempt appears on the Recovery tab and in the audit log. |
| `outage` | The PAYMENT fault profile is set to DOWN while 10 orders arrive, then set back to NORMAL. | Topology: the payment node goes red and its breaker opens. All 10 orders are parked. Observed: automatic recovery completed all 10 without operator action. |
| `duplicate` | The simulation harness re-publishes a processed `transaction.completed` event with its original id. Administrator only. | The transaction's Events tab shows the event PROCESSED once and then DUPLICATE, with no second analytics increment. |

## Things to try by hand

* **Services**: set a service to DEGRADED with latency and an error rate, and watch the Topology and Overview react. Set it back to NORMAL afterwards.
* **Sign in as `viewer@stratum.local`**: the same pages, with every write action hidden. The API refuses those actions too (403).
* **Topology**: switch between 3D and 2D, select a node, and replay a transaction with Follow.
* **Audit**: every fault-profile change, recovery and simulated redelivery from the demo is listed with who did it and the correlation id.

## Resetting

`docker compose down -v && docker compose up -d --wait` starts again with an empty database. The schema and reference data come back through Flyway, and the demo users are seeded again.
