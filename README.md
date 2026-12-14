# NetGuardian

[![CI](https://github.com/ArijTim/netguardian/actions/workflows/ci.yml/badge.svg)](https://github.com/ArijTim/netguardian/actions/workflows/ci.yml)
[![Container images](https://github.com/ArijTim/netguardian/actions/workflows/images.yml/badge.svg)](https://github.com/ArijTim/netguardian/actions/workflows/images.yml)

Intelligent network monitoring & management platform: device inventory, authorized discovery,
topology, ICMP/SNMP monitoring, interface metrics, anomaly detection, alerts & incidents, analytics.

**Status: Phases 1–8 complete** — the whole platform runs with Docker Compose, on real ICMP/SNMP measurements,
optionally behind HTTPS; GitHub Actions tests every change and publishes the images to GitHub Container Registry.
See [DEVELOPMENT_PROGRESS.md](DEVELOPMENT_PROGRESS.md) for what is actually implemented.

## Deploy with Docker Compose

Requires Docker with Compose v2 (Docker Desktop on Windows/macOS). Nothing else: every image is built from this
repository (Maven, Node and Python run inside the build).

```bash
bash scripts/generate-env.sh   # .env from .env.example with random secrets (or copy it and fill in every REQUIRED value)
docker compose up -d --build
```

Open `http://localhost:3000` (`FRONTEND_PORT`) and sign in as `ADMIN_USERNAME` / `ADMIN_PASSWORD`. The first build
takes several minutes; the first start about one more (the Java services wait for PostgreSQL and Eureka, then register).
`docker compose ps` shows every container `healthy` when the stack is ready.

| Container | Role | Published |
|---|---|---|
| `frontend` | nginx: the React build + `/api` reverse proxy (SSE unbuffered) | `FRONTEND_PORT` (3000) |
| `api-gateway` | Single API entry: JWT, CORS, rate limits, routing | `GATEWAY_PORT` (8080) |
| `discovery-service`, `auth-service`, `device-service`, `monitoring-service`, `incident-service`, `analytics-service` | Spring Boot services (Eureka) | no |
| `python-monitoring` | ICMP / SNMP / discovery collector, anomaly analysis | no |
| `postgres` | PostgreSQL 16, one schema and one login role per service, volume `pgdata` | no |

Nothing is monitored until you register devices: first approve the networks the platform may probe
(*Settings → Authorized networks*), then add devices or run a discovery inside them.

### Lab profile — try it without touching a real network

```bash
docker compose --profile lab up -d --build
bash scripts/compose-check.sh       # Git Bash on Windows; reads .env
```

The `lab` profile adds three real net-snmp agents and a traffic generator on an isolated Docker network
`172.31.77.0/24` (router `.10`, Linux host `.20` with 180 ms of `tc netem` latency, switch `.30`); set
`LAB_COMMUNITY` in `.env`. `scripts/compose-check.sh` checks container health, the UI and its security headers, CORS,
every API route through nginx, and — on an empty inventory — registers `172.31.77.0/24` as an authorized network, an
SNMP credential and the three lab devices, then verifies real polling (router UP, Linux host WARNING) and the live
event stream through both proxies. `docker compose stop lab-switch-1` shows a device going DOWN in the UI.

### Configuration

All settings come from `.env` ([.env.example](.env.example) documents each one). Required: `POSTGRES_PASSWORD`, the
five `*_DB_PASSWORD`, `JWT_SECRET` (≥ 32 bytes), `CREDENTIALS_ENCRYPTION_KEY` (base64 of exactly 32 bytes),
`INTERNAL_API_TOKEN`, `ADMIN_PASSWORD`; `docker compose` refuses to start while one is empty. The lab profile also needs `LAB_COMMUNITY` (the lab agents exit without it). `scripts/generate-env.sh` fills
them all; by hand: `openssl rand -base64 48` (JWT) and `openssl rand -base64 32` (credentials key).

### HTTPS (`tls` profile)

```bash
docker compose --profile tls up -d --build     # add --profile lab as needed
```

Caddy (`tls-proxy`) terminates TLS on `HTTPS_PORT` (443) and forwards to nginx; `HTTP_PORT` (80) redirects to HTTPS.

- `TLS_DOMAIN=localhost` (default): certificate from Caddy's local CA, so the browser warns until you trust that CA
  (`docker compose cp tls-proxy:/data/caddy/pki/authorities/local/root.crt .` then import it).
- `TLS_DOMAIN=nms.example.com`: a publicly trusted Let's Encrypt certificate. The name must resolve to the host and
  ports 80 and 443 must be reachable from the internet. For internal names, set `TLS_GLOBAL_OPTIONS=local_certs`.
- In production set `TLS_HSTS_MAX_AGE=31536000`, and `FRONTEND_BIND=127.0.0.1` / `GATEWAY_BIND=127.0.0.1` so the
  plain-HTTP ports are no longer reachable from the network.

The HTTPS origin is added to the gateway's CORS origins automatically. The gateway trusts `X-Forwarded-For` only from
nginx and the TLS proxy, so login limits stay per client.

### Run from the published images

GitHub Actions publishes every image to `ghcr.io/<owner>/netguardian-<service>`: `edge` for the latest `master`,
`1.2.3` / `1.2` / `latest` for a `v1.2.3` tag. To deploy without building:

```bash
GHCR_OWNER=<owner> IMAGE_TAG=1.2.3 docker compose -f docker-compose.yml -f docker-compose.ghcr.yml up -d
```

New GHCR packages are private: make them public in the package settings, or `docker login ghcr.io` first.

### Operations

```bash
docker compose logs -f monitoring-service     # one service's logs (LOG_FORMAT=ecs for JSON)
docker compose up -d --build device-service   # rebuild and restart one service
docker compose down                           # stop; data stays in the pgdata volume
docker compose down -v                        # stop and DELETE the database
```

### Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `Bind for 0.0.0.0:8080 failed: port is already allocated` (or 3000) | Another program uses the port: set `GATEWAY_PORT` / `FRONTEND_PORT` in `.env`, e.g. `18080` / `13000`, and add the new UI origin to `CORS_ALLOWED_ORIGINS` only if a browser calls the gateway directly. |
| Services restart with `password authentication failed` | The database passwords are applied only when the `pgdata` volume is first created. After changing them in `.env`, either change them in PostgreSQL too or reset with `docker compose down -v` (deletes all data). |
| `Pool overlaps with other one on this address space` | `172.28.0.0/24` or `172.31.77.0/24` is already used on the host: change `CORE_SUBNET`, `CORE_IP_RANGE` and `FRONTEND_IP` together (`FRONTEND_IP` inside the subnet, outside the range). The lab network is created even without the `lab` profile because the collector always joins it. |
| UI shows *Forbidden* at sign-in | The gateway did not recognise the page's origin. Behind the `tls` profile, `TLS_DOMAIN` / `HTTPS_PORT` must match the address in the browser. Behind another proxy, keep the `Host` header intact, or list the UI origin in `CORS_ALLOWED_ORIGINS`. |
| `429 Too Many Requests` at sign-in | Login is limited to `GATEWAY_LOGIN_RATE_LIMIT_PER_MINUTE` (10) per client IP; wait a minute. On Docker Desktop (Windows/macOS) every browser reaches nginx from the same bridge address, so that limit is shared by all users; real client addresses are kept on a Linux host. |
| A service stays `starting` / API answers 503 | It has not registered with Eureka yet (up to ~1 min after start). `docker compose logs <service>` shows why if it keeps failing. |
| ICMP checks all fail, collector log says *ICMP sockets unavailable* | The non-root collector uses unprivileged ICMP sockets enabled by the `net.ipv4.ping_group_range` sysctl set in compose. A runtime that refuses this sysctl needs raw sockets instead (`ICMP_PRIVILEGED=true`, collector run with `NET_RAW` as root) — not the default, not tested here. |

## Run the frontend (mock mode)

Requires Node 22. All data is simulated in the browser and labelled as such; nothing is probed.

```bash
cd frontend
npm install
npm run dev        # http://localhost:5174
```

Demo accounts (mock mode only, any password of 4+ characters): `admin` (ADMIN), `n.martin`
(NETWORK_ADMIN), `k.benali` (NETWORK_OPERATOR), `auditor` (VIEWER).
`VITE_USE_MOCKS=false` switches to the real API through the `/api` proxy (gateway on :8080); see the next section
for a ready-made real stack.

| Document | Content |
|---|---|
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | services, ports, data flow, security model, simulation lab |
| [docs/DATABASE.md](docs/DATABASE.md) | schemas, entity map, metric storage & retention, OIDs |
| [docs/API_CONTRACTS.md](docs/API_CONTRACTS.md) | REST contracts (public, internal, Python) |
| [docs/DESIGN_SYSTEM.md](docs/DESIGN_SYSTEM.md) | UI tokens, layout, components |

Stack: Java 17 · Spring Boot 3.5 · Spring Cloud 2025.0 (Gateway, Eureka) · PostgreSQL 16 ·
Python 3.12 / FastAPI / pysnmp / scikit-learn · React 19 / TypeScript / Vite / Tailwind / shadcn/ui /
Recharts / React Flow · Docker Compose.

## Run the full platform against a lab network (development)

Requires Java 17, Docker, Node 22 and Git Bash on Windows. `scripts/dev-stack.sh` starts and keeps running, until
Ctrl-C: a Docker lab network `192.168.77.0/24` with net-snmp agents (one with 180 ms of `tc netem` latency, one
address with nothing behind it), the Python collector, PostgreSQL (named volume, data kept between runs) and the 7 Java
services (gateway on **:18080**). On first start it seeds 4 devices, an SNMP credential, the authorized lab network
and 3 topology links through the public API. Local secrets are generated once into `.dev-stack.env` (gitignored);
the admin password is in that file.

```bash
cd backend && ./mvnw -DskipTests install && cd ..
bash scripts/dev-stack.sh --demo-history     # --reset drops the database volume first
cd frontend && npm run dev:live              # .env.live: VITE_USE_MOCKS=false, gateway :18080
```

Everything measured on the lab is **real** (ICMP, SNMP, status changes, incidents). `--demo-history` adds 24 h of CPU
and memory history for `lab-linux-1` (no SNMP credential, so no real series competes), ending with a CPU spike for the
anomaly detector: it is stored with `source = SIMULATED` and every chart that uses it shows a *Simulated* badge.
Stopping or starting a lab agent (`docker stop lab-switch-1`) shows the live path: DOWN after 3 failed checks, a
notification in the UI, lists refreshed through the SSE stream, recovery on restart.

## Build and test the backend

Requires Java 17 and Docker (integration tests start PostgreSQL 16 with Testcontainers; they are skipped without Docker).

```bash
cd backend
./mvnw install                      # 9 modules, unit + integration tests (86)
bash ../scripts/backend-smoke.sh    # real JVMs + PostgreSQL roles, scenario through the gateway (port 18080)
```

## Test the Python collector

Runs in the image's `test` stage (no local Python setup needed):

```bash
cd python-monitoring
docker build --target test -t ng-pytest .
docker run --rm ng-pytest pytest -q --ignore=tests/test_lab_snmp.py   # 35 tests; the lab SNMP test needs an agent
```

## Validate the database schema

Requires Docker. Applies every migration to a temporary PostgreSQL 16 with the per-service roles:

```bash
bash scripts/validate-schema.sh
```

## Network safety

Discovery and monitoring only target networks an administrator explicitly approved
(`authorized_network`), RFC 1918 ranges by default, with rate limits and timeouts. No port
scanning, exploitation or credential guessing.
