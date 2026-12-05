# NetGuardian — REST API Contracts (v1)

Public base URL: `http://<gateway>/api`. All endpoints except login/register require
`Authorization: Bearer <jwt>`. JSON, camelCase, ISO-8601 UTC timestamps, UUID ids.
The frontend types in `frontend/src/types/` mirror this document one-to-one — change both together.

## Common shapes

> **Optional fields.** `field?: T` means "may be absent". The Java services serialise an absent value as JSON `null`;
> the SPA's HTTP client normalises `null` object properties to absent (`frontend/src/services/httpApi.ts`), except the
> two fields typed `| null` on purpose: `Point.value` (gap in a series) and `Kpi.previous` (no previous period).
> **Data source.** Every series carries `source`. An aggregate (`/monitoring/metrics/aggregate`, analytics network
> series) is `SIMULATED` as soon as one contributing series is simulated — simulated data is never hidden behind a
> `REAL` label. `availability_pct` is computed from ICMP check results and is always `REAL`.

```ts
type UUID = string; type Instant = string;                 // "2026-12-01T10:15:30Z"
type Role = 'ADMIN' | 'NETWORK_ADMIN' | 'NETWORK_OPERATOR' | 'VIEWER';
type DeviceType = 'ROUTER'|'SWITCH'|'FIREWALL'|'SERVER'|'ACCESS_POINT'|'LINUX_HOST'|'VIRTUAL_MACHINE';
type DeviceStatus = 'UP' | 'DOWN' | 'WARNING' | 'UNKNOWN';
type Severity = 'INFO' | 'WARNING' | 'HIGH' | 'CRITICAL';
type IncidentStatus = 'OPEN'|'ACKNOWLEDGED'|'IN_PROGRESS'|'RESOLVED'|'CLOSED';
type DataSource = 'REAL' | 'SIMULATED';
type Environment = 'PRODUCTION' | 'LAB';

interface Page<T> { content: T[]; page: number; size: number; totalElements: number; totalPages: number }
// Query: ?page=0&size=20&sort=name,asc   (size max 200)
// Array parameters are comma-separated: ?status=OPEN,ACKNOWLEDGED  ?deviceIds=a,b  ?keys=k1,k2

interface Problem {                     // RFC 7807, every 4xx/5xx
  type: string; title: string; status: number; detail?: string; instance?: string;
  errors?: { field: string; message: string }[];   // validation failures
  requestId?: string;
}

interface TimeRange { from: Instant; to: Instant }   // query params ?from=&to=  (default last 24 h)
interface Point { ts: Instant; value: number | null; min?: number; max?: number }  // rollups: value = avg
interface Series { metricKey: string; unit: string; source: DataSource;
                   resolution: 'raw'|'5m'|'1h'; deviceId: UUID | 'network'; interfaceId?: UUID;
                   label?: string;                // display name, e.g. "sw-core-01 in"
                   points: Point[] }
```

Sort keys are **semantic, not raw column order** — the server must reproduce them:

| Resource | Key | Meaning |
|---|---|---|
| devices | `status` | DOWN → WARNING → UNKNOWN → UP |
| devices | `ipAddress` | numeric IPv4 order (`inet` comparison), not text |
| devices | `site` | site name |
| incidents, alerts | `severity` | `asc` = CRITICAL → HIGH → WARNING → INFO |
| incidents | `durationSeconds` | computed: `coalesce(resolved_at, now()) - opened_at` |

Errors: `400` validation · `401` missing/invalid token · `403` role · `404` · `409` conflict
(duplicate name/IP, optimistic lock, illegal state transition) · `422` business rule
(e.g. discovery range not authorized) · `429` rate limited · `502/504` collector failure/timeout.

---

## auth-service

