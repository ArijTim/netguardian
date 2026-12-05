// Mirrors docs/API_CONTRACTS.md one-to-one. Change both together.

export type UUID = string
export type Instant = string

export type Role = 'ADMIN' | 'NETWORK_ADMIN' | 'NETWORK_OPERATOR' | 'VIEWER'
export type DeviceType = 'ROUTER' | 'SWITCH' | 'FIREWALL' | 'SERVER' | 'ACCESS_POINT' | 'LINUX_HOST' | 'VIRTUAL_MACHINE'
export type DeviceStatus = 'UP' | 'DOWN' | 'WARNING' | 'UNKNOWN'
export type Severity = 'INFO' | 'WARNING' | 'HIGH' | 'CRITICAL'
export type IncidentStatus = 'OPEN' | 'ACKNOWLEDGED' | 'IN_PROGRESS' | 'RESOLVED' | 'CLOSED'
export type DataSource = 'REAL' | 'SIMULATED'
export type Environment = 'PRODUCTION' | 'LAB'

export const DEVICE_TYPES: DeviceType[] = ['ROUTER', 'SWITCH', 'FIREWALL', 'SERVER', 'ACCESS_POINT', 'LINUX_HOST', 'VIRTUAL_MACHINE']
export const DEVICE_STATUSES: DeviceStatus[] = ['UP', 'WARNING', 'DOWN', 'UNKNOWN']
export const SEVERITIES: Severity[] = ['CRITICAL', 'HIGH', 'WARNING', 'INFO']
export const INCIDENT_STATUSES: IncidentStatus[] = ['OPEN', 'ACKNOWLEDGED', 'IN_PROGRESS', 'RESOLVED', 'CLOSED']

export interface Page<T> { content: T[]; page: number; size: number; totalElements: number; totalPages: number }
export interface PageQuery { page?: number; size?: number; sort?: string }

export interface Problem {
  type: string; title: string; status: number; detail?: string; instance?: string
  errors?: { field: string; message: string }[]
  requestId?: string
}

export interface TimeRange { from: Instant; to: Instant }
export interface Point { ts: Instant; value: number | null; min?: number; max?: number }
export interface Series {
  metricKey: string; unit: string; source: DataSource; resolution: 'raw' | '5m' | '1h'
  deviceId: UUID; interfaceId?: UUID; label?: string; points: Point[]
}

// ------------------------------------------------------------------ auth
export interface User {
  id: UUID; username: string; email: string; fullName: string; roles: Role[]; enabled: boolean
  lastLoginAt?: Instant; createdAt: Instant
  preferences: { theme?: 'light' | 'dark' | 'system'; defaultRange?: string }
}
export interface UserSummary { id: UUID; username: string; fullName: string }
export interface AuthResponse { accessToken: string; tokenType: 'Bearer'; expiresAt: Instant; user: User }
export interface LoginRequest { username: string; password: string }
export interface RegisterRequest { username: string; email: string; fullName: string; password: string }
export interface UserRequest { username?: string; email: string; fullName: string; password?: string; enabled?: boolean; roles: Role[] }
export interface AuditEvent {
  id: number; service: string; occurredAt: Instant; actorUsername?: string; action: string
  resourceType: string; resourceId?: string; clientIp?: string; details: Record<string, unknown>
}

// ------------------------------------------------------------------ inventory
export interface Ref { id: UUID; name: string }
export interface Site { id: UUID; name: string; address?: string; description?: string }
export interface Segment { id: UUID; name: string; cidr: string; vlanId?: number; siteId?: UUID; description?: string }

