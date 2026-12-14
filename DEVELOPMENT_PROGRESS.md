# NetGuardian — Development Progress

Rule: an item is ticked only once it builds and its tests/verification actually pass.
`[~]` = started, not verified. Each phase ends with a verification note.

## Phase 1 — Architecture & Planning
- [x] Inspect working directory (`C:\dev` holds unrelated projects → new root `C:\dev\netguardian`)
- [x] Toolchain check: Java 17, Node 22, Docker 29 + Compose, Python 3.14 locally (services use 3.12 image), Maven via wrapper
- [x] Microservices architecture — `docs/ARCHITECTURE.md`
- [x] Database schema as Flyway migrations (auth, inventory, monitoring, incident) — `docs/DATABASE.md`
- [x] Per-service DB roles + analytics read-only role — `infra/postgres/init`
- [x] Schema validated on PostgreSQL 16 (`scripts/validate-schema.sh`: migrations, grants, credential isolation, partition maintenance)
- [x] REST API contracts (public, internal, Python) — `docs/API_CONTRACTS.md`
- [x] UI design system — `docs/DESIGN_SYSTEM.md`
- [x] `.env.example`, `.gitignore`, README

## Phase 2 — Frontend & UI/UX (mock data typed from API_CONTRACTS)
- [x] Vite 6 + React 19 + TS strict (`noUncheckedIndexedAccess`) + Tailwind 4 + shadcn-style components on Radix, router, light/dark/system theme
- [x] `src/types/api.ts` mirroring API contracts; `NetGuardianApi` interface with two implementations: in-browser mock (`services/mock`) and HTTP client (`services/httpApi.ts`, **not yet exercised** — no backend)
- [x] Mock API enforces the backend rules: roles, incident state machine, discovery allow-list / RFC 1918 / max /22, duplicate name/IP, optimistic lock, credential secrets write-only
- [x] App layout: collapsible sidebar, mobile drawer, top bar (Ctrl K search, collector status, environment, time range + live toggle, notifications, theme, profile), mock-mode banner
- [x] Login / register + protected routes (session token in sessionStorage, 401 → login)
- [x] Overview dashboard: 6 KPI cards with previous-period delta, availability / bandwidth / CPU-memory / status donut / alerts by severity / WAN traffic charts, recent transitions, open incidents
- [x] Device inventory (server-side sort, paging, filters in URL) + add/edit form with validation + details (status strip, charts, interfaces, check history, transitions, incidents, monitoring settings) + connectivity test
- [x] Network discovery: authorized ranges, job progress polling, review & import of discovered hosts
- [x] Topology (React Flow): dagre auto layout TB/LR, grouping by site/segment with aspect-aware packing, type filter, problem highlight, detail panel, document/remove links (NETWORK_ADMIN)
- [x] Monitoring overview (state table, live check stream, transitions, rules) and interface monitoring (utilization, traffic/util/errors charts, status history)
- [x] Alerts & incidents: lists with filters (server-side multi-status `status=OPEN,ACKNOWLEDGED,IN_PROGRESS`), ack/resolve/create-from-alert, manual creation, detail page with lifecycle actions, severity, assignment, comments, timeline, live duration
- [x] Anomaly detection (method, score, expected band chart), analytics (availability, latency/loss, bandwidth, MTTR/MTTA, period comparison), reports with CSV preview/download, settings (profile, users & roles, SNMP credentials, alert rules, authorized networks, audit log, system)
- [x] Error boundaries, skeletons, empty/error states, toasts, confirmation dialogs, reduced-motion support
- [x] Verified 2026-12-01: `npm run build` clean; exercised in the browser (desktop light/dark, 375 px mobile):
  login, register (weak password refused, account created as VIEWER), overview, device create (incl. duplicate-IP conflict),
  edit + save (version round-trip), delete with confirmation, connectivity test, topology selection, interfaces,
  incident resolve flow + timeline, incident "active" multi-status filter, anomalies, analytics period comparison,
  discovery (8.8.8.0/24 refused, lab /24 job, host import), reports preview, VIEWER restrictions.
  Not exercised: users/credentials/rules/authorized-network dialogs in Settings, alert ack/create-from-alert, CSV file download.