| Method | Path | Role | Body → Response |
|---|---|---|---|
| POST | `/auth/login` | public | `{username, password}` → `AuthResponse` |
| POST | `/auth/register` | public (`REGISTRATION_ENABLED`) | `{username, email, fullName, password}` → `AuthResponse` (role VIEWER) |
| GET | `/auth/me` | any | → `User` |
| PUT | `/auth/me` | any | `{email, fullName, preferences}` → `User` |
| PUT | `/auth/me/password` | any | `{currentPassword, newPassword}` → 204 |
| GET | `/users` | ADMIN | `?q=&role=` → `Page<User>` |
| POST | `/users` | ADMIN | `{username,email,fullName,password,roles[]}` → `User` |
| PUT | `/users/{id}` | ADMIN | `{email,fullName,enabled,roles[]}` → `User` |
| DELETE | `/users/{id}` | ADMIN | → 204 (cannot delete self) |
| GET | `/users/assignable` | OPERATOR+ | → `UserSummary[]` (users with OPERATOR+ roles) |
| GET | `/audit` | ADMIN | `?service=&from=&to=` → `Page<AuditEvent>` (gateway fans out) |

```ts
interface AuditEvent { id: number; service: 'auth'|'inventory'|'monitoring'|'incident'; occurredAt: Instant;
  actorUsername?: string; action: string; resourceType: string; resourceId?: string; clientIp?: string;
  details: Record<string, unknown> }
interface AuthResponse { accessToken: string; tokenType: 'Bearer'; expiresAt: Instant; user: User }
interface User { id: UUID; username: string; email: string; fullName: string; roles: Role[];
                 enabled: boolean; lastLoginAt?: Instant; createdAt: Instant;
                 preferences: { theme?: 'light'|'dark'|'system'; defaultRange?: string } }
interface UserSummary { id: UUID; username: string; fullName: string }
```
Password policy: ≥ 12 chars, at least one letter and one digit.

## device-service

| Method | Path | Role | Notes |
|---|---|---|---|
| GET | `/devices` | any | `?q=` (name/IP prefix) `&type=&status=&siteId=&segmentId=&environment=` + paging → `Page<Device>` |
| GET | `/devices/{id}` | any | → `DeviceDetail` |
| POST | `/devices` | NETWORK_ADMIN+ | `DeviceRequest` → `Device` (201) |
| PUT | `/devices/{id}` | NETWORK_ADMIN+ | `DeviceRequest & {version}` → `Device` |
| DELETE | `/devices/{id}` | NETWORK_ADMIN+ | → 204 (cascades interfaces/links, purges monitoring data) |
| POST | `/devices/{id}/connectivity-test` | OPERATOR+ | → `ConnectivityTestResult` (one-off ICMP + SNMP `system` read when a credential is attached — `snmpOk` absent = not tested; not persisted as history) |
| GET | `/devices/{id}/interfaces` | any | → `DeviceInterface[]` |
| PATCH | `/devices/{id}/interfaces/{ifId}` | NETWORK_ADMIN+ | `{monitored}` |
| GET/POST/PUT/DELETE | `/sites`, `/segments` | read any / write NETWORK_ADMIN+ | |
| GET | `/credentials` | NETWORK_ADMIN+ | → `CredentialSummary[]` (**no secrets**) |
| POST/PUT | `/credentials[/{id}]` | NETWORK_ADMIN+ | `CredentialRequest` (write-only secrets; omitted secret = keep) |
| DELETE | `/credentials/{id}` | NETWORK_ADMIN+ | 409 if referenced and `?force` absent |
| GET | `/topology` | any | `?siteId=&segmentId=&type=` → `Topology` |
| POST/PUT/DELETE | `/topology/links[/{id}]` | NETWORK_ADMIN+ | `LinkRequest` |
| GET/POST/DELETE | `/authorized-networks[/{id}]` | read NETWORK_ADMIN+, write ADMIN | `{cidr, description}` |
| POST | `/discovery/jobs` | NETWORK_ADMIN+ | `DiscoveryRequest` → `DiscoveryJob` (202) |
| GET | `/discovery/jobs` · `/discovery/jobs/{id}` | NETWORK_ADMIN+ | → `DiscoveryJob` (+ `hosts: DiscoveredHost[]`) |
| POST | `/discovery/jobs/{id}/cancel` | NETWORK_ADMIN+ | |
| POST | `/discovery/jobs/{id}/import` | NETWORK_ADMIN+ | `{hosts:[{hostId, name, type, siteId?, credentialId?}]}` → `Device[]` |

