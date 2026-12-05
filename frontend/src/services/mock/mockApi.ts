// In-browser implementation of NetGuardianApi used during UI development (VITE_USE_MOCKS=true).
// All measurements are SIMULATED. Business rules mirror the backend (roles, incident state machine,
// discovery allow-list) so the UI exercises the same error paths it will meet in production.
import type {
  AggregateQuery, Anomaly, AuthResponse, Device, DeviceDetail, DeviceMonitoringState, DeviceRequest, DeviceStatus,
  DiscoveredHost, DiscoveryJob, Incident, IncidentDetail, MonitoringCheck, MonitoringConfig, Page,
  Point, Role, Series, Severity, StatusTransition, StreamEvent, TopologyLink, User, UUID, Environment, ReportType,
  DeviceType, DeviceInterface, InterfaceEvent,
} from '@/types/api'
import { SEVERITIES } from '@/types/api'
import { cidrContains, formatIpv4, hostCount, isPrivateCidr, isValidIpv4, isValidMac, parseCidr, parseIpv4 } from '@/lib/net'
import { sleep, uuid } from '@/lib/utils'
import { problem } from '../errors'
import { session } from '../session'
import { INCIDENT_TRANSITIONS, type AnalyticsQuery, type NetGuardianApi } from '../types'
import { hashString, mulberry32, noise } from './rng'
import * as seed from './seed'
import type { MockDevice, MockIncident } from './seed'
import { availability, buildPoints, deviceValue, interfaceValue, METRIC_UNITS, pickStep, reachable, resolutionOf, round, timeline } from './metrics'

const MIN = 60_000
const HOUR = 3_600_000
const DAY = 86_400_000

// ------------------------------------------------------------------ mutable store
const db = {
  users: [...seed.users],
  passwords: new Map<string, string>(),
  devices: [...seed.devices],
  interfaces: [...seed.interfaces],
  links: [...seed.links],
  credentials: [...seed.credentials],
  rules: [...seed.rules],
  anomalies: [...seed.anomalies],
  alerts: [...seed.alerts],
  incidents: [...seed.incidents],
  authorizedNetworks: [...seed.authorizedNetworks],
  audit: [...seed.auditEvents],
  configs: new Map<UUID, MonitoringConfig>(),
  jobs: [] as Array<DiscoveryJob & { rate: number; seedKey: string; cancelledAt?: number }>,
  importedHosts: new Map<UUID, DiscoveredHost['status']>(),
  nextIncidentNumber: 1053,
  nextEventId: 10_000,
}

const latency = () => sleep(120 + Math.random() * 260)
const now = () => Date.now()
const iso = (t: number) => new Date(t).toISOString()

// ------------------------------------------------------------------ auth helpers
function currentUser(): User {
  const token = session.token
  const username = token?.startsWith('mock.') ? token.slice(5) : null
  const user = db.users.find((u) => u.username === username && u.enabled)
  if (!user) {
    session.clear()
    throw problem(401, 'Unauthorized', 'Session expired — please sign in again.')
  }
  return user
}
function requireRole(...roles: Role[]): User {
  const u = currentUser()
  if (!u.roles.some((r) => r === 'ADMIN' || roles.includes(r))) {
    throw problem(403, 'Forbidden', `This action requires one of: ${['ADMIN', ...roles].join(', ')}.`)
  }
  return u
}
const OPERATOR_PLUS: Role[] = ['NETWORK_ADMIN', 'NETWORK_OPERATOR']
function audit(service: string, action: string, resourceType: string, resourceId?: string) {
  const u = db.users.find((x) => x.username === session.token?.slice(5))
  db.audit.unshift({ id: db.nextEventId++, service, occurredAt: iso(now()), actorUsername: u?.username, action, resourceType, resourceId, clientIp: '127.0.0.1', details: {} })
}

// ------------------------------------------------------------------ generic helpers
function paginate<T>(items: T[], page = 0, size = 20, sort?: string, accessor?: (item: T, field: string) => unknown): Page<T> {
  let list = items
  if (sort) {
    const [field, dir] = sort.split(',') as [string, string?]
    const get = accessor ?? ((item: T, f: string) => (item as Record<string, unknown>)[f])
    list = [...items].sort((a, b) => {
      const va = get(a, field)
      const vb = get(b, field)
      const c = va === vb ? 0 : va === undefined || va === null ? 1 : vb === undefined || vb === null ? -1 : va < vb ? -1 : 1
      return dir === 'desc' ? -c : c
    })
  }
  const s = Math.min(Math.max(size, 1), 200)
  return { content: list.slice(page * s, page * s + s), page, size: s, totalElements: list.length, totalPages: Math.max(1, Math.ceil(list.length / s)) }
}
const notFound = (what: string) => problem(404, 'Not found', `${what} does not exist.`)
const rangeOf = (q: { from: string; to: string }) => ({ from: Date.parse(q.from), to: Math.min(Date.parse(q.to), now()) })
const inEnv = (d: MockDevice, env?: Environment) => !env || d.environment === env
const deviceById = (id: UUID) => db.devices.find((d) => d.id === id)
function percentile(values: number[], p: number): number {
  if (!values.length) return 0
  const s = [...values].sort((a, b) => a - b)
  return s[Math.min(s.length - 1, Math.floor((p / 100) * s.length))] as number
}
const avg = (v: number[]) => (v.length ? v.reduce((a, b) => a + b, 0) / v.length : 0)

// ------------------------------------------------------------------ status
function statusAt(d: MockDevice, t: number): DeviceStatus {
  if (!d.monitoringEnabled) return 'UNKNOWN'
  const created = Date.parse(d.createdAt)
  if (t < created + 15_000) return 'UNKNOWN'
  if (!reachable(d, t)) return 'DOWN'
  const rtt = deviceValue(d, 'icmp.rtt_avg_ms', t) ?? 0
  const loss = deviceValue(d, 'icmp.loss_pct', t) ?? 0
  const cfg = configOf(d.id)
  return rtt > cfg.latencyWarningMs || loss > cfg.lossWarningPct ? 'WARNING' : 'UP'
}
function liveDevice(d: MockDevice): Device {
  const t = now()
  const status = statusAt(d, t)
  const { profile: _profile, sysDescr: _sd, sysObjectId: _so, ...rest } = d
  return { ...rest, status, lastSuccessfulCheck: status === 'DOWN' || status === 'UNKNOWN' ? d.lastSuccessfulCheck : iso(Math.floor(t / 30_000) * 30_000) }
}
function configOf(deviceId: UUID): MonitoringConfig {
  let c = db.configs.get(deviceId)
  if (!c) {
    const d = deviceById(deviceId)
    c = {
      icmpEnabled: true, icmpIntervalS: 60, icmpTimeoutMs: 1000, icmpPacketCount: 4,
      snmpEnabled: !!d?.credential, snmpIntervalS: 300, snmpTimeoutMs: 2000, snmpRetries: 1,
      failureThreshold: 3, recoveryThreshold: 2, latencyWarningMs: 150, lossWarningPct: 5, version: 0,
    }
    db.configs.set(deviceId, c)
  }
  return c
}

// ------------------------------------------------------------------ device validation
function validateDevice(req: DeviceRequest, selfId?: UUID) {
  const errors: { field: string; message: string }[] = []
  if (!req.name?.trim()) errors.push({ field: 'name', message: 'Name is required' })
  else if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$/.test(req.name.trim())) errors.push({ field: 'name', message: 'Letters, digits, dot, dash and underscore only' })
  if (!isValidIpv4(req.ipAddress ?? '')) errors.push({ field: 'ipAddress', message: 'Enter a valid IPv4 address' })
  if (req.macAddress && !isValidMac(req.macAddress)) errors.push({ field: 'macAddress', message: 'Format aa:bb:cc:dd:ee:ff' })
  if (errors.length) throw problem(400, 'Validation failed', 'Some fields are invalid.', errors)
  if (db.devices.some((d) => d.id !== selfId && d.name.toLowerCase() === req.name.trim().toLowerCase()))
    throw problem(409, 'Conflict', `A device named "${req.name}" already exists.`, [{ field: 'name', message: 'Already used' }])
  if (db.devices.some((d) => d.id !== selfId && d.ipAddress === req.ipAddress.trim()))
    throw problem(409, 'Conflict', `IP ${req.ipAddress} is already assigned to another device.`, [{ field: 'ipAddress', message: 'Already used' }])
}
function applyRequest(d: MockDevice | undefined, req: DeviceRequest): MockDevice {
  const site = seed.sites.find((s) => s.id === req.siteId)
  const segment = seed.segments.find((s) => s.id === req.segmentId)
  const cred = db.credentials.find((c) => c.id === req.credentialId)
  const t = iso(now())
  const r = mulberry32(hashString(req.name))
  return {
    id: d?.id ?? uuid(), name: req.name.trim(), ipAddress: req.ipAddress.trim(), macAddress: req.macAddress?.trim() || undefined, type: req.type,
    manufacturer: req.manufacturer || undefined, model: req.model || undefined, operatingSystem: req.operatingSystem || undefined,
    site: site ? { id: site.id, name: site.name } : undefined,
    segment: segment ? { id: segment.id, name: segment.name, cidr: segment.cidr } : undefined,
    description: req.description || undefined,
    credential: cred ? { id: cred.id, name: cred.name, snmpVersion: cred.snmpVersion } : undefined,
    environment: req.environment, monitoringEnabled: req.monitoringEnabled, status: d?.status ?? 'UNKNOWN',
    lastSuccessfulCheck: d?.lastSuccessfulCheck, lastStatusChange: d?.lastStatusChange ?? t,
    createdAt: d?.createdAt ?? t, updatedAt: t, version: (d?.version ?? -1) + 1,
    profile: d?.profile ?? { rttBase: 0.5 + r() * 3, lossBase: 0, cpuBase: 10 + r() * 30, memBase: 30 + r() * 30, snmp: !!cred },
    sysDescr: d?.sysDescr, sysObjectId: d?.sysObjectId,
  }
}