export interface Device {
  id: UUID; name: string; ipAddress: string; macAddress?: string; type: DeviceType
  manufacturer?: string; model?: string; operatingSystem?: string
  site?: Ref; segment?: Ref & { cidr: string }
  description?: string; credential?: Ref & { snmpVersion: 'V2C' | 'V3' }
  environment: Environment; monitoringEnabled: boolean; status: DeviceStatus
  lastSuccessfulCheck?: Instant; lastStatusChange?: Instant; createdAt: Instant; updatedAt: Instant; version: number
}
export interface DeviceDetail extends Device {
  sysName?: string; sysDescr?: string; sysObjectId?: string; uptimeSeconds?: number
  interfaceCount: number; openIncidentCount: number
}
export interface DeviceRequest {
  name: string; ipAddress: string; macAddress?: string; type: DeviceType
  manufacturer?: string; model?: string; operatingSystem?: string; siteId?: UUID; segmentId?: UUID
  description?: string; credentialId?: UUID; environment: Environment; monitoringEnabled: boolean
  version?: number
}
export interface DeviceQuery extends PageQuery {
  q?: string; type?: DeviceType; status?: DeviceStatus; siteId?: UUID; segmentId?: UUID; environment?: Environment
}
export type AdminStatus = 'UP' | 'DOWN' | 'TESTING' | 'UNKNOWN'
export type OperStatus = 'UP' | 'DOWN' | 'TESTING' | 'UNKNOWN' | 'DORMANT' | 'NOT_PRESENT' | 'LOWER_LAYER_DOWN'
export interface DeviceInterface {
  id: UUID; deviceId: UUID; ifIndex: number; name: string; description?: string; alias?: string
  speedBps?: number; macAddress?: string; adminStatus: AdminStatus; operStatus: OperStatus
  monitored: boolean; lastChange?: Instant
}
export interface ConnectivityTestResult {
  deviceId: UUID; reachable: boolean; packetsSent: number; packetsReceived: number; packetLossPct: number
  rttMinMs?: number; rttAvgMs?: number; rttMaxMs?: number; snmpOk?: boolean; sysName?: string
  error?: string; testedAt: Instant; source: DataSource
}
export interface CredentialSummary {
  id: UUID; name: string; snmpVersion: 'V2C' | 'V3'; port: number; v3Username?: string
  securityLevel?: 'NO_AUTH_NO_PRIV' | 'AUTH_NO_PRIV' | 'AUTH_PRIV'; authProtocol?: string; privProtocol?: string
  hasCommunity: boolean; hasAuthKey: boolean; hasPrivKey: boolean; usedByDevices: number
}
export interface CredentialRequest {
  name: string; snmpVersion: 'V2C' | 'V3'; port?: number; community?: string; v3Username?: string
  securityLevel?: 'NO_AUTH_NO_PRIV' | 'AUTH_NO_PRIV' | 'AUTH_PRIV'
  authProtocol?: string; authKey?: string; privProtocol?: string; privKey?: string
}
export type LinkType = 'ETHERNET' | 'FIBER' | 'WIRELESS' | 'VPN' | 'VIRTUAL'
export interface TopologyNode {
  deviceId: UUID; name: string; ipAddress: string; type: DeviceType; status: DeviceStatus
  siteId?: UUID; siteName?: string; segmentId?: UUID; segmentName?: string
  cpuUtilPct?: number; availabilityPct24h?: number; environment: Environment
}
export interface TopologyLink {
  id: UUID; sourceDeviceId: UUID; targetDeviceId: UUID; sourceInterface?: string; targetInterface?: string
  linkType: LinkType; bandwidthBps?: number; status: 'UP' | 'DOWN' | 'DEGRADED' | 'UNKNOWN'
}
export interface Topology { nodes: TopologyNode[]; links: TopologyLink[] }
export interface AuthorizedNetwork { id: UUID; cidr: string; description: string; createdAt: Instant }
export interface DiscoveryRequest { cidr: string; useSnmp: boolean; credentialId?: UUID; timeoutMs?: number; rateLimitPps?: number }
export type DiscoveryStatus = 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED'
export interface DiscoveredHost {
  id: UUID; ipAddress: string; macAddress?: string; hostname?: string; rttMs?: number
  sysName?: string; sysDescr?: string; vendor?: string; suggestedType?: DeviceType
  typeConfidence?: 'HIGH' | 'MEDIUM' | 'LOW'; status: 'NEW' | 'IMPORTED' | 'IGNORED' | 'ALREADY_KNOWN'
}
export interface DiscoveryJob {
  id: UUID; cidr: string; status: DiscoveryStatus; useSnmp: boolean; totalHosts: number; scannedHosts: number; foundHosts: number
  createdAt: Instant; startedAt?: Instant; finishedAt?: Instant; errorMessage?: string; hosts?: DiscoveredHost[]
}
export interface ImportHostRequest { hostId: UUID; name: string; type: DeviceType; siteId?: UUID; credentialId?: UUID }