```ts
interface Device { id: UUID; name: string; ipAddress: string; macAddress?: string; type: DeviceType;
  manufacturer?: string; model?: string; operatingSystem?: string;
  site?: {id: UUID; name: string}; segment?: {id: UUID; name: string; cidr: string};
  description?: string; credential?: {id: UUID; name: string; snmpVersion: 'V2C'|'V3'};
  environment: Environment; monitoringEnabled: boolean; status: DeviceStatus;
  lastSuccessfulCheck?: Instant; lastStatusChange?: Instant; createdAt: Instant; updatedAt: Instant; version: number }
interface DeviceDetail extends Device { sysName?: string; sysDescr?: string; sysObjectId?: string;
  uptimeSeconds?: number; interfaceCount: number; openIncidentCount: number }
interface DeviceRequest { name: string; ipAddress: string; macAddress?: string; type: DeviceType;
  manufacturer?: string; model?: string; operatingSystem?: string; siteId?: UUID; segmentId?: UUID;
  description?: string; credentialId?: UUID; environment: Environment; monitoringEnabled: boolean }
interface Site { id: UUID; name: string; address?: string; description?: string }
interface Segment { id: UUID; name: string; cidr: string; vlanId?: number; siteId?: UUID; description?: string }
interface ConnectivityTestResult { deviceId: UUID; reachable: boolean; packetsSent: number; packetsReceived: number;
  packetLossPct: number; rttMinMs?: number; rttAvgMs?: number; rttMaxMs?: number;
  snmpOk?: boolean;              // undefined when the device has no credential
  sysName?: string; error?: string; testedAt: Instant; source: DataSource }
interface DeviceInterface { id: UUID; deviceId: UUID; ifIndex: number; name: string; description?: string;
  alias?: string; speedBps?: number; macAddress?: string; adminStatus: 'UP'|'DOWN'|'TESTING'|'UNKNOWN';
  operStatus: string; monitored: boolean; lastChange?: Instant;
  // live rates are not here: see InterfaceStatus (monitoring-service)
}
interface CredentialSummary { id: UUID; name: string; snmpVersion: 'V2C'|'V3'; port: number;
  v3Username?: string; securityLevel?: string; authProtocol?: string; privProtocol?: string;
  hasCommunity: boolean; hasAuthKey: boolean; hasPrivKey: boolean; usedByDevices: number }
interface CredentialRequest { name: string; snmpVersion: 'V2C'|'V3'; port?: number; community?: string;
  v3Username?: string; securityLevel?: 'NO_AUTH_NO_PRIV'|'AUTH_NO_PRIV'|'AUTH_PRIV';
  authProtocol?: string; authKey?: string; privProtocol?: string; privKey?: string }
interface Topology { nodes: TopologyNode[]; links: TopologyLink[] }
interface LinkRequest { sourceDeviceId: UUID; targetDeviceId: UUID; sourceInterface?: string; targetInterface?: string;
  linkType: 'ETHERNET'|'FIBER'|'WIRELESS'|'VPN'|'VIRTUAL'; bandwidthBps?: number; description?: string }
interface AuthorizedNetwork { id: UUID; cidr: string; description: string; createdAt: Instant }
interface TopologyNode { deviceId: UUID; name: string; ipAddress: string; type: DeviceType; status: DeviceStatus;
  siteId?: UUID; siteName?: string; segmentId?: UUID; segmentName?: string;
  cpuUtilPct?: number; availabilityPct24h?: number; environment: Environment }
interface TopologyLink { id: UUID; sourceDeviceId: UUID; targetDeviceId: UUID; sourceInterface?: string;
  targetInterface?: string; linkType: string; bandwidthBps?: number;
  status: 'UP'|'DOWN'|'DEGRADED'|'UNKNOWN' }  // from endpoint statuses + interface oper status
interface DiscoveryRequest { cidr: string; useSnmp: boolean; credentialId?: UUID;
  timeoutMs?: number /*100-10000*/; rateLimitPps?: number /*1-200*/ }
interface DiscoveryJob { id: UUID; cidr: string; status: 'QUEUED'|'RUNNING'|'COMPLETED'|'FAILED'|'CANCELLED';
  useSnmp: boolean; totalHosts: number; scannedHosts: number; foundHosts: number; createdAt: Instant;
  startedAt?: Instant; finishedAt?: Instant; errorMessage?: string; hosts?: DiscoveredHost[] }
interface DiscoveredHost { id: UUID; ipAddress: string; macAddress?: string; hostname?: string; rttMs?: number;
  sysName?: string; sysDescr?: string; vendor?: string; suggestedType?: DeviceType;
  typeConfidence?: 'HIGH'|'MEDIUM'|'LOW'; status: 'NEW'|'IMPORTED'|'IGNORED'|'ALREADY_KNOWN' }
```

