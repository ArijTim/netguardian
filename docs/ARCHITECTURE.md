# NetGuardian — Architecture

## 1. Overview

```
                        ┌──────────────────────────────┐
  Browser ── HTTP ───▶  │ frontend (nginx, React SPA)  │  :3000
                        └──────────────┬───────────────┘
                                       │ /api/**  (JWT bearer, SSE)
                        ┌──────────────▼───────────────┐
                        │ api-gateway (Spring Cloud    │  :8080   JWT check, CORS, rate limit,
                        │ Gateway, WebFlux)            │          routing, /internal/** blocked
                        └──┬──────┬──────┬──────┬──────┘
             lb://  (Eureka discovery-service :8761 — all Java services register)
        ┌──────────┘      │      │      └────────────┐
        ▼                 ▼      ▼                   ▼
  auth-service     device-service  monitoring-service  incident-service   analytics-service
  :8081            :8082           :8083               :8084              :8085
  users, roles,    inventory,      polling scheduler,  alerts, incidents, reports, KPIs,
  JWT issuing      topology,       status machine,     comments, timeline CSV export
                   credentials,    metrics, rules,                          (read-only DB role)
                   discovery jobs  anomalies, SSE
        │                │  ▲            │   ▲              ▲
        │                │  │ internal   │   │ alerts       │
        │                │  └────────────┘   └──────────────┘
        │                │ collect/discover  │ collect/analyze
        │                ▼                   ▼
        │         ┌───────────────────────────────────┐
        │         │ python-monitoring (FastAPI) :8000  │  ICMP, SNMP v2c/v3, discovery,
        │         │ stateless collectors + analyzers   │  preprocessing, anomaly detection
        │         └───────────────┬───────────────────┘
        │                         │ ICMP / SNMP (UDP 161)  — authorized networks only
        ▼                         ▼
  ┌────────────────────┐   ┌──────────────────────────────────────┐
  │ PostgreSQL 16      │   │ monitored devices / lab simulation    │
  │ 1 DB, 1 schema +   │   │ (snmpd containers, unreachable host,  │
  │ 1 role per service │   │  tc-netem latency)                    │
  └────────────────────┘   └──────────────────────────────────────┘
```

## 2. Services

| Service | Port | Eureka | Schema | Responsibility |
|---|---|---|---|---|
| `frontend` | 3000 (dev 5174) | – | – | React 19 SPA served by nginx; proxies `/api` to the gateway |
| `api-gateway` | 8080 | client | – | Single public entry point. Validates JWT, CORS, per-IP rate limit, routes `lb://` |
| `discovery-service` | 8761 | server | – | Eureka registry (internal network only) |
| `auth-service` | 8081 | client | `auth` | Login/registration, BCrypt, JWT issuing, users & roles, profile |
| `device-service` | 8082 | client | `inventory` | Devices, interfaces, sites/segments, documented links (topology), encrypted SNMP credentials, authorized networks, discovery jobs |
| `monitoring-service` | 8083 | client | `monitoring` | Polling scheduler, calls Python collectors, persists checks/metrics, UP/DOWN/WARNING state machine, counter→rate computation, threshold rules, anomaly persistence & de-dup, SSE stream |
| `incident-service` | 8084 | client | `incident` | Alerts (de-dup by fingerprint), incidents lifecycle, assignment, comments, timeline |
| `analytics-service` | 8085 | client | read-only | Availability, MTTR, bandwidth/latency trends, comparisons, CSV export |
| `python-monitoring` | 8000 | – (static URL) | – | ICMP probes, SNMP GET/WALK, discovery sweeps, preprocessing, anomaly detection |
| `postgres` | 5432 | – | all | PostgreSQL 16 |

Only `frontend` (and optionally `api-gateway` for API clients) publishes ports to the host.
Python, Eureka, Postgres and the services stay on the internal Docker network.

### Backend modules (Maven multi-module, `backend/pom.xml`)

```
backend/
  pom.xml                 parent: Spring Boot 3.5.x + Spring Cloud 2025.0.x BOM, Java 17
  common/                 shared lib: JWT resource-server config, error model (RFC 7807),
                          audit writer, internal-token filter, pagination DTOs
  discovery-service/  api-gateway/  auth-service/  device-service/
  monitoring-service/  incident-service/  analytics-service/
```

## 3. Key design decisions

1. **Schema-per-service in one PostgreSQL.** Each service has its own schema and login role
   (`infra/postgres/init`). No cross-schema foreign keys; IDs are passed between services.
   Trade-off: one DB instance to operate (simple), with logical isolation enforced by grants.