Known limitations of Phase 2 (by design, until Phase 6):
- Mock state lives in memory: a full page reload resets devices/incidents created during the session.
- ~~`mockApi` is bundled even when `VITE_USE_MOCKS=false`~~ — fixed in Phase 6 (dynamic import).
- ~~SSE-over-fetch client untested~~ — verified against the real stream in Phase 6.

## Phase 3 — Backend (Spring Cloud)
- [x] Parent POM (Spring Boot 3.5.11 / Spring Cloud 2025.0.1, Java 17) + Maven wrapper, 9 modules
- [x] `common`: HS256 JWT resource server, roles from the `roles` claim, method security, `X-Internal-Token` filter (constant-time) on `/internal/**`, RFC 7807 errors, `X-Request-Id`, audit writer + `/internal/audit`, paging envelope, internal RestClient factory with timeouts
- [x] discovery-service (Eureka) · api-gateway (WebFlux: `lb://` routes, StripPrefix, JWT check, CORS, per-IP token bucket incl. strict login limit, `/internal` + traversal/encoded-path blocking, request id)
- [x] auth-service: login (BCrypt 12, lockout 5 failures / 15 min, timing-safe unknown user), register (VIEWER only, password policy), JWT issuing, profile, password change, users & roles admin (self-protection, last-admin guard), admin bootstrap from env, merged audit log, internal directory
- [x] device-service: devices CRUD (inet/macaddr, numeric IP sort, semantic status sort, optimistic lock), interfaces, sites/segments, documented links + link status, AES-256-GCM credentials (AAD-bound, write-only), authorized networks, guarded discovery jobs (allow-list, RFC 1918, /22, rate cap, collector-down → FAILED), import, internal endpoints
- [x] monitoring-service: per-device config (validation + optimistic lock), rules CRUD, time-series reads (raw / 5m / 1h with date_bin), cross-device aggregates, availability from checks, overview KPIs from device + incident services, honest collector health, interfaces with latest values, transitions, anomalies list, SSE stream, purge
- [x] incident-service: alerts de-duplicated by fingerprint (severity only escalates), auto-incident once, clear → timeline event, incident state machine, resolve permission, assignment via auth directory, comments, timeline, multi-status filter, semantic sorts, stats, internal summary
- [x] analytics-service (read-only role): availability & outages, uptime series, latency / loss / bandwidth series, interface utilization (p95), device comparison, incident frequency / MTTR / MTTA, period comparison, CSV reports with formula-injection neutralisation
- [x] Verified 2026-12-01: `./mvnw install` → 64 tests green (24 integration tests on PostgreSQL 16 via Testcontainers, applying the real Flyway migrations)
- [x] End-to-end smoke 2026-12-01 (`scripts/backend-smoke.sh`): PostgreSQL with per-service roles + Eureka + gateway + 5 services as real JVMs, 22/22 checks through the gateway (auth, RBAC, `/internal` blocked, secrets hidden, public range refused, Eureka-routed calls device↔monitoring↔incident↔auth, read-only analytics, CSV, merged audit, delete + purge)

Not done in Phase 3 (by design): ICMP/SNMP polling engine and `poll-now` (answer 503 until phase 4), anomaly analysis (503 until phase 5), Dockerfiles / compose (phase 7), frontend still on the mock API (phase 6).

