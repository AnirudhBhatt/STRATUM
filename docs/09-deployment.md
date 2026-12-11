# 09 · Deployment, configuration and CI

## Images

| Image | Built from | Runtime | Notes |
|---|---|---|---|
| `stratum-backend` | `backend/Dockerfile`: Maven build, then Spring Boot layers extracted | `eclipse-temurin:21-jre-alpine`, user 10001 | Ports 8080 (API) and 9091 (actuator in the prod profile). `-XX:MaxRAMPercentage=75`. Health check: `/actuator/health/readiness` on 9091. About 178 MB compressed. |
| `stratum-console` | `frontend/Dockerfile`: `npm ci` and `npm run build`, then the static build | `nginxinc/nginx-unprivileged:1.29-alpine` | Port 8080. Serves the SPA, proxies `/api/` to `backend:8080`, and sets the CSP and security headers (`frontend/nginx.conf`). About 27 MB compressed. |

Dependency layers sit below application classes, so a code change rebuilds only the top layer.

## Compose stack

`docker-compose.yml` runs `postgres`, `redis`, `kafka` (KRaft, single node), `backend` and `console`. Each service has a health check, and the backend starts only after its three dependencies are healthy. `--profile observability` adds `jaeger` (OTLP traces) and `prometheus` (scrapes `backend:9091`).

| Published port | Service | Why |
|---|---|---|
| 127.0.0.1:8088 | console | The application |
| 127.0.0.1:8080 | backend API | k6, the failure drills and the demo script |
| 127.0.0.1:16686, 9090 | Jaeger, Prometheus | Only with the observability profile |

PostgreSQL, Redis, Kafka and the actuator port are not published. Secrets come only from `.env`: compose stops with an error if `STRATUM_DB_PASSWORD`, `STRATUM_REDIS_PASSWORD`, `STRATUM_JWT_SECRET` or `STRATUM_DEMO_PASSWORD` is missing. Nothing in the repository holds a real value.

The backend runs with `SPRING_PROFILES_ACTIVE=prod,demo`:

* `prod`: no default secrets, actuator on its own port, Swagger off unless `STRATUM_SWAGGER_ENABLED=true`.
* `demo` (`application-demo.yml`): seeds the four demo users from `STRATUM_DEMO_PASSWORD`, enables the simulation harness, and sends the refresh cookie without `Secure` because the stack serves plain HTTP on localhost.

nginx sends the client address as `X-Forwarded-For`, overwriting anything the client sent. The backend trusts it (`SERVER_FORWARD_HEADERS_STRATEGY=native`, private networks only), so the login rate limit applies per client and not to nginx as a whole.

## Verified (2026-12-10)

* All five services reached healthy, then the observability profile started and Jaeger received traces from service `stratum`. Prometheus showed `stratum-backend` as up, with `stratum_*` series.
* The console browser checks passed through nginx with the strict CSP, with no console errors: 30/30 product pages and 16/16 topology (WebGL 3D and 2D).
* The prod profile does not serve actuator or Swagger on 8080 (both return 404).
* Failure drills against the compose containers (`STRATUM_*_CONTAINER=stratum-<service>-1`, crash via `docker kill`): 21/21 checks pass. The backend was healthy 8.8 s after `docker kill`, and the interrupted orders completed 99 s after it.
* `scripts/demo/demo.py` ran all six scenarios against the stack.

The images verified here were built from the same Dockerfiles' runtime stages, using a jar and a console build produced on the verification machine. That machine's network could not reach Maven Central or npm from inside `docker build`. The CI workflow builds both images entirely from source.

## CI (`.github/workflows/ci.yml`)

| Job | What it runs |
|---|---|
| Backend tests | `mvn -B verify` on Java 21. Testcontainers starts PostgreSQL, Redis and Kafka on the runner. Surefire reports are uploaded on failure. |
| Console checks | `npm ci`, typecheck, lint, Vitest, production build |
| Dependency vulnerability scan | OSV-Scanner (pinned version, checksum-verified) on `backend/pom.xml`, including transitive dependencies, and `frontend/package-lock.json`, on every push and weekly (Monday 03:00 UTC). Needs no API key. Fails on any dependency with a known vulnerability. |
| Images and compose smoke test | After both jobs pass: generates throwaway secrets, runs `docker compose up --build --wait`, signs in through the console's proxy, runs `scripts/demo/demo.py seed compensation duplicate`, prints logs on failure, then tears down with `down -v` |

The workflow runs on GitHub Actions for every push.

## Public demo on one server

`docker-compose.deploy.yml` adds Caddy in front of the same stack. Caddy gets and renews the HTTPS certificate, sends `/api` to the backend and everything else to the console. Only ports 80 and 443 are published, the refresh cookie is `Secure`, and every service restarts after a reboot.

Needs: a Linux server (arm64 or x86) with Docker and at least 4 GB of memory (the idle stack uses about 1.1 GB, and building the images needs more), ports 80 and 443 open, and a domain name pointing at the server.

```bash
cp .env.example .env    # new secrets for this server, plus STRATUM_DOMAIN=your.domain
docker compose -f docker-compose.yml -f docker-compose.deploy.yml up -d --build --wait
```

This is still the demo: services are simulated, and demo users are seeded. Set `STRATUM_DEMO_ADMIN_PASSWORD` too: without it `admin@stratum.local` shares `STRATUM_DEMO_PASSWORD` with the other three, and anyone you give that to can sign in as the administrator. Use long random values that are not used anywhere else. There are no database backups.

Verified on 2026-12-12 on a separate local stack with a locally issued certificate: sign-in and session refresh over HTTPS, `Secure` cookie, sign-in from a foreign origin rejected (403), spoofed `X-Forwarded-For` values sharing one login rate limit, and the actuator not reachable.

## Public demo from your own machine

`scripts/share-online.sh` (see the README) adds `docker-compose.tunnel.yml` to the running stack: a Caddy proxy on 127.0.0.1:8090, which a Cloudflare quick tunnel connects to. HTTPS ends at Cloudflare, so `deploy/Caddyfile.tunnel` restores what the backend needs: the visitor's address from `CF-Connecting-IP`, `X-Forwarded-Proto: https`, and `Secure` on the refresh cookie. `http://localhost:8088` keeps working next to it. The script refuses to start while the administrator shares the demo password.

Verified on 2026-12-12 over a `trycloudflare.com` address: the front page and deep links, sign-in as all four users, two session refreshes with the `Secure`, `HttpOnly`, `SameSite=Strict` cookie, the administrator rejected with the shared password (401), `ops` refused on user administration (403), sign-in from a foreign origin rejected (403), spoofed `X-Forwarded-For` values sharing one login rate limit, and actuator and Swagger not reachable.

## Before a real deployment

The compose stack is a single-machine demo. A production deployment needs, at least:

* Kafka with 3 brokers, replication factor 3 and `min.insync.replicas=2`, and the transaction state log replicated the same way.
* Managed or replicated PostgreSQL with backups, and a Redis that is authenticated and on a private network.
* TLS in front of the console. Then drop the `demo` profile: the refresh cookie becomes `Secure` again, demo users are not seeded, and the simulation endpoints do not exist.
* Secrets from a secret manager, not a `.env` file. A JWT secret of at least 32 random bytes.
* The actuator port reachable only by the monitoring system, and alerting on `stratum_outbox_backlog`, `stratum_deadletters_open` and the alert engine's alerts.
* Capacity: on a 4 vCPU machine one instance completes about 170 Sagas per second (docs/11-performance.md). Several instances are safe, because the relay is single-leader and recovery and parking are version-checked. Throughput with several instances has not been measured.