## monitoring-service

| Method | Path | Role | Notes |
|---|---|---|---|
| GET | `/monitoring/health` | any | → `CollectorHealth` (`{status: ok\|degraded\|down, mode, lastPollAt, pollingDevices}`) |
| GET | `/monitoring/overview` | any | `?environment=&from=&to=` → `OverviewKpis` |
| GET | `/monitoring/states` | any | → `DeviceMonitoringState[]` (all devices, monitoring page) |
| GET | `/monitoring/transitions` | any | `?from=&to=&environment=` → `StatusTransition[]` (all devices, newest first) |
| GET | `/monitoring/devices/{id}/config` | any | → `MonitoringConfig` |
| PUT | `/monitoring/devices/{id}/config` | NETWORK_ADMIN+ | `MonitoringConfig` |
| GET | `/monitoring/devices/{id}/state` | any | → `DeviceMonitoringState` |
| GET | `/monitoring/devices/{id}/checks` | any | `?type=ICMP&from=&to=` → `Page<MonitoringCheck>` |
| GET | `/monitoring/devices/{id}/transitions` | any | → `StatusTransition[]` |
| POST | `/monitoring/devices/{id}/poll-now` | OPERATOR+ | triggers ICMP (+SNMP when configured) now → 202; 404 unknown device, 502 collector/device-service unreachable |
| GET | `/monitoring/metrics` | any | `?deviceId=&interfaceId=&keys=icmp.rtt_avg_ms,icmp.loss_pct&from=&to=` → `Series[]` |
| GET | `/monitoring/metrics/aggregate` | any | `?keys=&agg=avg\|p95\|sum\|max&scope=all\|wan&environment=` → `Series[]` (dashboard charts; key `availability_pct` = % of successful ICMP checks per bucket; `scope=wan` limits interface keys to interfaces of FIREWALL and ROUTER devices — edge approximation) |
| GET | `/monitoring/interfaces` | any | `?deviceId=&status=&minUtil=` → `InterfaceStatus[]` |
| GET | `/monitoring/interfaces/{ifId}/events` | any | → `InterfaceEvent[]` |
| GET/POST/PUT/DELETE | `/monitoring/rules[/{id}]` | read any / write NETWORK_ADMIN+ | `MonitoringRule` |
| GET | `/monitoring/anomalies` | any | `?deviceId=&status=ACTIVE&severity=&from=&to=` → `Page<Anomaly>` |
| POST | `/monitoring/anomalies/analyze` | NETWORK_ADMIN+ | `{deviceId?}` run analysis now → `Anomaly[]` created or updated (502 when the analyzer is unreachable) |
| GET | `/monitoring/stream` | any | SSE: `device.status`, `check.completed`, `anomaly.detected` (`text/event-stream`; the SPA reads it with `fetch` + `ReadableStream` so the bearer token stays in the `Authorization` header, never in the URL) |