// ------------------------------------------------------------------ series helpers
function deviceSeries(d: MockDevice, key: string, from: number, to: number, step: number, label?: string): Series {
  return {
    metricKey: key, unit: METRIC_UNITS[key] ?? '', source: 'SIMULATED', resolution: resolutionOf(step), deviceId: d.id, label: label ?? d.name,
    points: buildPoints((t) => deviceValue(d, key, t), from, to, step),
  }
}
const WAN_IFACES = new Set(['wan1', 'wan2'])
function isWan(d: MockDevice, i: DeviceInterface) {
  return (d.type === 'FIREWALL' && WAN_IFACES.has(i.name)) || (d.type === 'ROUTER' && i.name === 'Gi0/0/0' && d.site?.name === 'Lyon Branch')
}
function aggregatePoints(values: (t: number) => number[], from: number, to: number, step: number, agg: AggregateQuery['agg']): Point[] {
  return timeline(from, to, step).map((t) => {
    const v = values(t)
    if (!v.length) return { ts: iso(t), value: null }
    const value = agg === 'sum' ? v.reduce((a, b) => a + b, 0) : agg === 'max' ? Math.max(...v) : agg === 'p95' ? percentile(v, 95) : avg(v)
    return { ts: iso(t), value: round(value) }
  })
}

// ------------------------------------------------------------------ incidents
function liveIncident(i: MockIncident): Incident {
  const end = i.resolvedAt ? Date.parse(i.resolvedAt) : now()
  const { comments: _c, timeline: _t, description: _d, resolutionNote: _r, createdBy: _cb, ...rest } = i
  return { ...rest, durationSeconds: Math.round((end - Date.parse(i.openedAt)) / 1000) }
}
function incidentDetail(i: MockIncident): IncidentDetail {
  return {
    ...liveIncident(i), description: i.description, resolutionNote: i.resolutionNote, createdBy: i.createdBy,
    alerts: db.alerts.filter((a) => a.incidentId === i.id), comments: [...i.comments], timeline: [...i.timeline],
  }
}
function incidentById(id: UUID) {
  const i = db.incidents.find((x) => x.id === id)
  if (!i) throw notFound('Incident')
  return i
}
function pushEvent(i: MockIncident, type: MockIncident['timeline'][number]['type'], actor: string, fromValue?: string, toValue?: string, details?: Record<string, unknown>) {
  i.timeline.push({ id: db.nextEventId++, type, actor, fromValue, toValue, details, occurredAt: iso(now()) })
  i.version++
}

// ------------------------------------------------------------------ discovery
function refreshJob(job: (typeof db.jobs)[number]): DiscoveryJob {
  if (job.status === 'RUNNING' || job.status === 'QUEUED') {
    const started = Date.parse(job.startedAt ?? job.createdAt)
    const elapsed = (now() - started) / 1000
    job.status = 'RUNNING'
    job.scannedHosts = Math.min(job.totalHosts, Math.floor(elapsed * job.rate))
    if (job.scannedHosts >= job.totalHosts) { job.status = 'COMPLETED'; job.finishedAt = iso(started + (job.totalHosts / job.rate) * 1000) }
  }
  const c = parseCidr(job.cidr)
  const hosts: DiscoveredHost[] = []
  if (c) {
    const first = c.prefix >= 31 ? c.network : c.network + 1
    for (let k = 0; k < job.scannedHosts; k++) {
      const ipNum = first + k
      const ip = formatIpv4(ipNum)
      const known = db.devices.find((d) => d.ipAddress === ip)
      const h = noise(`disc:${ip}`, 0)
      const respond = known ? reachable(known, now()) : h < 0.07
      if (!respond) continue
      const id = `${job.id.slice(0, 24)}${ipNum.toString(16).padStart(12, '0')}`
      const kinds: Array<[DeviceType, string, string]> = [['LINUX_HOST', 'net-snmp', 'Linux 6.1.0-18-amd64 x86_64'], ['SWITCH', 'HPE Aruba', 'Aruba JL256A 2930F-48G'], ['ACCESS_POINT', 'Ubiquiti', 'UniFi U6-Lite'], ['SERVER', 'Dell', 'Linux 5.14 PowerEdge'], ['VIRTUAL_MACHINE', 'VMware', 'Linux 6.1 VMware Virtual Platform']]
      const kind = kinds[Math.floor(noise(`disc:kind:${ip}`, 1) * kinds.length)] as [DeviceType, string, string]
      const snmpAnswer = job.useSnmp && (known ? known.profile.snmp : noise(`disc:snmp:${ip}`, 2) < 0.6)
      hosts.push({
        id, ipAddress: ip, macAddress: known?.macAddress, hostname: known ? `${known.name}.corp.local` : noise(`disc:dns:${ip}`, 3) < 0.5 ? `host-${ip.split('.').slice(2).join('-')}.corp.local` : undefined,
        rttMs: round(known ? (deviceValue(known, 'icmp.rtt_avg_ms', now()) ?? 1) : 0.3 + h * 8),
        sysName: snmpAnswer ? known?.name ?? `host-${ip.split('.')[3]}` : undefined,
        sysDescr: snmpAnswer ? known?.sysDescr ?? kind[2] : undefined,
        vendor: snmpAnswer ? known?.manufacturer ?? kind[1] : undefined,
        suggestedType: known?.type ?? (snmpAnswer ? kind[0] : undefined),
        typeConfidence: known ? 'HIGH' : snmpAnswer ? 'MEDIUM' : undefined,
        status: known ? 'ALREADY_KNOWN' : db.importedHosts.get(id) ?? 'NEW',
      })
    }
  }
  job.foundHosts = hosts.length
  return { ...job, hosts }
}