2. **Analytics reads a read-only model.** Aggregating weeks of metrics over REST would be slow,
   so `analytics_svc` has `SELECT` on `monitoring`, `incident` and `inventory` (credentials excluded).
   It never writes to them.
3. **Spring orchestrates, Python collects.** `monitoring-service` owns schedules, state and history.
   Python endpoints are stateless workers (they keep only a short in-memory buffer for the
   `GET .../history` debugging endpoints). Restarting Python loses nothing.
4. **Counter→rate in Java.** Python returns raw SNMP counters + `sysUpTime`. `monitoring-service`
   stores the last raw value (`snmp_counter_state`) and computes rates with a pure, unit-tested
   function: 64-bit `ifHC*` counters preferred; 32-bit wrap handled once; a `sysUpTime` decrease or
   `ifCounterDiscontinuityTime` change marks a discontinuity → sample discarded, baseline reset.
5. **Status state machine.** A device goes `DOWN` only after `failure_threshold` consecutive failed
   ICMP checks, back `UP` after `recovery_threshold` successes. `WARNING` = reachable but latency
   or loss above configured thresholds. `UNKNOWN` = never checked / monitoring disabled.
6. **Anomaly ≠ incident.** Python returns statistical anomalies. `monitoring-service` de-duplicates
   them by fingerprint (one `ACTIVE` row per device/interface/metric/direction, updated while it
   persists), and raises an *alert* in `incident-service`. Incidents are created by an operator or
   by rules flagged `auto_incident`.
7. **Credentials.** SNMP secrets are encrypted with AES-256-GCM in `device-service`
   (`CREDENTIALS_ENCRYPTION_KEY`). REST responses expose only `hasCommunity`, `hasAuthKey`… flags.
   `monitoring-service` fetches decrypted credentials through an internal endpoint
   (`/internal/**`, `X-Internal-Token`, blocked at the gateway) and forwards them to Python in the
   request body on the internal network; they are never logged nor persisted outside `inventory`.
8. **Discovery is opt-in and bounded.** A job must sit inside an ADMIN-approved
   `authorized_network`; RFC 1918 ranges only unless `DISCOVERY_ALLOW_NON_PRIVATE=true`;
   max /22 per job; configurable timeout and packets-per-second; ICMP echo + optional SNMP GET of
   the system group with the selected credential. No port scanning, no credential guessing.
9. **Real vs simulated data.** Every metric series, check, anomaly and alert carries
   `source = REAL | SIMULATED`. Devices carry `environment = PRODUCTION | LAB`. The UI badges
   simulated data and the environment selector filters by it.
10. **Real-time.** `monitoring-service` exposes `GET /api/monitoring/stream` (Server-Sent Events:
    `device.status`, `check.completed`, `alert.raised`). The gateway passes SSE through.

## 4. Security model

- **AuthN**: `auth-service` issues HS256 JWT access tokens (`sub`, `username`, `roles`, `exp`,
  default 8 h). Every Java service is an OAuth2 resource server validating the same secret; the
  gateway also rejects unauthenticated `/api/**` (except `/api/auth/login|register`).
- **AuthZ** (method security):

| Capability | ADMIN | NETWORK_ADMIN | NETWORK_OPERATOR | VIEWER |
|---|:-:|:-:|:-:|:-:|
| Read dashboards, devices, topology, metrics, incidents, analytics | ✓ | ✓ | ✓ | ✓ |
| Create/edit/delete devices, links, monitoring config, rules | ✓ | ✓ | – | – |
| Manage SNMP credentials, run discovery | ✓ | ✓ | – | – |
| Approve authorized networks | ✓ | – | – | – |
| Create/assign/comment/transition incidents, ack alerts | ✓ | ✓ | ✓ | – |
| Manage users & roles, system settings, audit log | ✓ | – | – | – |

  Resource-level rules: comment edit = author only; only the assignee or an admin role can move an
  incident to `RESOLVED`; registration creates `VIEWER` accounts only.
- **Transport/infra**: secrets only via env (`.env`, never committed); in `docker-compose.yml` only the
  frontend and the gateway are published (PostgreSQL, Eureka, the five services and the collector are not); per-IP
  rate limit at the gateway — behind the bundled proxies the client address comes from `X-Forwarded-For`, trusted
  only from the fixed IPs of nginx and the TLS proxy (`GATEWAY_TRUSTED_PROXIES`) and read right to left past those
  proxies; login lockout after 5 failures for 15 min. HTTPS: compose profile `tls` (Caddy in front of nginx, local
  CA or ACME); without it the stack serves plain HTTP, acceptable on a single workstation or lab only.