```ts
interface Kpi { value: number; previous: number | null; status: 'good'|'warning'|'critical'|'neutral' }
interface OverviewKpis { range: TimeRange; totalDevices: Kpi; devicesUp: Kpi; devicesDown: Kpi;
  devicesWarning: Kpi; activeIncidents: Kpi; avgAvailabilityPct: Kpi;
  statusDistribution: Record<DeviceStatus, number>; alertsBySeverity: Record<Severity, number>;
  dataSources: DataSource[] }
interface MonitoringConfig { icmpEnabled: boolean; icmpIntervalS: number; icmpTimeoutMs: number;
  icmpPacketCount: number; snmpEnabled: boolean; snmpIntervalS: number; snmpTimeoutMs: number;
  snmpRetries: number; failureThreshold: number; recoveryThreshold: number;
  latencyWarningMs: number; lossWarningPct: number; version: number }
interface DeviceMonitoringState { deviceId: UUID; status: DeviceStatus; consecutiveFailures: number;
  consecutiveSuccesses: number; lastCheckAt?: Instant; lastSuccessAt?: Instant;
  lastStatusChangeAt?: Instant; lastRttMs?: number; lastLossPct?: number; availabilityPct24h?: number }
interface MonitoringCheck { id: number; deviceId: UUID; type: 'ICMP'|'SNMP'; startedAt: Instant;
  durationMs: number; success: boolean; packetsSent?: number; packetsReceived?: number;
  packetLossPct?: number; rttMinMs?: number; rttAvgMs?: number; rttMaxMs?: number;
  errorCode?: string; errorMessage?: string; source: DataSource }
interface StatusTransition { deviceId: UUID; deviceName?: string; fromStatus: DeviceStatus; toStatus: DeviceStatus;
  reason: string; occurredAt: Instant }
interface InterfaceStatus extends DeviceInterface { deviceName: string; inBps?: number; outBps?: number;
  utilInPct?: number; utilOutPct?: number; inErrorsPerS?: number; outErrorsPerS?: number;
  inDiscardsPerS?: number; outDiscardsPerS?: number; lastSampleAt?: Instant; source?: DataSource }
interface InterfaceEvent { interfaceId: UUID; adminStatus: string; operStatus: string; occurredAt: Instant }
interface MonitoringRule { id: UUID; name: string; metricKey: string; comparator: 'GT'|'GTE'|'LT'|'LTE';
  threshold: number; sustainS: number; severity: Severity; deviceType?: DeviceType; deviceId?: UUID;
  autoIncident: boolean; enabled: boolean }
interface CollectorHealth { status: 'ok'|'degraded'|'down'; mode: 'mock'|'live'; lastPollAt?: Instant; pollingDevices: number }
type StreamEvent =                                   // `data:` payload of each SSE message
  | { type: 'device.status'; deviceId: UUID; deviceName: string; from: DeviceStatus; to: DeviceStatus; at: Instant }
  | { type: 'check.completed'; deviceId: UUID; success: boolean; rttMs?: number; at: Instant }
  | { type: 'anomaly.detected'; anomaly: { id: UUID; deviceId: UUID; metricKey: string; severity: Severity; explanation: string } }
  // Alerts live in incident-service and are not pushed on this stream: the SPA refreshes alert/incident lists when a
  // `device.status` or `anomaly.detected` event arrives. One shared stream per browser tab (frontend/src/hooks/useLiveEvents.ts).
interface Anomaly { id: UUID; deviceId: UUID; deviceName: string; interfaceId?: UUID; metricKey: string;
  method: 'ISOLATION_FOREST'|'ZSCORE'|'EWMA'|'THRESHOLD'|'AVAILABILITY_CHANGE';
  observedValue: number; baselineValue?: number; expectedLow?: number; expectedHigh?: number;
  score?: number; severity: Severity; explanation: string; status: 'ACTIVE'|'CLEARED';
  firstDetectedAt: Instant; lastDetectedAt: Instant; occurrenceCount: number; alertId?: UUID; source: DataSource }
```

