# STRATUM

Enterprise transaction orchestration and operational resilience platform.

**Live demo:** https://stratum-platform.netlify.app. The front page is always up. The full console behind it runs on demand from the author's machine, so its buttons work only while that is online.

STRATUM runs multi-step business transactions (order fulfilment across customer, order, payment, inventory and notification services) as Sagas, publishes every state change through a transactional outbox to Kafka, recovers from failures safely, and gives operators a calm, precise view of what happened, including an interactive 3D topology of the system.

> Downstream services in STRATUM are **simulated in-process** with real data and operator-controlled fault profiles. STRATUM does not connect to any real payment processor, CRM or warehouse.

**Status:** all 11 phases complete. The platform runs as one docker compose stack, CI is defined for GitHub Actions, and a scripted demo walks through failures and recovery. Performance and failure behaviour are measured, not estimated: see [docs/11-performance.md](docs/11-performance.md) and [docs/08-failure-drills.md](docs/08-failure-drills.md). Phase history: [docs/00-roadmap.md](docs/00-roadmap.md).

## Documentation

| Doc | Contents |
|---|---|
| [00 Roadmap](docs/00-roadmap.md) | Phase status and what each phase verified |
| [01 Architecture](docs/01-architecture.md) | Requirements, modules, system diagram, ADRs, technology rationale |
| [02 Database](docs/02-database.md) | ER diagram, ownership, constraints, indexing, transaction boundaries |
| [03 Saga & consistency](docs/03-saga-and-consistency.md) | State machine, Saga steps, sequence diagrams, recovery, consistency limits |
| [04 Events](docs/04-events.md) | Topics, envelope, outbox, idempotent consumers, retry and DLT |
| [05 API](docs/05-api.md) | REST contracts, error model, RBAC matrix, rate limits |
| [06 Design system](docs/06-design-system.md) | Visual identity, tokens, layout, motion, 3D topology direction |
| [07 Observability](docs/07-observability.md) | Metrics, traces, logs, audit trail, rate limits and token revocation |
| [08 Failure drills](docs/08-failure-drills.md) | What happens when payment, Kafka, Redis, PostgreSQL or the backend fails, measured |
| [09 Deployment](docs/09-deployment.md) | Images, compose stack, configuration, CI, what to change for production |
| [10 Demo](docs/10-demo.md) | Scripted walkthrough of the console's failure and recovery stories |
| [11 Performance](docs/11-performance.md) | k6 results against the targets, saturation point, how to reproduce |

## Repository layout

```text
.
├── backend/              Spring Boot service (Java 21, Maven)
│   └── src/
│       ├── main/java/com/stratum/   one package per module: transaction, orchestration, event,
│       │                            reliability, analytics, audit, auth, observability, common
│       ├── main/resources/          application*.yml, Flyway migrations (db/migration)
│       └── test/                    JUnit 5 + Testcontainers suites
├── frontend/             Operations console (React, TypeScript, Vite, Tailwind, React Three Fiber)
│   └── src/              app shell, components, pages, lib, styles, tests
├── deploy/               Runtime config mounted by docker compose (Prometheus, Caddy)
├── docs/                 Architecture, API, operations and performance docs (numbered)
├── scripts/
│   ├── share-online.sh   Puts the local stack online through a free tunnel
│   ├── demo/             Scripted demo scenarios (demo.py)
│   └── load/             k6 load tests and failure drills
├── .github/workflows/    CI pipeline
├── docker-compose.yml    Full local stack (.deploy: HTTPS on a server, .tunnel: shared from this machine)
├── netlify.toml          The front page alone on a static host
└── .env.example          Required settings, placeholders only
```

## Quick start (docker compose)

Requirements: Docker with Compose v2. Nothing else.

```bash
cp .env.example .env    # fill in the four values marked <...>; the comments show how to generate them
docker compose up -d --build --wait
open http://localhost:8088          # the front page; "Open the console" signs in (ops@stratum.local, STRATUM_DEMO_PASSWORD)
STRATUM_DEMO_PASSWORD=... python3 scripts/demo/demo.py   # optional: play the demo scenarios
```