// ------------------------------------------------------------------ monitoring
export type KpiStatus = 'good' | 'warning' | 'critical' | 'neutral'
export interface Kpi { value: number; previous: number | null; status: KpiStatus }
export interface OverviewKpis {
  range: TimeRange; totalDevices: Kpi; devicesUp: Kpi; devicesDown: Kpi; devicesWarning: Kpi
  activeIncidents: Kpi; avgAvailabilityPct: Kpi
  statusDistribution: Record<DeviceStatus, number>; alertsBySeverity: Record<Severity, number>
  dataSources: DataSource[]
}
export interface MonitoringConfig {
  icmpEnabled: boolean; icmpIntervalS: number; icmpTimeoutMs: number; icmpPacketCount: number
  snmpEnabled: boolean; snmpIntervalS: number; snmpTimeoutMs: number; snmpRetries: number
  failureThreshold: number; recoveryThreshold: number; latencyWarningMs: number; lossWarningPct: number
  version: number
}
export interface DeviceMonitoringState {
  deviceId: UUID; status: DeviceStatus; consecutiveFailures: number; consecutiveSuccesses: number
  lastCheckAt?: Instant; lastSuccessAt?: Instant; lastStatusChangeAt?: Instant
  lastRttMs?: number; lastLossPct?: number; availabilityPct24h?: number
}
export interface MonitoringCheck {
  id: number; deviceId: UUID; type: 'ICMP' | 'SNMP'; startedAt: Instant; durationMs: number; success: boolean
  packetsSent?: number; packetsReceived?: number; packetLossPct?: number
  rttMinMs?: number; rttAvgMs?: number; rttMaxMs?: number; errorCode?: string; errorMessage?: string; source: DataSource
}
export interface StatusTransition { deviceId: UUID; deviceName?: string; fromStatus: DeviceStatus; toStatus: DeviceStatus; reason: string; occurredAt: Instant }
export interface InterfaceStatus extends DeviceInterface {
  deviceName: string; inBps?: number; outBps?: number; utilInPct?: number; utilOutPct?: number
  inErrorsPerS?: number; outErrorsPerS?: number; inDiscardsPerS?: number; outDiscardsPerS?: number
  lastSampleAt?: Instant; source?: DataSource
}
export interface InterfaceEvent { interfaceId: UUID; adminStatus: AdminStatus; operStatus: OperStatus; occurredAt: Instant }
export type Comparator = 'GT' | 'GTE' | 'LT' | 'LTE'
export interface MonitoringRule {
  id: UUID; name: string; metricKey: string; comparator: Comparator; threshold: number; sustainS: number
  severity: Severity; deviceType?: DeviceType; deviceId?: UUID; autoIncident: boolean; enabled: boolean
}
export type AnomalyMethod = 'ISOLATION_FOREST' | 'ZSCORE' | 'EWMA' | 'THRESHOLD' | 'AVAILABILITY_CHANGE'
export interface Anomaly {
  id: UUID; deviceId: UUID; deviceName: string; interfaceId?: UUID; metricKey: string; method: AnomalyMethod
  observedValue: number; baselineValue?: number; expectedLow?: number; expectedHigh?: number; score?: number
  severity: Severity; explanation: string; status: 'ACTIVE' | 'CLEARED'
  firstDetectedAt: Instant; lastDetectedAt: Instant; occurrenceCount: number; alertId?: UUID; source: DataSource
}
export interface MetricsQuery { deviceId?: UUID; interfaceId?: UUID; keys: string[]; from: Instant; to: Instant }
export interface AggregateQuery {
  keys: string[]; agg: 'avg' | 'p95' | 'sum' | 'max'; from: Instant; to: Instant; environment?: Environment
  /** 'wan' restricts interface metrics to WAN/edge interfaces (avoids double-counting switched traffic). */
  scope?: 'all' | 'wan'
}