## incident-service

| Method | Path | Role | Notes |
|---|---|---|---|
| GET | `/alerts` | any | `?status=&severity=&deviceId=&from=&to=` → `Page<Alert>` |
| POST | `/alerts/{id}/acknowledge` | OPERATOR+ | |
| POST | `/alerts/{id}/resolve` | OPERATOR+ | |
| POST | `/alerts/{id}/incident` | OPERATOR+ | create incident from alert (or `{incidentId}` to link) |
| GET | `/incidents` | any | `?status=OPEN,ACKNOWLEDGED,IN_PROGRESS&severity=&deviceId=&assigneeId=&from=&to=&q=` → `Page<Incident>` — `status` accepts several values; `from`/`to` only restrict RESOLVED/CLOSED incidents (open ones are always listed); `q` matches title, number and device name |
| POST | `/incidents` | OPERATOR+ | `{title, description?, severity, deviceId?, assigneeId?}` |
| GET | `/incidents/{id}` | any | → `IncidentDetail` |
| PATCH | `/incidents/{id}` | OPERATOR+ | `{title?, description?, version}` |
| POST | `/incidents/{id}/status` | OPERATOR+ | `{status, note?}` — legal transitions only (409 otherwise) |
| POST | `/incidents/{id}/severity` | OPERATOR+ | `{severity, reason?}` |
| POST | `/incidents/{id}/assign` | OPERATOR+ | `{assigneeId \| null}` |
| GET/POST | `/incidents/{id}/comments` | read any / write OPERATOR+ | `{body}` |
| PUT/DELETE | `/incidents/{id}/comments/{cid}` | author (or ADMIN for delete) | |
| GET | `/incidents/stats` | any | `?from=&to=` → `{open, bySeverity, mttrMinutes, createdPerDay: Point[]}` |

Lifecycle: `OPEN → ACKNOWLEDGED → IN_PROGRESS → RESOLVED → CLOSED`; also `OPEN → IN_PROGRESS`,
`OPEN|ACKNOWLEDGED|IN_PROGRESS → RESOLVED`, `RESOLVED → IN_PROGRESS` (reopen). `CLOSED` is final.

```ts
interface Alert { id: UUID; fingerprint: string; source: 'RULE'|'STATUS'|'ANOMALY'|'MANUAL'; severity: Severity;
  status: 'FIRING'|'ACKNOWLEDGED'|'RESOLVED'; title: string; message?: string; deviceId?: UUID;
  deviceName?: string; metricKey?: string; observedValue?: number; thresholdValue?: number;
  firstSeenAt: Instant; lastSeenAt: Instant; occurrenceCount: number; acknowledgedBy?: string;
  incidentId?: UUID; incidentNumber?: number; dataSource: DataSource }
interface Incident { id: UUID; number: number; title: string; severity: Severity; status: IncidentStatus;
  origin: 'AUTOMATIC'|'MANUAL'; deviceId?: UUID; deviceName?: string;
  assignee?: UserSummary; openedAt: Instant; acknowledgedAt?: Instant; resolvedAt?: Instant;
  closedAt?: Instant; durationSeconds: number; alertCount: number; version: number }
interface IncidentDetail extends Incident { description?: string; resolutionNote?: string;
  createdBy?: string; alerts: Alert[]; comments: Comment[]; timeline: TimelineEvent[] }
interface Comment { id: UUID; authorId: UUID; authorUsername: string; body: string; createdAt: Instant; editedAt?: Instant }
interface TimelineEvent { id: number; type: 'CREATED'|'STATUS_CHANGED'|'SEVERITY_CHANGED'|'ASSIGNED'|
  'UNASSIGNED'|'COMMENTED'|'ALERT_LINKED'|'ALERT_RESOLVED'; actor: string; fromValue?: string;
  toValue?: string; details?: Record<string, unknown>; occurredAt: Instant }
```

## analytics-service