## Phase 4 — Network monitoring
- [x] Python FastAPI collector (`python-monitoring/`): env config, constant-time `X-Internal-Token` (fails closed when unset), JSON logs, `/health` with ICMP self-test, validation errors never echo bodies (SNMP secrets), no public OpenAPI, non-root Docker image (Python 3.12)
- [x] ICMP collector (icmplib, async, bounded concurrency, per-host errors isolated, in-memory history for debugging)
- [x] SNMP v2c / v3 collector (pysnmp 7 asyncio: MIB-II system, IF-MIB ifTable + ifXTable with 64-bit counters preferred and ifHighSpeed, HOST-RESOURCES CPU/RAM, unsupported OIDs reported, TIMEOUT / AUTH_FAILURE classification, credentials never logged)
- [x] Authorized discovery in Python (defence in depth: private-only unless allowed, ≤ /22, paced at the requested rate, one job at a time, ICMP + optional SNMP system group, reverse DNS, vendor / type guess from sysObjectID + sysDescr)
- [x] Lab SNMP agent `infra/simulation/snmpd` (Debian net-snmp, v2c + v3 SHA-256/AES, optional tc-netem latency/loss)
- [x] Spring polling engine: due-time scheduling per device, ICMP batches, status state machine (failure / recovery thresholds, WARNING on latency/loss), transitions, inventory status push, STATUS alerts (auto-incident outside LAB) and recovery clearing, SSE events, collector outage ≠ device outage, on-demand `poll-now`
- [x] SNMP pipeline: inventory upsert in device-service, counter → rate (Counter32 wrap, Counter64 reset, sysUpTime / discontinuity handling, agent-uptime based elapsed time), bps / utilization / errors / discards, interface status events, CPU / memory / uptime metrics
- [x] Threshold rules with sustain duration, fire once / clear on recovery
- [x] Maintenance job: daily partitions ahead, idempotent 5 m and 1 h rollups, retention (raw, checks, rollups) via env
- [x] Verified 2026-12-03: 27 Pytest (22 unit + 5 against the real lab agent: v2c, v3 authPriv, wrong credentials, real ICMP up/down) · monitoring-service 24 JUnit (state machine, counters, engine on PostgreSQL)
- [x] Lab end-to-end 2026-12-03 (`scripts/lab-e2e.sh`), 14/14 on real traffic: router UP via ICMP+SNMP (sysName, interfaces, rates), tc-netem host WARNING (~177 ms), 192.168.77.250 DOWN after the failure threshold with status pushed to the inventory and an automatic incident, STATUS alerts, overview KPIs and collector health from real checks, poll-now, authorized discovery recognising known devices

Bugs found by the lab and fixed: pysnmp needs `cryptography` ≥ the version providing `hazmat.decrepit` for SNMPv3 privacy; real pysnmp error texts ("Unknown USM user", "Wrong SNMP PDU digest") were not classified as auth failures; `String.format` followed the French locale in alert texts; device cache delayed `poll-now` on new devices; the internal HTTP client (HttpURLConnection) could not send PATCH, so inventory status was never updated; discovered hosts without SNMP crashed the job refresh (`Set.of(..).contains(null)`).

## Phase 5 — AI & anomaly detection
- [x] Preprocessing (pandas): cleaning, median-step resampling, short-gap interpolation only, minimum 30 points, explicit skip reasons
- [x] Detectors: robust z-score (median / MAD), EWMA band with 3-sample persistence (no look-ahead), Isolation Forest on whitened multi-metric data (score > 0.5 AND Mahalanobis χ² guard), availability change, repeated interface errors; upward-only metrics (latency, loss, CPU, errors) never flag improvements
- [x] Scoring 0–1, severity, human-readable explanation with baseline and expected range, stable fingerprint device|interface|metric|direction
- [x] monitoring-service: scheduled analysis (5-min buckets over 24 h, batches of 20 devices), upsert by fingerprint (one ACTIVE anomaly, occurrences counted, severity only escalates), ANOMALY alert without automatic incident, clearing when behaviour is back to normal (not when a series was merely skipped), SSE `anomaly.detected`, `POST /monitoring/anomalies/analyze`
- [x] Verified 2026-12-03: 34 Pytest incl. zero false positives on 25 devices × 4 healthy diurnal metrics and a multivariate case invisible to univariate detectors · AnomalyService integration test (create / update without duplicate / escalate / clear / skipped ≠ cleared)
- [x] Lab end-to-end 2026-12-03 with the real Python model: 18/18 (injected 24 h CPU history labelled SIMULATED → z-score anomaly 16.6σ, same anomaly updated on re-analysis, one ANOMALY alert, no automatic incident)