- **Input validation**: Bean Validation on all DTOs, Pydantic on Python; RFC 7807 problem
  responses from a global exception handler.
- **Audit**: security-relevant actions (login, user/role change, credential change, discovery
  job, device delete, incident transitions) written to each service's `audit_event` table.
- **Logs**: JSON structured logs (Logback encoder / Python `logging` JSON formatter), correlation
  id `X-Request-Id` propagated by the gateway.

## 5. Monitoring data flow

```
monitoring-service scheduler (every 5 s: pick devices whose next_*_due_at <= now, bounded pool)
   ├─ POST python /api/monitoring/icmp/check   {targets:[{deviceId, ip}], count, timeoutMs}
   │     → per target: sent/received/loss/rtt min/avg/max, error
   │  persist monitoring_check + metrics (icmp.rtt_avg_ms, icmp.loss_pct, icmp.reachable)
   │  state machine → device_status_transition → PATCH device-service /internal/devices/{id}/status
   │  status change → POST incident-service /internal/alerts (source=STATUS)
   ├─ POST python /api/monitoring/snmp/collect {deviceId, ip, credential, oids profile}
   │     → system group, interface table raw counters, hrProcessorLoad / hrStorage when supported,
   │       per-OID errors (unsupported OIDs reported, not fatal)
   │  counter deltas → if.in_bps / if.out_bps / if.util_*_pct / errors / discards
   │  interface admin/oper changes → interface_status_event + PATCH device-service interfaces
   ├─ threshold rules evaluated on new samples → alerts
   └─ every 5 min: POST python /api/ai/anomalies/analyze {series: last 24 h per metric}
         → anomalies → upsert by fingerprint → alert (source=ANOMALY) when new or escalated
Maintenance job (hourly): create partitions ahead, roll up 5m/1h, drop expired partitions.
```

## 6. Simulation lab (`infra/simulation`, compose profile `lab`)

`docker compose --profile lab up` adds an isolated Docker network `172.31.77.0/24` (`scripts/dev-stack.sh` builds the
same lab on `192.168.77.0/24` for development). The collector joins it at `.5`.

| Container | Purpose |
|---|---|
| `lab-router-1` (.10), `lab-switch-1` (.30) | Debian + net-snmp `snmpd`: v2c community (`LAB_COMMUNITY`), custom `sysName`/`sysDescr`; an SNMPv3 user is supported by the image (`LAB_V3_USER/AUTH/PRIV`) but not configured by default |
| `lab-linux-1` (.20) | Same agent (HOST-RESOURCES-MIB: CPU, memory) with 180 ms of `tc netem` delay on `eth0` (`NET_ADMIN`) → WARNING on latency |
| `lab-traffic` (.40) | Steady ICMP load towards the router and switch so their interface counters move |
| unused address (e.g. `.250` in dev-stack) | Nothing behind it → deterministic unreachable host |

Probing these containers yields **real measurements of lab devices** (`environment = LAB`, `source = REAL`).
The only `source = SIMULATED` data in the project is the optional demo history that `scripts/dev-stack.sh
--demo-history` writes for one lab device (and the in-browser mock API); every chart fed by it shows a *Simulated*
badge.

## 7. Repository layout

```
netguardian/
  backend/                 Maven multi-module (see §2)
  python-monitoring/       FastAPI service (app/{api,collectors,discovery,analyzers,models,
                           services,schemas,core}, tests/)
  frontend/                React 19 + Vite + TS (strict) + Tailwind + shadcn/ui
  infra/postgres/init/     roles & schemas bootstrap
  infra/simulation/        lab containers
  docs/                    ARCHITECTURE, DATABASE, API_CONTRACTS, DESIGN_SYSTEM
  scripts/                 validate-schema.sh, dev helpers
  docker-compose.yml  .env.example  DEVELOPMENT_PROGRESS.md  README.md
```

## 8. Versions

Java 17 · Spring Boot 3.5.x · Spring Cloud 2025.0.x (Gateway Server WebFlux, Netflix Eureka) ·
PostgreSQL 16 · Flyway · Python 3.12 (Docker image; pinned for scikit-learn/pysnmp wheels) ·
FastAPI · pysnmp 7 (asyncio `v3arch`) · Node 22 · React 19 · Vite 6 · Tailwind 4 · React Flow (`@xyflow/react`) · Recharts 3.