| Method | Path | Role | Response |
|---|---|---|---|
| GET | `/analytics/availability` | any | `?from=&to=&deviceIds=&type=` → `AvailabilityRow[]` |
| GET | `/analytics/uptime-summary` | any | → `{networkAvailabilityPct, totalDowntimeMinutes, outages: number, series: Point[]}` |
| GET | `/analytics/bandwidth` | any | `?from=&to=&deviceIds=&interfaceIds=` → `Series[]` + top talkers |
| GET | `/analytics/latency` · `/analytics/packet-loss` | any | → `Series[]` |
| GET | `/analytics/interface-utilization` | any | → `{interfaceId, deviceName, name, avgPct, p95Pct, maxPct}[]` |
| GET | `/analytics/device-comparison` | any | `?deviceIds=a,b,c&metrics=` → `{deviceId, name, metrics: Record<string, {avg,p95,max}>}[]` |
| GET | `/analytics/incidents` | any | → `{frequency: Point[], bySeverity, byDevice, mttrMinutes, mttaMinutes}` |
| GET | `/analytics/compare` | any | `?metric=&from=&to=&compareFrom=&compareTo=` → `{current: Series, previous: Series, deltaPct}` |
| GET | `/reports/{type}.csv` | any | `type ∈ availability, bandwidth, latency, packet-loss, interfaces, incidents` · `text/csv` |

```ts
interface AvailabilityRow { deviceId: UUID; deviceName: string; type: DeviceType;
  availabilityPct: number; downtimeMinutes: number; outages: number; avgRttMs?: number; avgLossPct?: number }
```
Availability = successful ICMP checks / total checks in range (checks while monitoring disabled excluded).

---

## Internal contracts (not routed by the gateway; header `X-Internal-Token`)

| Caller → Callee | Endpoint | Purpose |
|---|---|---|
| monitoring → device | `GET /internal/devices/monitorable` | devices with `monitoringEnabled`, ip, type, credentialId |
| monitoring → device | `GET /internal/devices` | all devices (`Device` shape) for KPIs, names and environment filtering |
| monitoring → device | `GET /internal/interfaces?deviceId=` | interfaces with `deviceName` (InterfaceStatus base) |
| device → monitoring | `GET /internal/monitoring/summary` | `[{deviceId, cpuUtilPct, availabilityPct24h}]` for topology nodes |
| device → incident | `GET /internal/incidents/open-count?deviceId=` | number of non-resolved incidents |
| monitoring → incident | `GET /internal/summary?previousAt=` | `{openIncidents, openIncidentsAt, criticalOpen, alertsBySeverity}` for overview KPIs |
| incident → auth | `GET /internal/users/{id}` | `{id, username, fullName, enabled, roles}` — assignee validation |
| auth → every service | `GET /internal/audit?from=&to=&limit=` | that service's audit trail, merged into `GET /api/audit` |
| monitoring → device | `GET /internal/credentials/{id}/secret` | decrypted SNMP credential (never logged) |
| monitoring → device | `PATCH /internal/devices/{id}/status` | `{status, lastSuccessfulCheck, lastStatusChange}` |
| monitoring → device | `PUT /internal/devices/{id}/snmp-inventory` | sys group + interface table upsert |
| device → monitoring | `DELETE /internal/monitoring/devices/{id}` | purge on device delete |
| monitoring → incident | `POST /internal/alerts` | `{fingerprint, source, severity, title, message, deviceId, deviceName, metricKey, observedValue, thresholdValue, ruleId?, anomalyId?, autoIncident, dataSource}` → upsert |
| monitoring → incident | `POST /internal/alerts/{fingerprint}/resolve` | condition cleared |
| device → python | `POST /api/discovery/start`, `GET /api/discovery/jobs/{jobId}` | discovery |

## Python monitoring service (FastAPI, internal :8000, header `X-Internal-Token`)