* Starts PostgreSQL, Redis, Kafka (single node), the backend and the console. Only the console (`:8088`) and the API (`:8080`, for k6 and the drills) are published, both on 127.0.0.1.
* Tracing and metrics UIs: set `STRATUM_OTLP_ENABLED=true` in `.env`, then `docker compose --profile observability up -d` for Jaeger (http://localhost:16686) and Prometheus (http://localhost:9090).
* The stack runs the `prod,demo` profiles: production settings plus the seeded demo users and the labelled simulation harness. See [docs/09-deployment.md](docs/09-deployment.md) for what changes on a real deployment.
* Stop with `docker compose down` (add `-v` to delete the data).

## Share it online from your own machine

`scripts/share-online.sh` starts the stack and opens a free Cloudflare quick tunnel to it. It prints a public `https://<random>.trycloudflare.com` address, with no account, card or open port.

```bash
scripts/share-online.sh          # start, and print the address
scripts/share-online.sh status
scripts/share-online.sh stop     # offline again; localhost:8088 keeps working
```

* Needs [cloudflared](https://github.com/cloudflare/cloudflared/releases) on the `PATH` or in `~/bin`, and `STRATUM_DEMO_ADMIN_PASSWORD` in `.env`. That gives `admin@stratum.local` a password of its own, so `STRATUM_DEMO_PASSWORD` can be handed out for `ops@`, `analyst@` and `viewer@`.
* The address works while the machine is awake and online, and changes on every start. Quick tunnels have no uptime guarantee.
* Anyone who has the address and the demo password can create transactions and inject faults as `ops@`.

## Host the front page on its own

`npm run build:landing` (in `frontend/`) builds only the front page, as a static site that needs no backend. [netlify.toml](netlify.toml) sets it up for Netlify. Set `VITE_DEMO_URL` there to the address of a running stack and its console buttons lead to it; without it they are left out. The value is built in, so redeploy after changing it.

## Demo

[docs/10-demo.md](docs/10-demo.md) is a walkthrough. `scripts/demo/demo.py` runs six scenarios against a running stack and prints the console page to open for each:
normal traffic, a Saga that undoes itself, a slow provider, an undo that fails and waits for an operator, a payment outage with automatic recovery, and duplicate event delivery.

## Run the backend locally (development)

Requirements: Java 21, Maven 3.9+, Docker (for PostgreSQL and the tests).

```bash
docker run -d --name stratum-db -e POSTGRES_DB=stratum -e POSTGRES_USER=stratum \
  -e POSTGRES_PASSWORD=change-me -p 5432:5432 postgres:16-alpine
cp .env.example .env        # fill in values, then:
set -a; source .env; set +a
cd backend && mvn spring-boot:run
```

* Swagger UI: http://localhost:8080/swagger-ui.html
* Demo users (dev profile only, password = `STRATUM_DEMO_PASSWORD`): `admin@`, `ops@`, `analyst@`, `viewer@stratum.local`. `STRATUM_DEMO_ADMIN_PASSWORD` optionally gives `admin@` its own
* Tests: `cd backend && mvn test` (starts PostgreSQL with Testcontainers; Docker must be running)
* Try a failure: create a transaction as `ops@stratum.local` with `"scenario": "INVENTORY_FAILURE"` and open `GET /api/v1/transactions/{id}/timeline` to watch the payment being voided and the order cancelled.

## Run the console locally (development)

Requirements: Node 22.12+ and the backend running on port 8080.

```bash
cd frontend
npm install
npm run dev        # http://localhost:5173, /api is proxied to the backend
```

* Sign in with a demo user (dev profile). The console covers overview, transactions (with a dialog to start one against the simulated services), a live 3D topology (with a 2D alternative), events, services and fault injection, alerts, analytics, audit and administration. The component reference is at `/design-system`.
* Checks: `npm run typecheck`, `npm run lint`, `npm test`, `npm run build`

## Load tests, drills and CI

* Load: `k6 run scripts/load/create-load.js` (and `read-load.js`, `saga-throughput.js`); results in [docs/11-performance.md](docs/11-performance.md).
* Failure drills: `python3 scripts/load/failure-drills.py`; results in [docs/08-failure-drills.md](docs/08-failure-drills.md).
* CI: [.github/workflows/ci.yml](.github/workflows/ci.yml) runs the backend tests (Testcontainers), the console checks and an OSV-Scanner dependency scan of the backend and console (also weekly), then builds both images and smoke-tests the compose stack with the demo.

## Stack

Java 21 · Spring Boot 4 · PostgreSQL 16 · Flyway · Apache Kafka · Redis · Resilience4j · Micrometer / OpenTelemetry · React · TypeScript · Vite · Tailwind · Framer Motion · React Three Fiber · Docker · GitHub Actions · Testcontainers · k6