## Phase 6 — Integration
- [x] `scripts/dev-stack.sh`: persistent real stack for UI work (Docker lab 192.168.77.0/24 with 3 net-snmp agents incl. 180 ms netem + a dead address, collector, PostgreSQL on a named volume, 7 JVMs, gateway :18080), API seeding (4 devices, credential, authorized lab network, 3 links), secrets generated once into gitignored `.dev-stack.env`, refuses to start over a running stack, kills the Windows process tree on exit (verified: SIGTERM → 0 JVM, 0 container left; a hard kill of the bash process skips the trap — the port check then refuses a second start)
- [x] Frontend live mode: `npm run dev:live` (`.env.live`, `vite.config.ts` reads env files with `loadEnv`); mock API loaded by dynamic import only when `VITE_USE_MOCKS=true` — absent from the production bundle
- [x] Read paths walked against the real backend (overview, topology, monitoring, interfaces, anomalies, devices list, device detail, discovery, incidents, analytics, reports, settings): no render error, no failed API call
- [x] Write paths exercised in the UI on the live stack, no 4xx/5xx: device create (201) + edit (PUT 200); connectivity dialog (ICMP + "SNMP OK — sysName"); discovery on the authorized lab range with SNMP → import of a host; alert rule created → real RULE alert fired on lab-linux-1; user created; authorized network added; audit log shows each action
- [x] Incident lifecycle in the UI on the auto-incident of `lab-dead`: acknowledge → comment → assign → start work → resolve (with note) → close
- [x] Contract fixes found by the walk: Java `null` vs optional fields (normalised at the HTTP boundary — crashed the topology); data-source labelling (an aggregate is SIMULATED as soon as one contributing series is; availability is always REAL; analytics no longer hides simulated series behind REAL; hard-coded "Simulated" badges replaced by the plotted series' source); connectivity test now performs the documented SNMP `system` read; device detail CPU/memory chart gated on data instead of on the credential; incident title no longer repeats the device name; SSE contract aligned with what is emitted (`alert.raised` removed, anomaly event = summary); expected range clamped at 0
- [x] SSE live updates: one shared stream per tab (`useLiveEvents`), debounced refresh of overview / devices / device detail / topology / monitoring / incidents / anomalies, toasts for down / degraded / recovered / anomaly. Verified live: `docker stop lab-switch-1` → DOWN + toast + list refreshed in ~40 s; restart → "recovered" + UP
- [x] Simulation lab + demo history: `--demo-history` writes 24 h of CPU/memory for `lab-linux-1` only (no SNMP credential, so never mixed with a real series) with a final CPU spike, `source = SIMULATED`, shown with the *Simulated* badge; the anomaly detector finds it from the UI
- [x] Startup races removed: scripts wait for real gateway routes (probe without consuming the strict login rate limit) instead of fixed sleeps
- [x] Verified 2026-12-03: `./mvnw install` 84 tests green (incident title assertion added since, incident-service re-run green) · pytest 35 green (lab SNMP tests not re-run this phase) · `scripts/backend-smoke.sh` 22/22 · `scripts/lab-e2e.sh` 20/20 (with the new gateway wait) · `npm run build` OK · mock mode still boots (overview, anomalies, monitoring, topology, analytics)
- [x] ~~Not exercised in the UI this phase: Register page, SNMP credential creation form, deletions from the UI~~ → exercised in Phase 7 on the Compose deployment (see below)

## Phase 7 — Testing & deployment
- [x] Pytest suite: 35 green (`docker build --target test`; the lab SNMP test needs a running agent and is covered by the lab scripts) · JUnit: `./mvnw install` 86 tests, 0 failures, 0 skipped (unit + Testcontainers integration) · API integration: `scripts/backend-smoke.sh` (22 checks), `scripts/lab-e2e.sh` (20 checks, real lab), new `scripts/compose-check.sh` (12 checks against the deployed stack)
- [x] Dockerfiles: `backend/Dockerfile` (one Maven reactor build shared by the 7 images, JRE 17 runtime, non-root, health check on `/actuator/health`), `frontend/Dockerfile` (Vite build with mocks off → unprivileged nginx: SPA fallback, `/api` proxy, SSE unbuffered, security headers), `python-monitoring/Dockerfile` (existing, `runtime` stage)
- [x] `docker-compose.yml`: PostgreSQL with init roles + volume, Eureka, gateway, 5 services, collector, frontend; health checks and `depends_on: service_healthy`; only frontend and gateway published; memory limits; images built locally only (`pull_policy: build`); profile `lab` (3 net-snmp agents, netem latency, traffic generator on 172.31.77.0/24)
- [x] `.env.example` reconciled with the variables the services actually read (removed `SIMULATION_ENABLED` and `MONITORING_SCHEDULER_THREADS`, which nothing used; added polling / anomaly / network settings); `docs/ARCHITECTURE.md` §6 and security model updated to what compose really runs (no separate netem container, ping-based traffic, plain HTTP → TLS proxy advised)
- [x] Fixes found by the deployment: per-IP rate limiting behind nginx (`X-Forwarded-For` honoured only from the nginx container's fixed IP, `GATEWAY_TRUSTED_PROXIES`, unit-tested; verified a forged header sent straight to the gateway is still limited at 10 logins); browser sign-in through nginx answered 403 (nginx rewrote `Host`, the gateway saw a cross-origin request) → `Host` forwarded, checked by `compose-check.sh`; connectivity-test audit rows were never written (read-only transaction) → fixed, row verified in `inventory.audit_event`; SSE client disconnects no longer logged as server errors; fixed IP of the frontend could be taken by another container → `ip_range` for dynamic addresses
- [x] README: Docker Compose deployment (setup, required secrets, containers and ports, lab profile, operations, troubleshooting) and Python test instructions
- [x] Verified 2026-12-03 on Docker Desktop 29 / Compose v5: `docker compose --profile lab up -d --build` from clean images → 10/10 containers healthy; `scripts/compose-check.sh` 12/12; in the browser through nginx (port 13000): sign-in, overview on real data, live indicator connected, `docker stop` of `lab-switch-1` → WARNING then DOWN pushed live into the overview KPIs (toast not captured on screen this time)
- [x] Remaining UI flows walked through nginx on the Compose stack: SNMPv3 credential created from the form (201, secrets masked in the list) and deleted (204); deleting a credential still used by devices refused (409, list unchanged); device deleted from the list (204, toast); Register page → account created (201) as VIEWER and signed in; no unexpected console error
- [x] `.env.example`: required secrets left empty so `docker compose up` stops with "… is required" instead of starting with placeholder secrets (checked with `docker compose --env-file .env.example config`)
- [x] Re-run after this phase's backend changes: `scripts/lab-e2e.sh` 20/20 · `scripts/backend-smoke.sh` 22/22 after two fixes it exposed — an unregistered auth-service made incident assignment answer 500 instead of 502 "Directory unavailable" (load-balancer `IllegalStateException` now mapped, `RestUserDirectoryTest`), and the startup wait now also requires `monitoring/overview` (service-to-service Eureka caches); the smoke scenario retries the assignment while it answers 502 · JUnit 87 (86 full `./mvnw install` + 1 incident-service test run with `-pl incident-service -am`)
- [x] ~~Not provided: TLS termination, CI pipeline, image registry~~ → Phase 8. Still not provided: multi-host deployment (Kubernetes / Swarm)

## Phase 8 — TLS, CI and image registry
- [x] HTTPS front end: compose profile `tls` (Caddy 2.10, `infra/tls/Caddyfile`): local CA for `localhost`, ACME for a public `TLS_DOMAIN`, `local_certs` option, explicit HTTP → HTTPS redirect keeping a non-default `HTTPS_PORT` (Caddy's automatic redirect dropped it), HSTS max-age configurable (0 by default), `Server` header removed, SSE flushed, HTTP/3 off (UDP not published), plain-HTTP health listener for the container check; `FRONTEND_BIND` / `GATEWAY_BIND` to keep the plain-HTTP ports on loopback
- [x] Gateway fix found while designing it: behind two proxies the rate-limit key was the TLS proxy's address (right-most `X-Forwarded-For` entry), so every user would have shared one login quota. `clientIp` now walks the chain right to left skipping trusted proxies (`ClientIpTest`: chained proxies, forged entries, empty hops); compose trusts nginx and the TLS proxy (`TLS_PROXY_IP`); the HTTPS origin is added to the gateway CORS origins
- [x] `scripts/generate-env.sh`: `.env` from `.env.example` with random secrets (refuses to overwrite)
- [x] `scripts/compose-check.sh` checks the `tls` profile when it runs: UI over HTTPS, redirect with port, HSTS + security headers, login from the HTTPS origin, SSE over HTTPS
- [x] Verified 2026-12-14 on Docker Desktop 29: `docker compose --profile lab --profile tls up -d --build` with a generated `.env` → `compose-check.sh` 17/17; login rate limit per client behind Caddy + nginx: a container on the core network got 429 after 10 attempts over HTTPS while the host still signed in (200)
- [~] GitHub Actions `ci.yml`: frontend build, `./mvnw verify` (Testcontainers), Pytest, Compose end to end with `lab` + `tls` and `compose-check.sh`
- [~] GitHub Actions `images.yml`: 10 images to `ghcr.io/<owner>/netguardian-*` (`edge` + `sha-*` from master, semver + `latest` from `v*` tags; pull requests touching a Dockerfile build without pushing); `docker-compose.ghcr.yml` runs the stack from those images (`docker compose config` checked; pulling needs a first publication)