```http
POST /api/monitoring/icmp/check
{ "targets": [{"deviceId": "uuid", "ip": "192.168.77.10"}], "count": 4, "timeoutMs": 1000, "intervalMs": 200 }
→ { "results": [{ "deviceId": "uuid", "ip": "...", "reachable": true, "packetsSent": 4, "packetsReceived": 4,
     "packetLossPct": 0.0, "rttMinMs": 0.31, "rttAvgMs": 0.42, "rttMaxMs": 0.61,
     "startedAt": "...", "durationMs": 612, "error": null, "source": "REAL" }] }

GET  /api/monitoring/icmp/history/{deviceId}       → last N results kept in memory (debug)

POST /api/monitoring/snmp/collect
{ "deviceId": "uuid", "ip": "...", "timeoutMs": 2000, "retries": 1, "profile": ["system","interfaces","host"],
  "credential": { "version": "V3", "port": 161, "username": "ng", "securityLevel": "AUTH_PRIV",
                  "authProtocol": "SHA256", "authKey": "***", "privProtocol": "AES128", "privKey": "***" } }
→ { "deviceId": "uuid", "collectedAt": "...", "durationMs": 340, "success": true, "source": "REAL",
    "system": { "sysDescr": "...", "sysObjectId": "...", "sysName": "...", "sysUpTimeTicks": 123456, "sysLocation": "..." },
    "interfaces": [{ "ifIndex": 2, "name": "eth0", "descr": "...", "alias": "", "type": 6, "mtu": 1500,
       "speedBps": 1000000000, "mac": "02:42:..", "adminStatus": "UP", "operStatus": "UP",
       "counters": { "inOctets": {"value": "123", "bits": 64}, "outOctets": {...}, "inErrors": {...},
                     "outErrors": {...}, "inDiscards": {...}, "outDiscards": {...} },
       "counterDiscontinuityTime": 0 }],
    "host": { "cpuUtilPct": 12.5, "memUtilPct": 41.0 },
    "unsupported": ["1.3.6.1.2.1.25.3.3.1.2"], "error": null }

GET  /api/monitoring/snmp/interfaces/{deviceId}    → last collection for the device (debug; 404 when none)
     errorCode ∈ TIMEOUT | AUTH_FAILURE | NO_SUCH_OBJECT | SNMP_ERROR | INTERNAL — counters are decimal strings (Counter64)
POST /api/discovery/jobs/{jobId}/cancel           → 204

POST /api/discovery/start   { "jobId": "uuid", "cidr": "192.168.77.0/24", "timeoutMs": 1000, "ratePps": 20,
                              "snmp": null | { credential } }          → 202 { "jobId", "status": "RUNNING", "totalHosts" }
GET  /api/discovery/jobs/{jobId} → { "jobId", "status", "totalHosts", "scannedHosts",
                                     "hosts": [{ ip, mac?, hostname?, rttMs, sysName?, sysDescr?, sysObjectId?,
                                                 vendor?, suggestedType?, typeConfidence? }] }

POST /api/ai/anomalies/analyze
{ "series": [{ "deviceId": "uuid", "interfaceId": null, "metricKey": "icmp.rtt_avg_ms", "source": "REAL",
               "points": [{"ts": "...", "value": 1.2}] }],
  "methods": ["ZSCORE","EWMA","ISOLATION_FOREST"], "sensitivity": "medium" }
→ { "anomalies": [{ "deviceId", "interfaceId", "metricKey", "method", "observedValue", "baselineValue",
                    "expectedLow", "expectedHigh", "score", "severity", "detectedAt", "direction": "HIGH",
                    "fingerprint": "dev|if|metric|HIGH", "explanation": "Latency 48.2 ms is 6.1σ above the 24 h baseline (3.1 ± 1.2 ms)",
                    "source": "REAL" }],
    "skipped": [{ "metricKey": "...", "reason": "insufficient data (< 30 points)" }] }
GET  /api/ai/anomalies/{deviceId} → last analysis results for the device (debug)

GET  /health → { "status": "ok", "version", "icmpAvailable": true, "simulation": false }
```
