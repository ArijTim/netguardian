import type {
  AggregateQuery, Alert, AlertQuery, Anomaly, AuditEvent, AuthResponse, AuthorizedNetwork, AvailabilityRow,
  CollectorHealth, ConnectivityTestResult, CreateIncidentRequest, CredentialRequest, CredentialSummary, Device,
  DeviceComparisonRow, DeviceDetail, DeviceInterface, DeviceMonitoringState, DeviceQuery, DeviceRequest,
  DiscoveryJob, DiscoveryRequest, ImportHostRequest, Incident, IncidentAnalytics, IncidentDetail, IncidentQuery,
  IncidentStatus, InterfaceEvent, InterfaceStatus, InterfaceUtilizationRow, LinkType, LoginRequest, MetricsQuery,
  MonitoringCheck, MonitoringConfig, MonitoringRule, OverviewKpis, Page, PeriodComparison, RegisterRequest, ReportType,
  Segment, Series, Severity, Site, StatusTransition, StreamEvent, Topology, TopologyLink, UUID, UptimeSummary, User,
  UserRequest, UserSummary, Environment, Comment,
} from '@/types/api'

export interface RangeQuery { from: string; to: string; environment?: Environment }
export interface AnalyticsQuery extends RangeQuery { deviceIds?: UUID[] }
export interface LinkRequest {
  sourceDeviceId: UUID; targetDeviceId: UUID; sourceInterface?: string; targetInterface?: string
  linkType: LinkType; bandwidthBps?: number; description?: string
}

/**
 * Single API surface used by every page. Two implementations:
 *  - mock (in-browser, SIMULATED data, Phase 2)
 *  - http (Spring Cloud Gateway, Phase 6)
 */
export interface NetGuardianApi {
  readonly mode: 'mock' | 'live'

  auth: {
    login(req: LoginRequest): Promise<AuthResponse>
    register(req: RegisterRequest): Promise<AuthResponse>
    me(): Promise<User>
    updateMe(req: Pick<User, 'email' | 'fullName' | 'preferences'>): Promise<User>
    changePassword(currentPassword: string, newPassword: string): Promise<void>
  }
  users: {
    list(q?: string): Promise<Page<User>>
    create(req: UserRequest): Promise<User>
    update(id: UUID, req: UserRequest): Promise<User>
    remove(id: UUID): Promise<void>
    assignable(): Promise<UserSummary[]>
    audit(query: RangeQuery): Promise<Page<AuditEvent>>
  }
  devices: {
    list(q: DeviceQuery): Promise<Page<Device>>
    get(id: UUID): Promise<DeviceDetail>
    create(req: DeviceRequest): Promise<Device>
    update(id: UUID, req: DeviceRequest): Promise<Device>
    remove(id: UUID): Promise<void>
    testConnectivity(id: UUID): Promise<ConnectivityTestResult>
    interfaces(id: UUID): Promise<DeviceInterface[]>
    sites(): Promise<Site[]>
    segments(): Promise<Segment[]>
    credentials(): Promise<CredentialSummary[]>
    createCredential(req: CredentialRequest): Promise<CredentialSummary>
    removeCredential(id: UUID): Promise<void>
  }
  topology: {
    get(): Promise<Topology>
    createLink(req: LinkRequest): Promise<TopologyLink>
    removeLink(id: UUID): Promise<void>
  }
  discovery: {
    authorizedNetworks(): Promise<AuthorizedNetwork[]>
    addAuthorizedNetwork(cidr: string, description: string): Promise<AuthorizedNetwork>
    removeAuthorizedNetwork(id: UUID): Promise<void>
    jobs(): Promise<DiscoveryJob[]>
    job(id: UUID): Promise<DiscoveryJob>
    start(req: DiscoveryRequest): Promise<DiscoveryJob>
    cancel(id: UUID): Promise<void>
    importHosts(jobId: UUID, hosts: ImportHostRequest[]): Promise<Device[]>
  }
  monitoring: {
    health(): Promise<CollectorHealth>
    overview(q: RangeQuery): Promise<OverviewKpis>
    config(deviceId: UUID): Promise<MonitoringConfig>
    updateConfig(deviceId: UUID, cfg: MonitoringConfig): Promise<MonitoringConfig>
    state(deviceId: UUID): Promise<DeviceMonitoringState>
    states(): Promise<DeviceMonitoringState[]>
    checks(deviceId: UUID, q: RangeQuery): Promise<Page<MonitoringCheck>>
    transitions(q: RangeQuery & { deviceId?: UUID }): Promise<StatusTransition[]>
    pollNow(deviceId: UUID): Promise<void>
    metrics(q: MetricsQuery): Promise<Series[]>
    aggregate(q: AggregateQuery): Promise<Series[]>
    interfaces(q: { deviceId?: UUID }): Promise<InterfaceStatus[]>
    interfaceEvents(interfaceId: UUID): Promise<InterfaceEvent[]>
    rules(): Promise<MonitoringRule[]>
    saveRule(rule: Omit<MonitoringRule, 'id'> & { id?: UUID }): Promise<MonitoringRule>
    removeRule(id: UUID): Promise<void>
    anomalies(q: RangeQuery & { deviceId?: UUID; status?: 'ACTIVE' | 'CLEARED'; severity?: Severity }): Promise<Page<Anomaly>>
    analyze(deviceId?: UUID): Promise<Anomaly[]>
    subscribe(listener: (e: StreamEvent) => void): () => void
  }
  incidents: {
    alerts(q: AlertQuery): Promise<Page<Alert>>
    acknowledgeAlert(id: UUID): Promise<Alert>
    resolveAlert(id: UUID): Promise<Alert>
    incidentFromAlert(id: UUID): Promise<Incident>
    list(q: IncidentQuery): Promise<Page<Incident>>
    get(id: UUID): Promise<IncidentDetail>
    create(req: CreateIncidentRequest): Promise<Incident>
    changeStatus(id: UUID, status: IncidentStatus, note?: string): Promise<IncidentDetail>
    changeSeverity(id: UUID, severity: Severity, reason?: string): Promise<IncidentDetail>
    assign(id: UUID, assigneeId: UUID | null): Promise<IncidentDetail>
    addComment(id: UUID, body: string): Promise<Comment>
  }
  analytics: {
    availability(q: AnalyticsQuery): Promise<AvailabilityRow[]>
    uptimeSummary(q: AnalyticsQuery): Promise<UptimeSummary>
    bandwidth(q: AnalyticsQuery): Promise<Series[]>
    latency(q: AnalyticsQuery): Promise<Series[]>
    packetLoss(q: AnalyticsQuery): Promise<Series[]>
    interfaceUtilization(q: AnalyticsQuery): Promise<InterfaceUtilizationRow[]>
    deviceComparison(q: AnalyticsQuery): Promise<DeviceComparisonRow[]>
    incidents(q: AnalyticsQuery): Promise<IncidentAnalytics>
    compare(q: { metric: string; from: string; to: string; compareFrom: string; compareTo: string }): Promise<PeriodComparison>
    reportCsv(type: ReportType, q: AnalyticsQuery): Promise<Blob>
  }
}

/** Legal incident transitions — shared with incident-service (IncidentStateMachine). */
export const INCIDENT_TRANSITIONS: Record<IncidentStatus, IncidentStatus[]> = {
  OPEN: ['ACKNOWLEDGED', 'IN_PROGRESS', 'RESOLVED'],
  ACKNOWLEDGED: ['IN_PROGRESS', 'RESOLVED'],
  IN_PROGRESS: ['RESOLVED'],
  RESOLVED: ['IN_PROGRESS', 'CLOSED'],
  CLOSED: [],
}