// ------------------------------------------------------------------ incidents
export type AlertSource = 'RULE' | 'STATUS' | 'ANOMALY' | 'MANUAL'
export type AlertStatus = 'FIRING' | 'ACKNOWLEDGED' | 'RESOLVED'
export interface Alert {
  id: UUID; fingerprint: string; source: AlertSource; severity: Severity; status: AlertStatus
  title: string; message?: string; deviceId?: UUID; deviceName?: string; metricKey?: string
  observedValue?: number; thresholdValue?: number; firstSeenAt: Instant; lastSeenAt: Instant
  occurrenceCount: number; acknowledgedBy?: string; incidentId?: UUID; incidentNumber?: number; dataSource: DataSource
}
export interface Incident {
  id: UUID; number: number; title: string; severity: Severity; status: IncidentStatus
  origin: 'AUTOMATIC' | 'MANUAL'; deviceId?: UUID; deviceName?: string; assignee?: UserSummary
  openedAt: Instant; acknowledgedAt?: Instant; resolvedAt?: Instant; closedAt?: Instant
  durationSeconds: number; alertCount: number; version: number
}
export interface Comment { id: UUID; authorId: UUID; authorUsername: string; body: string; createdAt: Instant; editedAt?: Instant }
export type TimelineEventType = 'CREATED' | 'STATUS_CHANGED' | 'SEVERITY_CHANGED' | 'ASSIGNED' | 'UNASSIGNED' | 'COMMENTED' | 'ALERT_LINKED' | 'ALERT_RESOLVED'
export interface TimelineEvent {
  id: number; type: TimelineEventType; actor: string; fromValue?: string; toValue?: string
  details?: Record<string, unknown>; occurredAt: Instant
}
export interface IncidentDetail extends Incident {
  description?: string; resolutionNote?: string; createdBy?: string
  alerts: Alert[]; comments: Comment[]; timeline: TimelineEvent[]
}
export interface IncidentQuery extends PageQuery {
  /** One or several statuses (sent as `status=OPEN,ACKNOWLEDGED`). */
  status?: IncidentStatus | IncidentStatus[]; severity?: Severity; deviceId?: UUID; assigneeId?: UUID; from?: Instant; to?: Instant; q?: string
}
export interface AlertQuery extends PageQuery { status?: AlertStatus; severity?: Severity; deviceId?: UUID; from?: Instant; to?: Instant }
export interface CreateIncidentRequest { title: string; description?: string; severity: Severity; deviceId?: UUID; assigneeId?: UUID }

// ------------------------------------------------------------------ analytics
export interface AvailabilityRow {
  deviceId: UUID; deviceName: string; type: DeviceType; availabilityPct: number
  downtimeMinutes: number; outages: number; avgRttMs?: number; avgLossPct?: number
}
export interface UptimeSummary { networkAvailabilityPct: number; totalDowntimeMinutes: number; outages: number; series: Point[] }
export interface InterfaceUtilizationRow { interfaceId: UUID; deviceName: string; name: string; avgPct: number; p95Pct: number; maxPct: number }
export interface DeviceComparisonRow { deviceId: UUID; name: string; metrics: Record<string, { avg: number; p95: number; max: number }> }
export interface IncidentAnalytics {
  frequency: Point[]; bySeverity: Record<Severity, number>; byDevice: { deviceName: string; count: number }[]
  mttrMinutes: number; mttaMinutes: number
}
export interface PeriodComparison { current: Series; previous: Series; deltaPct: number }
export type ReportType = 'availability' | 'bandwidth' | 'latency' | 'packet-loss' | 'interfaces' | 'incidents'

// ------------------------------------------------------------------ realtime
export type StreamEvent =
  | { type: 'device.status'; deviceId: UUID; deviceName: string; from: DeviceStatus; to: DeviceStatus; at: Instant }
  | { type: 'check.completed'; deviceId: UUID; success: boolean; rttMs?: number; at: Instant }
  | { type: 'anomaly.detected'; anomaly: AnomalyEvent }

/** Summary carried by the `anomaly.detected` event; the full record is read from /monitoring/anomalies. */
export interface AnomalyEvent { id: UUID; deviceId: UUID; metricKey: string; severity: Severity; explanation: string }

export interface CollectorHealth { status: 'ok' | 'degraded' | 'down'; mode: 'mock' | 'live'; lastPollAt?: Instant; pollingDevices: number }