// ------------------------------------------------------------------ CSV
function csv(rows: Array<Record<string, unknown>>): Blob {
  if (!rows.length) return new Blob(['no data\n'], { type: 'text/csv' })
  const headers = Object.keys(rows[0] as object)
  const esc = (v: unknown) => {
    const s = v === undefined || v === null ? '' : String(v)
    return /[",\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s
  }
  const body = rows.map((r) => headers.map((h) => esc(r[h])).join(',')).join('\n')
  return new Blob([`# NetGuardian report — SIMULATED data (mock mode)\n${headers.join(',')}\n${body}\n`], { type: 'text/csv' })
}

function selectDevices(q: AnalyticsQuery, fallback: (d: MockDevice) => boolean, limit = 6): MockDevice[] {
  if (q.deviceIds?.length) return db.devices.filter((d) => q.deviceIds?.includes(d.id))
  return db.devices.filter((d) => inEnv(d, q.environment) && fallback(d)).slice(0, limit)
}

// ------------------------------------------------------------------ the API
export const mockApi: NetGuardianApi = {
  mode: 'mock',

  auth: {
    async login({ username, password }) {
      await sleep(450)
      const user = db.users.find((u) => u.username.toLowerCase() === username.trim().toLowerCase())
      const expected = user ? db.passwords.get(user.id) : undefined
      if (!user || !user.enabled || !password || (expected !== undefined && expected !== password) || (expected === undefined && password.length < 4)) {
        audit('auth', 'USER_LOGIN_FAILED', 'User', username)
        throw problem(401, 'Invalid credentials', 'Unknown user or wrong password.')
      }
      user.lastLoginAt = iso(now())
      const res: AuthResponse = { accessToken: `mock.${user.username}`, tokenType: 'Bearer', expiresAt: iso(now() + 8 * HOUR), user: { ...user } }
      session.set(res.accessToken)
      audit('auth', 'USER_LOGIN', 'User', user.username)
      return res
    },
    async register(req) {
      await latency()
      const errors: { field: string; message: string }[] = []
      if (!/^[a-z0-9._-]{3,50}$/i.test(req.username)) errors.push({ field: 'username', message: '3–50 letters, digits, dot, dash, underscore' })
      if (!/^\S+@\S+\.\S+$/.test(req.email)) errors.push({ field: 'email', message: 'Enter a valid email' })
      if (req.password.length < 12 || !/[A-Za-z]/.test(req.password) || !/\d/.test(req.password)) errors.push({ field: 'password', message: 'At least 12 characters with a letter and a digit' })
      if (!req.fullName.trim()) errors.push({ field: 'fullName', message: 'Full name is required' })
      if (errors.length) throw problem(400, 'Validation failed', 'Some fields are invalid.', errors)
      if (db.users.some((u) => u.username.toLowerCase() === req.username.toLowerCase())) throw problem(409, 'Conflict', 'Username already taken.', [{ field: 'username', message: 'Already taken' }])
      const user: User = { id: uuid(), username: req.username, email: req.email, fullName: req.fullName, roles: ['VIEWER'], enabled: true, createdAt: iso(now()), lastLoginAt: iso(now()), preferences: {} }
      db.users.push(user)
      db.passwords.set(user.id, req.password)
      session.set(`mock.${user.username}`)
      return { accessToken: `mock.${user.username}`, tokenType: 'Bearer', expiresAt: iso(now() + 8 * HOUR), user }
    },
    async me() {
      await sleep(60)
      return { ...currentUser() }
    },
    async updateMe(req) {
      await latency()
      const u = currentUser()
      Object.assign(u, { email: req.email, fullName: req.fullName, preferences: { ...u.preferences, ...req.preferences } })
      return { ...u }
    },
    async changePassword(current, next) {
      await latency()
      const u = currentUser()
      const expected = db.passwords.get(u.id)
      if (expected !== undefined && expected !== current) throw problem(400, 'Validation failed', 'Current password is incorrect.', [{ field: 'currentPassword', message: 'Incorrect password' }])
      if (next.length < 12 || !/[A-Za-z]/.test(next) || !/\d/.test(next)) throw problem(400, 'Validation failed', 'Password too weak.', [{ field: 'newPassword', message: 'At least 12 characters with a letter and a digit' }])
      db.passwords.set(u.id, next)
      audit('auth', 'PASSWORD_CHANGED', 'User', u.username)
    },
  },

  users: {
    async list(q) {
      await latency()
      requireRole()
      const s = q?.toLowerCase()
      return paginate(db.users.filter((u) => !s || u.username.toLowerCase().includes(s) || u.fullName.toLowerCase().includes(s) || u.email.includes(s)), 0, 200)
    },
    async create(req) {
      await latency()
      requireRole()
      if (!req.username || db.users.some((u) => u.username === req.username)) throw problem(409, 'Conflict', 'Username already taken.', [{ field: 'username', message: 'Already taken' }])
      if (!req.roles.length) throw problem(400, 'Validation failed', 'Select at least one role.', [{ field: 'roles', message: 'Required' }])
      const u: User = { id: uuid(), username: req.username, email: req.email, fullName: req.fullName, roles: req.roles, enabled: req.enabled ?? true, createdAt: iso(now()), preferences: {} }
      db.users.push(u)
      if (req.password) db.passwords.set(u.id, req.password)
      audit('auth', 'USER_CREATED', 'User', u.username)
      return u
    },
    async update(id, req) {
      await latency()
      const me = requireRole()
      const u = db.users.find((x) => x.id === id)
      if (!u) throw notFound('User')
      if (u.id === me.id && (!req.roles.includes('ADMIN') || req.enabled === false)) throw problem(422, 'Not allowed', 'You cannot remove your own ADMIN role or disable yourself.')
      Object.assign(u, { email: req.email, fullName: req.fullName, roles: req.roles, enabled: req.enabled ?? u.enabled })
      audit('auth', 'ROLE_CHANGED', 'User', u.username)
      return { ...u }
    },
    async remove(id) {
      await latency()
      const me = requireRole()
      if (id === me.id) throw problem(422, 'Not allowed', 'You cannot delete your own account.')
      db.users = db.users.filter((u) => u.id !== id)
      audit('auth', 'USER_DELETED', 'User', id)
    },
    async assignable() {
      await sleep(80)
      currentUser()
      return db.users.filter((u) => u.enabled && u.roles.some((r) => r !== 'VIEWER')).map((u) => ({ id: u.id, username: u.username, fullName: u.fullName }))
    },
    async audit() {
      await latency()
      requireRole()
      return paginate(db.audit, 0, 100)
    },
  },

  devices: {
    async list(q) {
      await latency()
      currentUser()
      const s = q.q?.trim().toLowerCase()
      const list = db.devices.map(liveDevice).filter((d) =>
        (!s || d.name.toLowerCase().includes(s) || d.ipAddress.startsWith(s)) &&
        (!q.type || d.type === q.type) && (!q.status || d.status === q.status) &&
        (!q.siteId || d.site?.id === q.siteId) && (!q.segmentId || d.segment?.id === q.segmentId) &&
        (!q.environment || d.environment === q.environment))
      return paginate(list, q.page, q.size, q.sort ?? 'name,asc', (d, f) => {
        if (f === 'site') return d.site?.name
        if (f === 'ipAddress') return parseIpv4(d.ipAddress)
        if (f === 'status') return ['DOWN', 'WARNING', 'UNKNOWN', 'UP'].indexOf(d.status)
        return (d as unknown as Record<string, unknown>)[f]
      })
    },
    async get(id) {
      await latency()
      currentUser()
      const d = deviceById(id)
      if (!d) throw notFound('Device')
      const t = now()
      const detail: DeviceDetail = {
        ...liveDevice(d), sysName: d.profile.snmp && d.credential ? d.name : undefined, sysDescr: d.credential ? d.sysDescr : undefined,
        sysObjectId: d.credential ? d.sysObjectId : undefined,
        uptimeSeconds: d.credential && reachable(d, t) ? Math.round((t - Date.parse(d.lastStatusChange ?? d.createdAt)) / 1000) : undefined,
        interfaceCount: db.interfaces.filter((i) => i.deviceId === id).length,
        openIncidentCount: db.incidents.filter((i) => i.deviceId === id && !['RESOLVED', 'CLOSED'].includes(i.status)).length,
      }
      return detail
    },
    async create(req) {
      await latency()
      requireRole('NETWORK_ADMIN')
      validateDevice(req)
      const d = applyRequest(undefined, req)
      db.devices.push(d)
      audit('inventory', 'DEVICE_CREATED', 'NetworkDevice', d.name)
      return liveDevice(d)
    },
    async update(id, req) {
      await latency()
      requireRole('NETWORK_ADMIN')
      const idx = db.devices.findIndex((d) => d.id === id)
      const current = db.devices[idx]
      if (!current) throw notFound('Device')
      if (req.version !== undefined && req.version !== current.version) throw problem(409, 'Conflict', 'This device was modified by someone else. Reload and try again.')
      validateDevice(req, id)
      db.devices[idx] = applyRequest(current, req)
      audit('inventory', 'DEVICE_UPDATED', 'NetworkDevice', req.name)
      return liveDevice(db.devices[idx] as MockDevice)
    },
    async remove(id) {
      await latency()
      requireRole('NETWORK_ADMIN')
      const d = deviceById(id)
      if (!d) throw notFound('Device')
      db.devices = db.devices.filter((x) => x.id !== id)
      db.interfaces = db.interfaces.filter((i) => i.deviceId !== id)
      db.links = db.links.filter((l) => l.sourceDeviceId !== id && l.targetDeviceId !== id)
      db.configs.delete(id)
      audit('inventory', 'DEVICE_DELETED', 'NetworkDevice', d.name)
    },
    async testConnectivity(id) {
      requireRole(...OPERATOR_PLUS)
      const d = deviceById(id)
      if (!d) throw notFound('Device')
      await sleep(900 + Math.random() * 600)
      const t = now()
      const ok = reachable(d, t)
      const rtt = deviceValue(d, 'icmp.rtt_avg_ms', t) ?? 0
      const loss = ok ? Math.round(deviceValue(d, 'icmp.loss_pct', t) ?? 0) : 100
      const received = Math.round(4 * (1 - loss / 100))
      return {
        deviceId: id, reachable: ok && received > 0, packetsSent: 4, packetsReceived: received, packetLossPct: (1 - received / 4) * 100,
        rttMinMs: ok ? round(rtt * 0.85) : undefined, rttAvgMs: ok ? round(rtt) : undefined, rttMaxMs: ok ? round(rtt * 1.3) : undefined,
        snmpOk: d.credential ? ok && d.profile.snmp : undefined, sysName: d.credential && ok ? d.name : undefined,
        error: ok ? undefined : 'Request timed out (4/4 probes)', testedAt: iso(t), source: 'SIMULATED',
      }
    },
    async interfaces(id) {
      await latency()
      currentUser()
      return db.interfaces.filter((i) => i.deviceId === id)
    },
    async sites() { await sleep(80); return [...seed.sites] },
    async segments() { await sleep(80); return [...seed.segments] },
    async credentials() {
      await latency()
      requireRole('NETWORK_ADMIN')
      return db.credentials.map((c) => ({ ...c, usedByDevices: db.devices.filter((d) => d.credential?.id === c.id).length }))
    },
    async createCredential(req) {
      await latency()
      requireRole('NETWORK_ADMIN')
      const errors: { field: string; message: string }[] = []
      if (!req.name.trim()) errors.push({ field: 'name', message: 'Required' })
      if (req.snmpVersion === 'V2C' && !req.community) errors.push({ field: 'community', message: 'Community is required for v2c' })
      if (req.snmpVersion === 'V3' && !req.v3Username) errors.push({ field: 'v3Username', message: 'Username is required for v3' })
      if (req.snmpVersion === 'V3' && req.securityLevel !== 'NO_AUTH_NO_PRIV' && (req.authKey ?? '').length < 8) errors.push({ field: 'authKey', message: 'At least 8 characters' })
      if (req.snmpVersion === 'V3' && req.securityLevel === 'AUTH_PRIV' && (req.privKey ?? '').length < 8) errors.push({ field: 'privKey', message: 'At least 8 characters' })
      if (errors.length) throw problem(400, 'Validation failed', 'Some fields are invalid.', errors)
      if (db.credentials.some((c) => c.name === req.name)) throw problem(409, 'Conflict', 'Credential name already used.', [{ field: 'name', message: 'Already used' }])
      const c = {
        id: uuid(), name: req.name, snmpVersion: req.snmpVersion, port: req.port ?? 161, v3Username: req.v3Username,
        securityLevel: req.snmpVersion === 'V3' ? req.securityLevel : undefined,
        authProtocol: req.securityLevel !== 'NO_AUTH_NO_PRIV' ? req.authProtocol : undefined,
        privProtocol: req.securityLevel === 'AUTH_PRIV' ? req.privProtocol : undefined,
        hasCommunity: !!req.community, hasAuthKey: !!req.authKey, hasPrivKey: !!req.privKey, usedByDevices: 0,
      }
      db.credentials.push(c) // secrets are deliberately discarded: they are never readable back
      audit('inventory', 'CREDENTIAL_CREATED', 'DeviceCredential', c.name)
      return c
    },
    async removeCredential(id) {
      await latency()
      requireRole('NETWORK_ADMIN')
      const used = db.devices.filter((d) => d.credential?.id === id).length
      if (used) throw problem(409, 'Credential in use', `Used by ${used} device(s). Reassign them first.`)
      db.credentials = db.credentials.filter((c) => c.id !== id)
      audit('inventory', 'CREDENTIAL_DELETED', 'DeviceCredential', id)
    },
  },

  topology: {
    async get() {
      await latency()
      currentUser()
      const t = now()
      const nodes = db.devices.map((d) => {
        const a = availability(d, t - DAY, t)
        return {
          deviceId: d.id, name: d.name, ipAddress: d.ipAddress, type: d.type, status: statusAt(d, t),
          siteId: d.site?.id, siteName: d.site?.name, segmentId: d.segment?.id, segmentName: d.segment?.name,
          cpuUtilPct: deviceValue(d, 'cpu.util_pct', t) ?? undefined, availabilityPct24h: round(a.pct), environment: d.environment,
        }
      })
      const statusById = new Map(nodes.map((n) => [n.deviceId, n.status]))
      const links: TopologyLink[] = db.links.map((l) => {
        const a = statusById.get(l.sourceDeviceId)
        const b = statusById.get(l.targetDeviceId)
        const status: TopologyLink['status'] = a === 'DOWN' || b === 'DOWN' ? 'DOWN' : a === 'WARNING' || b === 'WARNING' ? 'DEGRADED' : a === 'UNKNOWN' || b === 'UNKNOWN' ? 'UNKNOWN' : 'UP'
        return { ...l, status }
      })
      return { nodes, links }
    },
    async createLink(req) {
      await latency()
      requireRole('NETWORK_ADMIN')
      if (req.sourceDeviceId === req.targetDeviceId) throw problem(400, 'Validation failed', 'A link needs two different devices.')
      const exists = db.links.some((l) => [l.sourceDeviceId, l.targetDeviceId].sort().join() === [req.sourceDeviceId, req.targetDeviceId].sort().join() && (l.sourceInterface ?? '') === (req.sourceInterface ?? ''))
      if (exists) throw problem(409, 'Conflict', 'This link is already documented.')
      const link = { id: uuid(), ...req }
      db.links.push(link)
      audit('inventory', 'LINK_CREATED', 'NetworkLink', link.id)
      return { ...link, status: 'UNKNOWN' }
    },
    async removeLink(id) {
      await latency()
      requireRole('NETWORK_ADMIN')
      db.links = db.links.filter((l) => l.id !== id)
      audit('inventory', 'LINK_DELETED', 'NetworkLink', id)
    },
  },

  discovery: {
    async authorizedNetworks() { await latency(); requireRole('NETWORK_ADMIN'); return [...db.authorizedNetworks] },
    async addAuthorizedNetwork(cidr, description) {
      await latency()
      requireRole()
      const c = parseCidr(cidr)
      if (!c) throw problem(400, 'Validation failed', 'Invalid CIDR.', [{ field: 'cidr', message: 'Format a.b.c.d/nn' }])
      if (c.prefix < 16) throw problem(422, 'Range too large', 'Authorized ranges are limited to /16 or smaller.', [{ field: 'cidr', message: 'Max /16' }])
      if (!isPrivateCidr(c)) throw problem(422, 'Public range refused', 'Only RFC 1918 private ranges can be authorized (DISCOVERY_ALLOW_NON_PRIVATE=false).', [{ field: 'cidr', message: 'Private ranges only' }])
      const normalized = `${formatIpv4(c.network)}/${c.prefix}`
      if (db.authorizedNetworks.some((n) => n.cidr === normalized)) throw problem(409, 'Conflict', 'Range already authorized.')
      const n = { id: uuid(), cidr: normalized, description: description.trim() || 'Authorized range', createdAt: iso(now()) }
      db.authorizedNetworks.push(n)
      audit('inventory', 'AUTHORIZED_NETWORK_ADDED', 'AuthorizedNetwork', normalized)
      return n
    },
    async removeAuthorizedNetwork(id) {
      await latency()
      requireRole()
      db.authorizedNetworks = db.authorizedNetworks.filter((n) => n.id !== id)
      audit('inventory', 'AUTHORIZED_NETWORK_REMOVED', 'AuthorizedNetwork', id)
    },
    async jobs() { await latency(); requireRole('NETWORK_ADMIN'); return db.jobs.map(refreshJob).map(({ hosts: _h, ...j }) => j).reverse() },
    async job(id) {
      await sleep(100)
      requireRole('NETWORK_ADMIN')
      const j = db.jobs.find((x) => x.id === id)
      if (!j) throw notFound('Discovery job')
      return refreshJob(j)
    },
    async start(req) {
      await latency()
      requireRole('NETWORK_ADMIN')
      const c = parseCidr(req.cidr)
      if (!c) throw problem(400, 'Validation failed', 'Invalid CIDR.', [{ field: 'cidr', message: 'Format a.b.c.d/nn' }])
      if (c.prefix < 22) throw problem(422, 'Range too large', 'A discovery job covers at most a /22 (1,024 addresses).', [{ field: 'cidr', message: 'Max /22' }])
      if (!db.authorizedNetworks.some((n) => cidrContains(parseCidr(n.cidr) as NonNullable<ReturnType<typeof parseCidr>>, c)))
        throw problem(422, 'Range not authorized', `${req.cidr} is not inside an administrator-approved network.`, [{ field: 'cidr', message: 'Not inside an authorized network' }])
      if (db.jobs.some((j) => j.status === 'RUNNING' && refreshJob(j).status === 'RUNNING')) throw problem(409, 'Job already running', 'Only one discovery job can run at a time.')
      const rate = Math.min(Math.max(req.rateLimitPps ?? 20, 1), 50)
      const job = {
        id: uuid(), cidr: `${formatIpv4(c.network)}/${c.prefix}`, status: 'QUEUED' as const, useSnmp: req.useSnmp, totalHosts: hostCount(c), scannedHosts: 0, foundHosts: 0,
        createdAt: iso(now()), startedAt: iso(now() + 600), rate, seedKey: req.cidr,
      }
      db.jobs.push(job)
      audit('inventory', 'DISCOVERY_STARTED', 'DiscoveryJob', job.cidr)
      return { ...job }
    },
    async cancel(id) {
      await latency()
      requireRole('NETWORK_ADMIN')
      const j = db.jobs.find((x) => x.id === id)
      if (!j) throw notFound('Discovery job')
      refreshJob(j)
      if (j.status === 'RUNNING' || j.status === 'QUEUED') { j.status = 'CANCELLED'; j.finishedAt = iso(now()) }
    },
    async importHosts(jobId, hosts) {
      await latency()
      requireRole('NETWORK_ADMIN')
      const job = db.jobs.find((x) => x.id === jobId)
      if (!job) throw notFound('Discovery job')
      const found = refreshJob(job).hosts ?? []
      const created: Device[] = []
      for (const h of hosts) {
        const host = found.find((x) => x.id === h.hostId)
        if (!host || host.status !== 'NEW') continue
        const req: DeviceRequest = {
          name: h.name, ipAddress: host.ipAddress, type: h.type, manufacturer: host.vendor, operatingSystem: host.sysDescr,
          siteId: h.siteId, credentialId: h.credentialId, environment: host.ipAddress.startsWith('192.168.77.') ? 'LAB' : 'PRODUCTION', monitoringEnabled: true,
          description: `Imported from discovery ${job.cidr}`,
        }
        validateDevice(req)
        const d = applyRequest(undefined, req)
        db.devices.push(d)
        db.importedHosts.set(h.hostId, 'IMPORTED')
        created.push(liveDevice(d))
      }
      audit('inventory', 'DISCOVERY_IMPORTED', 'DiscoveryJob', `${created.length} device(s)`)
      return created
    },
  },

  monitoring: {
    async health() {
      await sleep(60)
      return { status: 'ok', mode: 'mock', lastPollAt: iso(Math.floor(now() / 30_000) * 30_000), pollingDevices: db.devices.filter((d) => d.monitoringEnabled).length }
    },
    async overview(q) {
      await latency()
      currentUser()
      const { from, to } = rangeOf(q)
      const span = to - from
      const prevTo = from
      const prevFrom = from - span
      const devs = db.devices.filter((d) => inEnv(d, q.environment))
      const statusCount = (t: number) => {
        const c: Record<DeviceStatus, number> = { UP: 0, DOWN: 0, WARNING: 0, UNKNOWN: 0 }
        for (const d of devs) if (Date.parse(d.createdAt) <= t) c[statusAt(d, t)]++
        return c
      }
      const nowC = statusCount(to)
      const prevC = statusCount(prevTo)
      const step = Math.max(5 * MIN, Math.floor(span / 96))
      const availOf = (a: number, b: number) => avg(devs.filter((d) => d.monitoringEnabled).map((d) => availability(d, a, b, step).pct))
      const deviceIds = new Set(devs.map((d) => d.id))
      const isOpenAt = (i: MockIncident, t: number) => Date.parse(i.openedAt) <= t && (!i.resolvedAt || Date.parse(i.resolvedAt) > t)
      const scoped = db.incidents.filter((i) => !i.deviceId || deviceIds.has(i.deviceId))
      const openNow = scoped.filter((i) => !['RESOLVED', 'CLOSED'].includes(i.status)).length
      const openPrev = scoped.filter((i) => isOpenAt(i, prevTo)).length
      const availNow = availOf(from, to)
      const availPrev = availOf(prevFrom, prevTo)
      const alertsBySeverity = Object.fromEntries(SEVERITIES.map((s) => [s, db.alerts.filter((a) => a.status !== 'RESOLVED' && a.severity === s && (!a.deviceId || deviceIds.has(a.deviceId))).length])) as Record<Severity, number>
      return {
        range: { from: iso(from), to: iso(to) },
        totalDevices: { value: devs.length, previous: devs.filter((d) => Date.parse(d.createdAt) <= prevTo).length, status: 'neutral' },
        devicesUp: { value: nowC.UP, previous: prevC.UP, status: 'good' },
        devicesDown: { value: nowC.DOWN, previous: prevC.DOWN, status: nowC.DOWN ? 'critical' : 'good' },
        devicesWarning: { value: nowC.WARNING, previous: prevC.WARNING, status: nowC.WARNING ? 'warning' : 'good' },
        activeIncidents: { value: openNow, previous: openPrev, status: openNow ? (scoped.some((i) => i.severity === 'CRITICAL' && !['RESOLVED', 'CLOSED'].includes(i.status)) ? 'critical' : 'warning') : 'good' },
        avgAvailabilityPct: { value: round(availNow), previous: round(availPrev), status: availNow >= 99.5 ? 'good' : availNow >= 98 ? 'warning' : 'critical' },
        statusDistribution: nowC, alertsBySeverity, dataSources: ['SIMULATED'],
      }
    },
    async config(deviceId) { await latency(); currentUser(); return { ...configOf(deviceId) } },
    async updateConfig(deviceId, cfg) {
      await latency()
      requireRole('NETWORK_ADMIN')
      const current = configOf(deviceId)
      if (cfg.version !== current.version) throw problem(409, 'Conflict', 'Configuration changed since you loaded it.')
      const errors: { field: string; message: string }[] = []
      if (cfg.icmpIntervalS < 10 || cfg.icmpIntervalS > 3600) errors.push({ field: 'icmpIntervalS', message: '10–3600 s' })
      if (cfg.snmpIntervalS < 30 || cfg.snmpIntervalS > 3600) errors.push({ field: 'snmpIntervalS', message: '30–3600 s' })
      if (cfg.icmpTimeoutMs < 100 || cfg.icmpTimeoutMs > 10000) errors.push({ field: 'icmpTimeoutMs', message: '100–10000 ms' })
      if (cfg.failureThreshold < 1 || cfg.failureThreshold > 20) errors.push({ field: 'failureThreshold', message: '1–20' })
      if (cfg.recoveryThreshold < 1 || cfg.recoveryThreshold > 20) errors.push({ field: 'recoveryThreshold', message: '1–20' })
      if (errors.length) throw problem(400, 'Validation failed', 'Some fields are invalid.', errors)
      const next = { ...cfg, version: current.version + 1 }
      db.configs.set(deviceId, next)
      audit('monitoring', 'MONITORING_CONFIG_UPDATED', 'MonitoringConfiguration', deviceId)
      return next
    },
    async state(deviceId) {
      await sleep(100)
      const d = deviceById(deviceId)
      if (!d) throw notFound('Device')
      return stateOf(d)
    },
    async states() { await latency(); currentUser(); return db.devices.map(stateOf) },
    async checks(deviceId, q) {
      await latency()
      const d = deviceById(deviceId)
      if (!d) throw notFound('Device')
      const cfg = configOf(deviceId)
      const { from, to } = rangeOf(q)
      const stepMs = cfg.icmpIntervalS * 1000
      const list: MonitoringCheck[] = []
      for (let t = Math.floor(to / stepMs) * stepMs; t >= from && list.length < 200; t -= stepMs) {
        if (t < Date.parse(d.createdAt)) break
        const ok = reachable(d, t)
        const rtt = deviceValue(d, 'icmp.rtt_avg_ms', t)
        const loss = Math.round(deviceValue(d, 'icmp.loss_pct', t) ?? 100)
        const received = ok ? Math.round(cfg.icmpPacketCount * (1 - loss / 100)) : 0
        list.push({
          id: Math.floor(t / 1000), deviceId, type: 'ICMP', startedAt: iso(t), durationMs: ok ? Math.round(200 * cfg.icmpPacketCount + (rtt ?? 0) * cfg.icmpPacketCount) : cfg.icmpTimeoutMs * cfg.icmpPacketCount,
          success: received > 0, packetsSent: cfg.icmpPacketCount, packetsReceived: received, packetLossPct: round((1 - received / cfg.icmpPacketCount) * 100),
          rttMinMs: rtt !== null && ok ? round(rtt * 0.8) : undefined, rttAvgMs: rtt !== null && ok ? round(rtt) : undefined, rttMaxMs: rtt !== null && ok ? round(rtt * (1.3 + noise(d.id, t) * 0.5)) : undefined,
          errorCode: received > 0 ? undefined : 'TIMEOUT', errorMessage: received > 0 ? undefined : `No reply within ${cfg.icmpTimeoutMs} ms`, source: 'SIMULATED',
        })
      }
      return paginate(list, 0, 200)
    },
    async transitions(q) {
      await latency()
      currentUser()
      const { from, to } = rangeOf(q)
      const out: StatusTransition[] = []
      const devs = db.devices.filter((d) => (!q.deviceId || d.id === q.deviceId) && inEnv(d, q.environment))
      const step = Math.max(MIN, Math.min(5 * MIN, Math.floor((to - from) / 2000)))
      for (const d of devs) {
        let prev: DeviceStatus | null = null
        for (const t of timeline(Math.max(from, Date.parse(d.createdAt)), to, step)) {
          const s = statusAt(d, t)
          if (prev && s !== prev) {
            const reason = s === 'DOWN' ? `${configOf(d.id).failureThreshold} consecutive ICMP checks failed` : s === 'UP' && prev === 'DOWN' ? `${configOf(d.id).recoveryThreshold} consecutive successful checks` : s === 'WARNING' ? 'Latency or packet loss above warning threshold' : s === 'UP' ? 'Back within thresholds' : 'Monitoring state changed'
            out.push({ deviceId: d.id, deviceName: d.name, fromStatus: prev, toStatus: s, reason, occurredAt: iso(t) })
          }
          prev = s
        }
      }
      return out.sort((a, b) => b.occurredAt.localeCompare(a.occurredAt))
    },
    async pollNow(deviceId) {
      requireRole(...OPERATOR_PLUS)
      if (!deviceById(deviceId)) throw notFound('Device')
      await sleep(700)
    },
    async metrics(q) {
      await latency()
      currentUser()
      const { from, to } = rangeOf(q)
      const step = pickStep(to - from)
      const d = q.deviceId ? deviceById(q.deviceId) : undefined
      if (q.interfaceId) {
        const i = db.interfaces.find((x) => x.id === q.interfaceId)
        const dev = i ? deviceById(i.deviceId) : undefined
        if (!i || !dev) throw notFound('Interface')
        return q.keys.map((key) => ({
          metricKey: key, unit: METRIC_UNITS[key] ?? '', source: 'SIMULATED', resolution: resolutionOf(step), deviceId: dev.id, interfaceId: i.id, label: `${dev.name} ${i.name}`,
          points: buildPoints((t) => interfaceValue(dev, i, key, t), from, to, step),
        }))
      }
      if (!d) throw notFound('Device')
      return q.keys.map((key) => deviceSeries(d, key, from, to, step))
    },
    async aggregate(q) {
      await latency()
      currentUser()
      const { from, to } = rangeOf(q)
      const step = pickStep(to - from, 120)
      const devs = db.devices.filter((d) => inEnv(d, q.environment) && d.monitoringEnabled)
      return q.keys.map((key) => {
        let points: Point[]
        if (key === 'availability_pct') {
          // availability over each bucket rather than an instant sample
          points = timeline(from, to, step).map((t) => ({ ts: iso(t), value: round(avg(devs.map((d) => availability(d, t - step, t, Math.max(MIN, step / 6)).pct))) }))
        } else if (key.startsWith('if.')) {
          const ifs = db.interfaces.flatMap((i) => {
            const d = devs.find((x) => x.id === i.deviceId)
            return d && i.speedBps && (q.scope !== 'wan' || isWan(d, i)) ? [[d, i] as const] : []
          })
          points = aggregatePoints((t) => ifs.map(([d, i]) => interfaceValue(d, i, key, t)).filter((v): v is number => v !== null), from, to, step, q.agg)
        } else {
          points = aggregatePoints((t) => devs.map((d) => deviceValue(d, key, t)).filter((v): v is number => v !== null), from, to, step, q.agg)
        }
        return { metricKey: key, unit: METRIC_UNITS[key] ?? '', source: 'SIMULATED' as const, resolution: resolutionOf(step), deviceId: 'network', label: `${q.agg}(${key})`, points }
      })
    },
    async interfaces(q) {
      await latency()
      currentUser()
      const t = now()
      return db.interfaces.filter((i) => !q.deviceId || i.deviceId === q.deviceId).flatMap((i) => {
        const d = deviceById(i.deviceId)
        if (!d) return []
        const v = (k: string) => interfaceValue(d, i, k, t) ?? undefined
        const live = d.profile.snmp && !!d.credential
        const operStatus = !reachable(d, t) ? 'DOWN' : i.operStatus
        return [{
          ...i, operStatus, deviceName: d.name,
          inBps: live ? v('if.in_bps') : undefined, outBps: live ? v('if.out_bps') : undefined,
          utilInPct: live ? v('if.util_in_pct') : undefined, utilOutPct: live ? v('if.util_out_pct') : undefined,
          inErrorsPerS: live ? v('if.in_errors') : undefined, outErrorsPerS: live ? v('if.out_errors') : undefined,
          inDiscardsPerS: live ? v('if.in_discards') : undefined, outDiscardsPerS: live ? v('if.out_discards') : undefined,
          lastSampleAt: live ? iso(Math.floor(t / 300_000) * 300_000) : undefined, source: live ? 'SIMULATED' as const : undefined,
        }]
      })
    },
    async interfaceEvents(interfaceId) {
      await latency()
      const i = db.interfaces.find((x) => x.id === interfaceId)
      if (!i) throw notFound('Interface')
      const r = mulberry32(hashString(interfaceId))
      const events: InterfaceEvent[] = Array.from({ length: 3 + Math.floor(r() * 4) }, (_, k) => {
        const down = k % 2 === 0
        return { interfaceId, adminStatus: 'UP' as const, operStatus: down ? ('DOWN' as const) : ('UP' as const), occurredAt: iso(now() - (k + 1) * (2 + r() * 20) * HOUR) }
      })
      events.unshift({ interfaceId, adminStatus: i.adminStatus === 'DOWN' ? 'UP' : i.adminStatus, operStatus: i.operStatus === 'DOWN' ? 'DOWN' : 'UP', occurredAt: i.lastChange ?? iso(now() - DAY) })
      return events.sort((a, b) => b.occurredAt.localeCompare(a.occurredAt))
    },
    async rules() { await latency(); currentUser(); return [...db.rules] },
    async saveRule(rule) {
      await latency()
      requireRole('NETWORK_ADMIN')
      if (!rule.name.trim()) throw problem(400, 'Validation failed', 'Name is required.', [{ field: 'name', message: 'Required' }])
      if (!Number.isFinite(rule.threshold)) throw problem(400, 'Validation failed', 'Threshold must be a number.', [{ field: 'threshold', message: 'Number required' }])
      if (db.rules.some((r) => r.id !== rule.id && r.name === rule.name)) throw problem(409, 'Conflict', 'Rule name already used.', [{ field: 'name', message: 'Already used' }])
      const saved = { ...rule, id: rule.id ?? uuid() }
      db.rules = rule.id ? db.rules.map((r) => (r.id === rule.id ? saved : r)) : [...db.rules, saved]
      audit('monitoring', rule.id ? 'RULE_UPDATED' : 'RULE_CREATED', 'MonitoringRule', saved.name)
      return saved
    },
    async removeRule(id) {
      await latency()
      requireRole('NETWORK_ADMIN')
      db.rules = db.rules.filter((r) => r.id !== id)
      audit('monitoring', 'RULE_DELETED', 'MonitoringRule', id)
    },
    async anomalies(q) {
      await latency()
      currentUser()
      const { from } = rangeOf(q)
      const devIds = new Set(db.devices.filter((d) => inEnv(d, q.environment)).map((d) => d.id))
      const list = db.anomalies.filter((a) => devIds.has(a.deviceId) && (!q.deviceId || a.deviceId === q.deviceId) && (!q.status || a.status === q.status) &&
        (!q.severity || a.severity === q.severity) && (a.status === 'ACTIVE' || Date.parse(a.lastDetectedAt) >= from))
      return paginate(list, 0, 200, 'lastDetectedAt,desc')
    },
    async analyze(deviceId) {
      requireRole('NETWORK_ADMIN')
      await sleep(1400)
      const t = now()
      const touched: Anomaly[] = []
      for (const a of db.anomalies) {
        if (a.status === 'ACTIVE' && (!deviceId || a.deviceId === deviceId)) {
          a.lastDetectedAt = iso(t)
          a.occurrenceCount++ // de-duplication: an ongoing anomaly is updated, not re-created
          touched.push({ ...a })
        }
      }
      return touched
    },
    subscribe(listener) {
      const timer = setInterval(() => {
        const t = now()
        const live = db.devices.filter((d) => d.monitoringEnabled)
        const d = live[Math.floor(Math.random() * live.length)]
        if (!d) return
        const event: StreamEvent = { type: 'check.completed', deviceId: d.id, success: reachable(d, t), rttMs: deviceValue(d, 'icmp.rtt_avg_ms', t) ?? undefined, at: iso(t) }
        listener(event)
      }, 4000)
      return () => clearInterval(timer)
    },
  },

  incidents: {
    async alerts(q) {
      await latency()
      currentUser()
      const list = db.alerts.filter((a) => (!q.status || a.status === q.status) && (!q.severity || a.severity === q.severity) && (!q.deviceId || a.deviceId === q.deviceId))
      return paginate(list, q.page, q.size ?? 50, q.sort ?? 'lastSeenAt,desc', (a, f) => (f === 'severity' ? SEVERITIES.indexOf(a.severity) : (a as unknown as Record<string, unknown>)[f]))
    },
    async acknowledgeAlert(id) {
      await latency()
      const u = requireRole(...OPERATOR_PLUS)
      const a = db.alerts.find((x) => x.id === id)
      if (!a) throw notFound('Alert')
      if (a.status !== 'FIRING') throw problem(409, 'Illegal transition', `Alert is already ${a.status.toLowerCase()}.`)
      Object.assign(a, { status: 'ACKNOWLEDGED', acknowledgedBy: u.username })
      return { ...a }
    },
    async resolveAlert(id) {
      await latency()
      requireRole(...OPERATOR_PLUS)
      const a = db.alerts.find((x) => x.id === id)
      if (!a) throw notFound('Alert')
      if (a.status === 'RESOLVED') throw problem(409, 'Illegal transition', 'Alert is already resolved.')
      a.status = 'RESOLVED'
      const inc = a.incidentId ? db.incidents.find((i) => i.id === a.incidentId) : undefined
      if (inc) pushEvent(inc, 'ALERT_RESOLVED', currentUser().username, undefined, undefined, { title: a.title })
      return { ...a }
    },
    async incidentFromAlert(id) {
      await latency()
      const u = requireRole(...OPERATOR_PLUS)
      const a = db.alerts.find((x) => x.id === id)
      if (!a) throw notFound('Alert')
      if (a.incidentId) throw problem(409, 'Already linked', 'This alert is already linked to an incident.')
      const inc = newIncident({ title: a.title + (a.deviceName ? ` — ${a.deviceName}` : ''), severity: a.severity, deviceId: a.deviceId, description: a.message ?? `Created from ${a.source.toLowerCase()} alert.` }, u, 'MANUAL')
      a.incidentId = inc.id
      a.incidentNumber = inc.number
      inc.alertCount = 1
      pushEvent(inc, 'ALERT_LINKED', u.username, undefined, undefined, { title: a.title })
      return liveIncident(inc)
    },
    async list(q) {
      await latency()
      currentUser()
      const s = q.q?.trim().toLowerCase()
      const from = q.from ? Date.parse(q.from) : 0
      const statuses = q.status === undefined ? undefined : Array.isArray(q.status) ? q.status : [q.status]
      const list = db.incidents.filter((i) =>
        (!statuses?.length || statuses.includes(i.status)) && (!q.severity || i.severity === q.severity) && (!q.deviceId || i.deviceId === q.deviceId) &&
        (!q.assigneeId || i.assignee?.id === q.assigneeId) && (!s || i.title.toLowerCase().includes(s) || String(i.number).includes(s) || (i.deviceName ?? '').includes(s)) &&
        (!['RESOLVED', 'CLOSED'].includes(i.status) || Date.parse(i.openedAt) >= from)).map(liveIncident)
      return paginate(list, q.page, q.size, q.sort ?? 'openedAt,desc', (i, f) => (f === 'severity' ? SEVERITIES.indexOf(i.severity) : (i as unknown as Record<string, unknown>)[f]))
    },
    async get(id) { await latency(); currentUser(); return incidentDetail(incidentById(id)) },
    async create(req) {
      await latency()
      const u = requireRole(...OPERATOR_PLUS)
      if (!req.title.trim() || req.title.length > 200) throw problem(400, 'Validation failed', 'Title is required (max 200).', [{ field: 'title', message: 'Required, max 200 characters' }])
      const inc = newIncident(req, u, 'MANUAL')
      if (req.assigneeId) assignTo(inc, req.assigneeId, u.username)
      return liveIncident(inc)
    },
    async changeStatus(id, status, note) {
      await latency()
      const u = requireRole(...OPERATOR_PLUS)
      const i = incidentById(id)
      if (!INCIDENT_TRANSITIONS[i.status].includes(status)) throw problem(409, 'Illegal transition', `Cannot move an incident from ${i.status} to ${status}.`)
      if (status === 'RESOLVED' && i.assignee && i.assignee.id !== u.id && !u.roles.some((r) => r === 'ADMIN' || r === 'NETWORK_ADMIN'))
        throw problem(403, 'Forbidden', 'Only the assignee or an administrator can resolve this incident.')
      const t = iso(now())
      const from = i.status
      i.status = status
      if (status === 'ACKNOWLEDGED' && !i.acknowledgedAt) i.acknowledgedAt = t
      if (status === 'IN_PROGRESS' && !i.acknowledgedAt) i.acknowledgedAt = t
      if (status === 'RESOLVED') { i.resolvedAt = t; i.resolutionNote = note || i.resolutionNote }
      if (status === 'IN_PROGRESS' && from === 'RESOLVED') { i.resolvedAt = undefined }
      if (status === 'CLOSED') i.closedAt = t
      pushEvent(i, 'STATUS_CHANGED', u.username, from, status, note ? { note } : undefined)
      return incidentDetail(i)
    },
    async changeSeverity(id, severity, reason) {
      await latency()
      const u = requireRole(...OPERATOR_PLUS)
      const i = incidentById(id)
      if (i.status === 'CLOSED') throw problem(409, 'Incident closed', 'A closed incident cannot be modified.')
      if (i.severity === severity) return incidentDetail(i)
      pushEvent(i, 'SEVERITY_CHANGED', u.username, i.severity, severity, reason ? { reason } : undefined)
      i.severity = severity
      return incidentDetail(i)
    },
    async assign(id, assigneeId) {
      await latency()
      const u = requireRole(...OPERATOR_PLUS)
      const i = incidentById(id)
      if (i.status === 'CLOSED') throw problem(409, 'Incident closed', 'A closed incident cannot be reassigned.')
      if (assigneeId === null) {
        if (i.assignee) pushEvent(i, 'UNASSIGNED', u.username, i.assignee.username)
        i.assignee = undefined
      } else assignTo(i, assigneeId, u.username)
      return incidentDetail(i)
    },
    async addComment(id, body) {
      await latency()
      const u = requireRole(...OPERATOR_PLUS)
      const i = incidentById(id)
      if (!body.trim() || body.length > 5000) throw problem(400, 'Validation failed', 'Comment must be 1–5000 characters.', [{ field: 'body', message: '1–5000 characters' }])
      const c = { id: uuid(), authorId: u.id, authorUsername: u.username, body: body.trim(), createdAt: iso(now()) }
      i.comments.push(c)
      pushEvent(i, 'COMMENTED', u.username)
      return c
    },
  },

  analytics: {
    async availability(q) {
      await latency()
      currentUser()
      const { from, to } = rangeOf(q)
      const step = Math.max(5 * MIN, Math.floor((to - from) / 400))
      return db.devices.filter((d) => inEnv(d, q.environment) && (!q.deviceIds?.length || q.deviceIds.includes(d.id))).map((d) => {
        const a = availability(d, from, to, step)
        const sampleTs = timeline(from, to, Math.max(step, 30 * MIN))
        const rtts = sampleTs.map((t) => deviceValue(d, 'icmp.rtt_avg_ms', t)).filter((v): v is number => v !== null)
        const loss = sampleTs.map((t) => deviceValue(d, 'icmp.loss_pct', t)).filter((v): v is number => v !== null && v < 100)
        return { deviceId: d.id, deviceName: d.name, type: d.type, availabilityPct: round(a.pct), downtimeMinutes: Math.round(a.downtimeMinutes), outages: a.outages, avgRttMs: rtts.length ? round(avg(rtts)) : undefined, avgLossPct: loss.length ? round(avg(loss)) : undefined }
      }).sort((a, b) => a.availabilityPct - b.availabilityPct)
    },
    async uptimeSummary(q) {
      const rows = await mockApi.analytics.availability(q)
      const [series] = await mockApi.monitoring.aggregate({ keys: ['availability_pct'], agg: 'avg', from: q.from, to: q.to, environment: q.environment })
      return { networkAvailabilityPct: round(avg(rows.map((r) => r.availabilityPct))), totalDowntimeMinutes: rows.reduce((s, r) => s + r.downtimeMinutes, 0), outages: rows.reduce((s, r) => s + r.outages, 0), series: series?.points ?? [] }
    },
    async bandwidth(q) {
      await latency()
      currentUser()
      const { from, to } = rangeOf(q)
      const step = pickStep(to - from, 120)
      const devs = selectDevices(q, (d) => ['ROUTER', 'FIREWALL', 'SWITCH'].includes(d.type) && d.profile.snmp, 5)
      return devs.flatMap((d) => (['if.in_bps', 'if.out_bps'] as const).map((key) => ({
        metricKey: key, unit: 'bps', source: 'SIMULATED' as const, resolution: resolutionOf(step), deviceId: d.id, label: `${d.name} ${key === 'if.in_bps' ? 'in' : 'out'}`,
        points: aggregatePoints((t) => db.interfaces.filter((i) => i.deviceId === d.id).map((i) => interfaceValue(d, i, key, t)).filter((v): v is number => v !== null), from, to, step, 'sum'),
      })))
    },
    async latency(q) {
      await latency()
      const { from, to } = rangeOf(q)
      return selectDevices(q, (d) => d.monitoringEnabled, 6).map((d) => deviceSeries(d, 'icmp.rtt_avg_ms', from, to, pickStep(to - from, 120)))
    },
    async packetLoss(q) {
      await latency()
      const { from, to } = rangeOf(q)
      return selectDevices(q, (d) => d.monitoringEnabled && (d.profile.degraded === 'loss' || d.site?.name === 'Lyon Branch' || d.type === 'ROUTER'), 6)
        .map((d) => deviceSeries(d, 'icmp.loss_pct', from, to, pickStep(to - from, 120)))
    },
    async interfaceUtilization(q) {
      await latency()
      currentUser()
      const { from, to } = rangeOf(q)
      const ts = timeline(from, to, pickStep(to - from, 60))
      return db.interfaces.flatMap((i) => {
        const d = deviceById(i.deviceId)
        if (!d || !inEnv(d, q.environment) || (q.deviceIds?.length && !q.deviceIds.includes(d.id))) return []
        const v = ts.map((t) => interfaceValue(d, i, 'if.util_in_pct', t)).filter((x): x is number => x !== null)
        if (!v.length) return []
        return [{ interfaceId: i.id, deviceName: d.name, name: i.name, avgPct: round(avg(v)), p95Pct: round(percentile(v, 95)), maxPct: round(Math.max(...v)) }]
      }).sort((a, b) => b.p95Pct - a.p95Pct).slice(0, 25)
    },
    async deviceComparison(q) {
      await latency()
      const { from, to } = rangeOf(q)
      const ts = timeline(from, to, pickStep(to - from, 80))
      const keys = ['icmp.rtt_avg_ms', 'icmp.loss_pct', 'cpu.util_pct', 'mem.util_pct']
      return selectDevices(q, (d) => d.type === 'SERVER', 4).map((d) => ({
        deviceId: d.id, name: d.name,
        metrics: Object.fromEntries(keys.map((k) => {
          const v = ts.map((t) => deviceValue(d, k, t)).filter((x): x is number => x !== null)
          return [k, { avg: round(avg(v)), p95: round(percentile(v, 95)), max: round(v.length ? Math.max(...v) : 0) }]
        })),
      }))
    },
    async incidents(q) {
      await latency()
      currentUser()
      const { from, to } = rangeOf(q)
      const inRange = db.incidents.filter((i) => Date.parse(i.openedAt) >= from && Date.parse(i.openedAt) <= to)
      const days = Math.max(1, Math.ceil((to - from) / DAY))
      const frequency = Array.from({ length: days }, (_, k) => {
        const start = Math.floor(from / DAY) * DAY + k * DAY
        return { ts: iso(start), value: db.incidents.filter((i) => Date.parse(i.openedAt) >= start && Date.parse(i.openedAt) < start + DAY).length }
      })
      const resolved = inRange.filter((i) => i.resolvedAt)
      const acked = inRange.filter((i) => i.acknowledgedAt)
      const byDevice = new Map<string, number>()
      for (const i of inRange) byDevice.set(i.deviceName ?? '(no device)', (byDevice.get(i.deviceName ?? '(no device)') ?? 0) + 1)
      return {
        frequency,
        bySeverity: Object.fromEntries(SEVERITIES.map((s) => [s, inRange.filter((i) => i.severity === s).length])) as Record<Severity, number>,
        byDevice: [...byDevice.entries()].map(([deviceName, count]) => ({ deviceName, count })).sort((a, b) => b.count - a.count),
        mttrMinutes: Math.round(avg(resolved.map((i) => (Date.parse(i.resolvedAt as string) - Date.parse(i.openedAt)) / MIN))),
        mttaMinutes: Math.round(avg(acked.map((i) => (Date.parse(i.acknowledgedAt as string) - Date.parse(i.openedAt)) / MIN))),
      }
    },
    async compare(q) {
      const agg = q.metric === 'if.in_bps' || q.metric === 'if.out_bps' ? 'sum' : 'avg'
      const scope = q.metric.startsWith('if.') ? 'wan' : undefined
      const [current] = await mockApi.monitoring.aggregate({ keys: [q.metric], agg, from: q.from, to: q.to, scope })
      const [previous] = await mockApi.monitoring.aggregate({ keys: [q.metric], agg, from: q.compareFrom, to: q.compareTo, scope })
      const mean = (s?: Series) => avg((s?.points ?? []).map((p) => p.value).filter((v): v is number => v !== null))
      const a = mean(current)
      const b = mean(previous)
      return { current: current as Series, previous: previous as Series, deltaPct: b ? round(((a - b) / b) * 100) : 0 }
    },
    async reportCsv(type: ReportType, q) {
      switch (type) {
        case 'availability':
          return csv((await mockApi.analytics.availability(q)).map((r) => ({ device: r.deviceName, type: r.type, availability_pct: r.availabilityPct, downtime_min: r.downtimeMinutes, outages: r.outages, avg_rtt_ms: r.avgRttMs, avg_loss_pct: r.avgLossPct, source: 'SIMULATED' })))
        case 'interfaces':
          return csv((await mockApi.analytics.interfaceUtilization(q)).map((r) => ({ device: r.deviceName, interface: r.name, avg_util_pct: r.avgPct, p95_util_pct: r.p95Pct, max_util_pct: r.maxPct, source: 'SIMULATED' })))
        case 'incidents': {
          const { from, to } = rangeOf(q)
          return csv(db.incidents.filter((i) => Date.parse(i.openedAt) >= from && Date.parse(i.openedAt) <= to).map(liveIncident).map((i) => ({
            number: `INC-${String(i.number).padStart(6, '0')}`, title: i.title, severity: i.severity, status: i.status, device: i.deviceName, assignee: i.assignee?.username,
            opened_at: i.openedAt, acknowledged_at: i.acknowledgedAt, resolved_at: i.resolvedAt, duration_min: Math.round(i.durationSeconds / 60),
          })))
        }
        default: {
          const series = type === 'bandwidth' ? await mockApi.analytics.bandwidth(q) : type === 'latency' ? await mockApi.analytics.latency(q) : await mockApi.analytics.packetLoss(q)
          return csv(series.flatMap((s) => s.points.map((p) => ({ timestamp: p.ts, series: s.label, metric: s.metricKey, unit: s.unit, value: p.value, source: s.source }))))
        }
      }
    },
  },
}

// ------------------------------------------------------------------ helpers needing mockApi scope
function stateOf(d: MockDevice): DeviceMonitoringState {
  const t = now()
  const status = statusAt(d, t)
  const cfg = configOf(d.id)
  const downFor = d.profile.downSince ? Math.floor((t - d.profile.downSince) / (cfg.icmpIntervalS * 1000)) + cfg.failureThreshold : 0
  return {
    deviceId: d.id, status, consecutiveFailures: status === 'DOWN' ? downFor : 0,
    consecutiveSuccesses: status === 'DOWN' ? 0 : 50 + Math.floor(noise(d.id, Math.floor(t / 60000)) * 100),
    lastCheckAt: iso(Math.floor(t / (cfg.icmpIntervalS * 1000)) * cfg.icmpIntervalS * 1000),
    lastSuccessAt: status === 'DOWN' ? d.lastSuccessfulCheck : iso(Math.floor(t / (cfg.icmpIntervalS * 1000)) * cfg.icmpIntervalS * 1000),
    lastStatusChangeAt: d.lastStatusChange, lastRttMs: deviceValue(d, 'icmp.rtt_avg_ms', t) ?? undefined,
    lastLossPct: deviceValue(d, 'icmp.loss_pct', t) ?? undefined, availabilityPct24h: round(availability(d, t - DAY, t).pct),
  }
}

function newIncident(req: { title: string; severity: Severity; deviceId?: UUID; description?: string }, u: User, origin: Incident['origin']): MockIncident {
  const d = req.deviceId ? deviceById(req.deviceId) : undefined
  const t = iso(now())
  const inc: MockIncident = {
    id: uuid(), number: db.nextIncidentNumber++, title: req.title.trim(), severity: req.severity, status: 'OPEN', origin,
    deviceId: d?.id, deviceName: d?.name, openedAt: t, durationSeconds: 0, alertCount: 0, version: 0,
    description: req.description?.trim() || undefined, createdBy: u.username, comments: [], timeline: [],
  }
  pushEvent(inc, 'CREATED', u.username, undefined, 'OPEN', { origin })
  db.incidents.unshift(inc)
  audit('incident', 'INCIDENT_CREATED', 'Incident', `INC-${inc.number}`)
  return inc
}
function assignTo(i: MockIncident, assigneeId: UUID, actor: string) {
  const a = db.users.find((u) => u.id === assigneeId && u.enabled && u.roles.some((r) => r !== 'VIEWER'))
  if (!a) throw problem(422, 'Invalid assignee', 'Incidents can only be assigned to active operators or administrators.')
  pushEvent(i, 'ASSIGNED', actor, i.assignee?.username, a.username)
  i.assignee = { id: a.id, username: a.username, fullName: a.fullName }
}
