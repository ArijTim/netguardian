// Mock inventory — a fictional two-site company plus a Docker lab. Every value produced from
// this file is SIMULATED and labelled as such in the UI.
import type {
  Alert, Anomaly, AuthorizedNetwork, Comment, CredentialSummary, Device, DeviceInterface, DeviceStatus, DeviceType,
  Environment, Incident, IncidentStatus, MonitoringRule, Segment, Severity, Site, TimelineEvent, TopologyLink, User,
  LinkType, AuditEvent,
} from '@/types/api'
import { mulberry32, seededUuid } from './rng'

export const BOOT = Date.now()
const MIN = 60_000
const HOUR = 3_600_000
const DAY = 86_400_000
export const iso = (t: number) => new Date(t).toISOString()
export const ago = (ms: number) => iso(BOOT - ms)

// ------------------------------------------------------------------ users
const mkUser = (username: string, fullName: string, roles: User['roles'], lastLoginH: number, createdD: number): User => ({
  id: seededUuid(`user:${username}`), username, email: `${username}@netguardian.local`, fullName, roles,
  enabled: true, lastLoginAt: ago(lastLoginH * HOUR), createdAt: ago(createdD * DAY), preferences: {},
})
export const users: User[] = [
  mkUser('admin', 'Platform Administrator', ['ADMIN'], 1, 120),
  mkUser('n.martin', 'Nadia Martin', ['NETWORK_ADMIN'], 3, 98),
  mkUser('k.benali', 'Karim Benali', ['NETWORK_OPERATOR'], 0.5, 76),
  mkUser('l.dubois', 'Léa Dubois', ['NETWORK_OPERATOR'], 26, 60),
  mkUser('auditor', 'Read-only Auditor', ['VIEWER'], 240, 30),
]

// ------------------------------------------------------------------ sites / segments
export const sites: Site[] = [
  { id: seededUuid('site:par'), name: 'Paris HQ', address: '12 rue de la Paix, Paris', description: 'Headquarters and primary data room' },
  { id: seededUuid('site:lyo'), name: 'Lyon Branch', address: '4 quai Perrache, Lyon', description: 'Regional office, MPLS uplink' },
  { id: seededUuid('site:lab'), name: 'Docker Lab', description: 'Simulation lab (docker-compose profile "lab")' },
]
const [PAR, LYO, LAB] = sites as [Site, Site, Site]
export const segments: Segment[] = [
  { id: seededUuid('seg:core'), name: 'Core', cidr: '10.0.0.0/24', vlanId: 10, siteId: PAR.id },
  { id: seededUuid('seg:srv'), name: 'Servers', cidr: '10.0.10.0/24', vlanId: 20, siteId: PAR.id },
  { id: seededUuid('seg:usr'), name: 'Users & Wi-Fi', cidr: '10.0.20.0/23', vlanId: 30, siteId: PAR.id },
  { id: seededUuid('seg:dmz'), name: 'DMZ', cidr: '172.16.0.0/24', vlanId: 99, siteId: PAR.id },
  { id: seededUuid('seg:lyo'), name: 'Lyon LAN', cidr: '10.1.0.0/24', vlanId: 110, siteId: LYO.id },
  { id: seededUuid('seg:lab'), name: 'Lab bridge', cidr: '192.168.77.0/24', siteId: LAB.id },
]
const seg = (name: string) => segments.find((s) => s.name === name) as Segment

// ------------------------------------------------------------------ credentials
export const credentials: CredentialSummary[] = [
  { id: seededUuid('cred:v3core'), name: 'core-snmpv3', snmpVersion: 'V3', port: 161, v3Username: 'ng-poller', securityLevel: 'AUTH_PRIV', authProtocol: 'SHA256', privProtocol: 'AES128', hasCommunity: false, hasAuthKey: true, hasPrivKey: true, usedByDevices: 0 },
  { id: seededUuid('cred:v2srv'), name: 'servers-v2c', snmpVersion: 'V2C', port: 161, hasCommunity: true, hasAuthKey: false, hasPrivKey: false, usedByDevices: 0 },
  { id: seededUuid('cred:lab'), name: 'lab-v2c', snmpVersion: 'V2C', port: 161, hasCommunity: true, hasAuthKey: false, hasPrivKey: false, usedByDevices: 0 },
]
const [CRED_V3, CRED_V2, CRED_LAB] = credentials as [CredentialSummary, CredentialSummary, CredentialSummary]

// ------------------------------------------------------------------ devices
/** Extra simulation parameters, never sent to the UI as data. */
export interface DeviceProfile {
  rttBase: number          // ms
  lossBase: number         // %
  cpuBase: number          // %
  memBase: number          // %
  downSince?: number       // epoch ms
  degraded?: 'latency' | 'loss'
  snmp: boolean
}
export interface MockDevice extends Device { profile: DeviceProfile; sysDescr?: string; sysObjectId?: string }

type Def = [name: string, ip: string, type: DeviceType, vendor: string, model: string, os: string, site: Site, segment: string,
  cred: CredentialSummary | null, profile: Partial<DeviceProfile>, env?: Environment, desc?: string]

const defs: Def[] = [
  ['fw-edge-01', '172.16.0.1', 'FIREWALL', 'Fortinet', 'FortiGate 100F', 'FortiOS 7.4.3', PAR, 'DMZ', CRED_V3, { rttBase: 0.9, cpuBase: 28 }, 'PRODUCTION', 'Internet edge, HA primary'],
  ['rt-core-01', '10.0.0.1', 'ROUTER', 'Cisco', 'ISR 4451-X', 'IOS-XE 17.9.4', PAR, 'Core', CRED_V3, { rttBase: 0.7, cpuBase: 22 }],
  ['rt-core-02', '10.0.0.2', 'ROUTER', 'Cisco', 'ISR 4451-X', 'IOS-XE 17.9.4', PAR, 'Core', CRED_V3, { rttBase: 0.8, cpuBase: 18 }],
  ['sw-core-01', '10.0.0.11', 'SWITCH', 'Cisco', 'Catalyst 9300-48P', 'IOS-XE 17.6.5', PAR, 'Core', CRED_V3, { rttBase: 0.5, cpuBase: 14 }],
  ['sw-core-02', '10.0.0.12', 'SWITCH', 'Cisco', 'Catalyst 9300-48P', 'IOS-XE 17.6.5', PAR, 'Core', CRED_V3, { rttBase: 0.5, cpuBase: 12 }],
  ['sw-access-01', '10.0.20.2', 'SWITCH', 'HPE Aruba', '2930F-48G', 'ArubaOS-Switch 16.11', PAR, 'Users & Wi-Fi', CRED_V3, { rttBase: 1.1, cpuBase: 9 }],
  ['sw-access-02', '10.0.20.3', 'SWITCH', 'HPE Aruba', '2930F-48G', 'ArubaOS-Switch 16.11', PAR, 'Users & Wi-Fi', CRED_V3, { rttBase: 1.2, cpuBase: 11 }],
  ['ap-floor-1', '10.0.21.11', 'ACCESS_POINT', 'Ubiquiti', 'U6-Pro', 'UniFi 6.6.77', PAR, 'Users & Wi-Fi', null, { rttBase: 2.4, cpuBase: 31, snmp: false }],
  ['ap-floor-2', '10.0.21.12', 'ACCESS_POINT', 'Ubiquiti', 'U6-Pro', 'UniFi 6.6.77', PAR, 'Users & Wi-Fi', null, { rttBase: 2.6, cpuBase: 27, snmp: false }],
  ['ap-floor-3', '10.0.21.13', 'ACCESS_POINT', 'Ubiquiti', 'U6-Lite', 'UniFi 6.6.77', PAR, 'Users & Wi-Fi', null, { rttBase: 2.9, cpuBase: 22, snmp: false, downSince: BOOT - 47 * MIN }],
  ['srv-db-01', '10.0.10.21', 'SERVER', 'Dell', 'PowerEdge R750', 'Rocky Linux 9.4', PAR, 'Servers', CRED_V2, { rttBase: 0.4, cpuBase: 46, memBase: 78 }, 'PRODUCTION', 'PostgreSQL primary'],
  ['srv-app-01', '10.0.10.31', 'SERVER', 'Dell', 'PowerEdge R650', 'Ubuntu 22.04 LTS', PAR, 'Servers', CRED_V2, { rttBase: 0.4, cpuBase: 38, memBase: 64 }],
  ['srv-app-02', '10.0.10.32', 'SERVER', 'Dell', 'PowerEdge R650', 'Ubuntu 22.04 LTS', PAR, 'Servers', CRED_V2, { rttBase: 0.4, cpuBase: 35, memBase: 61 }],
  ['srv-backup-01', '10.0.10.40', 'SERVER', 'HPE', 'ProLiant DL380 Gen10', 'Debian 12', PAR, 'Servers', CRED_V2, { rttBase: 168, cpuBase: 71, memBase: 58, degraded: 'latency' }, 'PRODUCTION', 'Nightly backup target'],
  ['vm-web-01', '172.16.0.21', 'VIRTUAL_MACHINE', 'VMware', 'ESXi VM', 'Debian 12', PAR, 'DMZ', CRED_V2, { rttBase: 0.6, cpuBase: 24, memBase: 52 }],
  ['vm-web-02', '172.16.0.22', 'VIRTUAL_MACHINE', 'VMware', 'ESXi VM', 'Debian 12', PAR, 'DMZ', CRED_V2, { rttBase: 0.6, cpuBase: 26, memBase: 49 }],
  ['lnx-mon-01', '10.0.10.50', 'LINUX_HOST', 'Supermicro', 'SYS-5019C', 'Ubuntu 24.04 LTS', PAR, 'Servers', CRED_V2, { rttBase: 0.3, cpuBase: 19, memBase: 44 }],
  ['rt-lyon-01', '10.1.0.1', 'ROUTER', 'Cisco', 'ISR 1111-8P', 'IOS-XE 17.6.5', LYO, 'Lyon LAN', CRED_V3, { rttBase: 21, lossBase: 7, cpuBase: 34, degraded: 'loss' }, 'PRODUCTION', 'MPLS CE router'],
  ['sw-lyon-01', '10.1.0.2', 'SWITCH', 'HPE Aruba', '2530-24G', 'ArubaOS-Switch 16.10', LYO, 'Lyon LAN', CRED_V3, { rttBase: 22, cpuBase: 8 }],
  ['ap-lyon-01', '10.1.0.21', 'ACCESS_POINT', 'Ubiquiti', 'U6-Lite', 'UniFi 6.6.77', LYO, 'Lyon LAN', null, { rttBase: 24, cpuBase: 18, snmp: false }],
  ['lab-router-1', '192.168.77.10', 'ROUTER', 'net-snmp', 'snmpd container', 'Debian 12 (container)', LAB, 'Lab bridge', CRED_LAB, { rttBase: 0.12, cpuBase: 4 }, 'LAB', 'Lab SNMP agent emulating a router'],
  ['lab-switch-1', '192.168.77.11', 'SWITCH', 'net-snmp', 'snmpd container', 'Debian 12 (container)', LAB, 'Lab bridge', CRED_LAB, { rttBase: 0.12, cpuBase: 3 }, 'LAB'],
  ['lab-linux-1', '192.168.77.20', 'LINUX_HOST', 'net-snmp', 'snmpd container', 'Debian 12 (container)', LAB, 'Lab bridge', CRED_LAB, { rttBase: 0.15, cpuBase: 12, memBase: 33 }, 'LAB'],
  ['lab-unreachable', '192.168.77.250', 'LINUX_HOST', '—', 'Reserved address', '—', LAB, 'Lab bridge', null, { rttBase: 0.2, cpuBase: 0, snmp: false, downSince: BOOT - 6 * DAY }, 'LAB', 'Intentionally unreachable test target'],
]

function mac(r: () => number): string {
  return Array.from({ length: 6 }, (_, i) => {
    const b = Math.floor(r() * 256)
    return (i === 0 ? b & 0xfe : b).toString(16).padStart(2, '0')
  }).join(':')
}

export const devices: MockDevice[] = defs.map(([name, ip, type, vendor, model, os, site, segName, cred, p, env = 'PRODUCTION', desc]) => {
  const r = mulberry32(name.length * 7919 + ip.length)
  const segment = seg(segName)
  const profile: DeviceProfile = { rttBase: 1, lossBase: 0, cpuBase: 20, memBase: 45, snmp: true, ...p }
  const status: DeviceStatus = profile.downSince ? 'DOWN' : profile.degraded ? 'WARNING' : 'UP'
  if (cred) cred.usedByDevices++
  const createdAt = ago((40 + Math.floor(r() * 300)) * DAY)
  return {
    id: seededUuid(`dev:${name}`), name, ipAddress: ip, macAddress: vendor === '—' ? undefined : mac(r), type,
    manufacturer: vendor === '—' ? undefined : vendor, model, operatingSystem: os,
    site: { id: site.id, name: site.name }, segment: { id: segment.id, name: segment.name, cidr: segment.cidr },
    description: desc, credential: cred ? { id: cred.id, name: cred.name, snmpVersion: cred.snmpVersion } : undefined,
    environment: env, monitoringEnabled: true, status,
    lastSuccessfulCheck: profile.downSince ? iso(profile.downSince - 30_000) : ago(20_000 + Math.floor(r() * 40_000)),
    lastStatusChange: profile.downSince ? iso(profile.downSince) : ago((2 + Math.floor(r() * 20)) * DAY),
    createdAt, updatedAt: createdAt, version: 0, profile,
    sysDescr: profile.snmp ? `${vendor} ${model} — ${os}` : undefined,
    sysObjectId: profile.snmp ? `1.3.6.1.4.1.${vendor === 'Cisco' ? 9 : vendor === 'Fortinet' ? 12356 : vendor === 'net-snmp' ? 8072 : 11}.1.${Math.floor(r() * 3000)}` : undefined,
  }
})
export const deviceByName = (name: string) => devices.find((d) => d.name === name) as MockDevice

// ------------------------------------------------------------------ interfaces
function ifacesFor(d: MockDevice): DeviceInterface[] {
  const r = mulberry32(d.name.length * 31 + d.ipAddress.charCodeAt(d.ipAddress.length - 1))
  const list: Array<[string, string, number]> = []
  switch (d.type) {
    case 'SWITCH':
      for (let i = 1; i <= (d.environment === 'LAB' ? 3 : 12); i++) list.push([`Gi1/0/${i}`, `GigabitEthernet1/0/${i}`, 1e9])
      list.push(['Te1/1/1', 'TenGigabitEthernet1/1/1 — uplink', 1e10])
      break
    case 'ROUTER':
      list.push(['Gi0/0/0', 'GigabitEthernet0/0/0 — WAN', d.site?.name === 'Lyon Branch' ? 1e8 : 1e9], ['Gi0/0/1', 'GigabitEthernet0/0/1 — LAN', 1e9], ['Gi0/0/2', 'GigabitEthernet0/0/2', 1e9], ['Lo0', 'Loopback0', 0])
      break
    case 'FIREWALL':
      list.push(['wan1', 'WAN — ISP A', 1e9], ['wan2', 'WAN — ISP B', 1e9], ['internal', 'Internal', 1e10], ['dmz', 'DMZ', 1e9], ['ha', 'HA heartbeat', 1e9])
      break
    case 'ACCESS_POINT':
      list.push(['eth0', 'Uplink', 1e9], ['wifi0', '2.4 GHz radio', 5.74e8], ['wifi1', '5 GHz radio', 2.4e9])
      break
    default:
      list.push(['eth0', 'Primary NIC', 1e9], ['eth1', 'Backup / storage NIC', 1e10], ['lo', 'Loopback', 0])
  }
  return list.map(([name, description, speed], i) => {
    const down = d.status === 'DOWN' || (d.type === 'SWITCH' && i > 0 && r() < 0.18)
    const adminDown = !down && d.type === 'SWITCH' && r() < 0.05
    return {
      id: seededUuid(`if:${d.name}:${name}`), deviceId: d.id, ifIndex: i + 1, name, description,
      alias: i === 0 && d.type === 'SWITCH' ? 'to rt-core' : undefined, speedBps: speed || undefined,
      macAddress: speed ? mac(r) : undefined, adminStatus: adminDown ? 'DOWN' : 'UP',
      operStatus: adminDown || down ? 'DOWN' : 'UP', monitored: speed > 0, lastChange: ago(Math.floor(r() * 30) * DAY + HOUR),
    }
  })
}
export const interfaces: DeviceInterface[] = devices.flatMap(ifacesFor)

// ------------------------------------------------------------------ documented links
type L = [string, string, string?, string?, LinkType?, number?]
const linkDefs: L[] = [
  ['fw-edge-01', 'rt-core-01', 'internal', 'Gi0/0/0', 'FIBER', 1e10],
  ['fw-edge-01', 'rt-core-02', 'dmz', 'Gi0/0/0', 'FIBER', 1e9],
  ['fw-edge-01', 'vm-web-01', 'dmz', 'eth0', 'VIRTUAL', 1e9],
  ['fw-edge-01', 'vm-web-02', 'dmz', 'eth0', 'VIRTUAL', 1e9],
  ['rt-core-01', 'sw-core-01', 'Gi0/0/1', 'Te1/1/1', 'FIBER', 1e10],
  ['rt-core-02', 'sw-core-02', 'Gi0/0/1', 'Te1/1/1', 'FIBER', 1e10],
  ['sw-core-01', 'sw-core-02', 'Gi1/0/12', 'Gi1/0/12', 'ETHERNET', 1e9],
  ['sw-core-01', 'srv-db-01', 'Gi1/0/1', 'eth0', 'ETHERNET', 1e9],
  ['sw-core-01', 'srv-app-01', 'Gi1/0/2', 'eth0', 'ETHERNET', 1e9],
  ['sw-core-02', 'srv-app-02', 'Gi1/0/2', 'eth0', 'ETHERNET', 1e9],
  ['sw-core-02', 'srv-backup-01', 'Gi1/0/3', 'eth0', 'ETHERNET', 1e9],
  ['sw-core-02', 'lnx-mon-01', 'Gi1/0/4', 'eth0', 'ETHERNET', 1e9],
  ['sw-core-01', 'sw-access-01', 'Gi1/0/10', 'Gi1/0/1', 'ETHERNET', 1e9],
  ['sw-core-02', 'sw-access-02', 'Gi1/0/10', 'Gi1/0/1', 'ETHERNET', 1e9],
  ['sw-access-01', 'ap-floor-1', 'Gi1/0/5', 'eth0', 'ETHERNET', 1e9],
  ['sw-access-01', 'ap-floor-2', 'Gi1/0/6', 'eth0', 'ETHERNET', 1e9],
  ['sw-access-02', 'ap-floor-3', 'Gi1/0/5', 'eth0', 'ETHERNET', 1e9],
  ['rt-core-01', 'rt-lyon-01', 'Gi0/0/2', 'Gi0/0/0', 'VPN', 1e8],
  ['rt-lyon-01', 'sw-lyon-01', 'Gi0/0/1', 'Te1/1/1', 'ETHERNET', 1e9],
  ['sw-lyon-01', 'ap-lyon-01', 'Gi1/0/5', 'eth0', 'ETHERNET', 1e9],
  ['lab-router-1', 'lab-switch-1', 'Gi0/0/1', 'Te1/1/1', 'VIRTUAL', 1e9],
  ['lab-switch-1', 'lab-linux-1', 'Gi1/0/1', 'eth0', 'VIRTUAL', 1e9],
  ['lab-switch-1', 'lab-unreachable', 'Gi1/0/2', undefined, 'VIRTUAL', 1e9],
]
export interface MockLink extends Omit<TopologyLink, 'status'> { description?: string }
export const links: MockLink[] = linkDefs.map(([a, b, ia, ib, t = 'ETHERNET', bw]) => ({
  id: seededUuid(`link:${a}:${b}`), sourceDeviceId: deviceByName(a).id, targetDeviceId: deviceByName(b).id,
  sourceInterface: ia, targetInterface: ib, linkType: t, bandwidthBps: bw,
}))

// ------------------------------------------------------------------ rules
export const rules: MonitoringRule[] = [
  { id: seededUuid('rule:rtt'), name: 'High latency', metricKey: 'icmp.rtt_avg_ms', comparator: 'GT', threshold: 150, sustainS: 300, severity: 'WARNING', autoIncident: false, enabled: true },
  { id: seededUuid('rule:loss'), name: 'Packet loss', metricKey: 'icmp.loss_pct', comparator: 'GTE', threshold: 5, sustainS: 300, severity: 'HIGH', autoIncident: true, enabled: true },
  { id: seededUuid('rule:cpu'), name: 'CPU saturation', metricKey: 'cpu.util_pct', comparator: 'GT', threshold: 90, sustainS: 600, severity: 'HIGH', autoIncident: false, enabled: true },
  { id: seededUuid('rule:mem'), name: 'Memory pressure', metricKey: 'mem.util_pct', comparator: 'GT', threshold: 92, sustainS: 900, severity: 'WARNING', autoIncident: false, enabled: true },
  { id: seededUuid('rule:util'), name: 'Interface saturation', metricKey: 'if.util_in_pct', comparator: 'GT', threshold: 85, sustainS: 300, severity: 'WARNING', deviceType: 'SWITCH', autoIncident: false, enabled: true },
  { id: seededUuid('rule:err'), name: 'Interface errors', metricKey: 'if.in_errors', comparator: 'GT', threshold: 10, sustainS: 120, severity: 'WARNING', autoIncident: false, enabled: false },
]

// ------------------------------------------------------------------ anomalies
const anomalyDef = (key: string, dev: string, metricKey: string, method: Anomaly['method'], observed: number, base: number, lo: number, hi: number,
  score: number, sev: Severity, explanation: string, firstAgoMin: number, lastAgoMin: number, count: number, status: Anomaly['status'] = 'ACTIVE'): Anomaly => ({
  id: seededUuid(`anom:${key}`), deviceId: deviceByName(dev).id, deviceName: dev, metricKey, method, observedValue: observed,
  baselineValue: base, expectedLow: lo, expectedHigh: hi, score, severity: sev, explanation, status,
  firstDetectedAt: ago(firstAgoMin * MIN), lastDetectedAt: ago(lastAgoMin * MIN), occurrenceCount: count,
  source: 'SIMULATED',
})
export const anomalies: Anomaly[] = [
  anomalyDef('a1', 'srv-backup-01', 'icmp.rtt_avg_ms', 'ZSCORE', 182.4, 3.1, 0.8, 6.4, 0.97, 'HIGH', 'Latency 182.4 ms is 41σ above the 24 h baseline (3.1 ± 1.1 ms). Started with the nightly backup window and has not recovered.', 190, 2, 38),
  anomalyDef('a2', 'rt-lyon-01', 'icmp.loss_pct', 'EWMA', 11.5, 0.4, 0, 2, 0.88, 'HIGH', 'Packet loss 11.5% exceeds the EWMA band (0–2%) for 9 consecutive samples on the MPLS uplink.', 95, 1, 19),
  anomalyDef('a3', 'srv-db-01', 'cpu.util_pct', 'ISOLATION_FOREST', 94.2, 47, 30, 68, 0.81, 'WARNING', 'Isolation Forest flagged CPU 94.2% together with memory 88% as an unusual combination for this host at this time of day.', 210, 160, 9, 'CLEARED'),
  anomalyDef('a4', 'sw-core-01', 'if.in_bps', 'ZSCORE', 812e6, 210e6, 40e6, 420e6, 0.74, 'WARNING', 'Inbound traffic on Te1/1/1 reached 812 Mbps, 4.8σ above the same-hour baseline (210 Mbps).', 26 * 60, 25 * 60, 4, 'CLEARED'),
  anomalyDef('a5', 'ap-floor-3', 'icmp.reachable', 'AVAILABILITY_CHANGE', 0, 1, 1, 1, 1, 'CRITICAL', 'Device stopped answering ICMP after 30 days at 100% availability. Confirmed DOWN after 3 consecutive failed checks.', 47, 1, 47),
  anomalyDef('a6', 'fw-edge-01', 'cpu.util_pct', 'EWMA', 63, 28, 15, 45, 0.58, 'INFO', 'CPU 63% above the moving-average band (15–45%) during a session spike; returned to normal within 12 minutes.', 1500, 1488, 3, 'CLEARED'),
  anomalyDef('a7', 'sw-access-02', 'if.in_errors', 'THRESHOLD', 37, 0, 0, 2, 0.66, 'WARNING', 'Repeated input errors on Gi1/0/5 (37 err/s) — possible cabling or duplex issue towards ap-floor-3.', 52, 3, 14),
]

// ------------------------------------------------------------------ alerts & incidents
const op = users[2] as User
const op2 = users[3] as User
const nadia = users[1] as User
const summary = (u: User) => ({ id: u.id, username: u.username, fullName: u.fullName })

export interface MockIncident extends Incident {
  description?: string; resolutionNote?: string; createdBy?: string; comments: Comment[]; timeline: TimelineEvent[]
}
let eventSeq = 1
const ev = (type: TimelineEvent['type'], actor: string, at: number, fromValue?: string, toValue?: string, details?: Record<string, unknown>): TimelineEvent =>
  ({ id: eventSeq++, type, actor, fromValue, toValue, details, occurredAt: iso(at) })

interface IncDef {
  key: string; title: string; sev: Severity; status: IncidentStatus; dev?: string; origin: Incident['origin']
  openedAgo: number; assignee?: User; desc: string; ackAfter?: number; resolveAfter?: number; closeAfter?: number
  comments?: Array<[User, number, string]>; resolution?: string
}
const incDefs: IncDef[] = [
  { key: 'i1', title: 'ap-floor-3 unreachable', sev: 'CRITICAL', status: 'IN_PROGRESS', dev: 'ap-floor-3', origin: 'AUTOMATIC', openedAgo: 46 * MIN, assignee: op, ackAfter: 4 * MIN, desc: 'Access point stopped responding to ICMP. Users on floor 3 report no Wi-Fi.', comments: [[op, 9 * MIN, 'PoE budget on sw-access-02 looks fine. Input errors on Gi1/0/5 are climbing — suspect the patch cable.'], [op, 21 * MIN, 'Facilities dispatched to floor 3 rack to reseat the cable.']] },
  { key: 'i2', title: 'Packet loss on Lyon MPLS uplink', sev: 'HIGH', status: 'ACKNOWLEDGED', dev: 'rt-lyon-01', origin: 'AUTOMATIC', openedAgo: 92 * MIN, assignee: op2, ackAfter: 11 * MIN, desc: 'Sustained loss > 5% on Gi0/0/0 (WAN). Branch users see slow file transfers.', comments: [[op2, 14 * MIN, 'Ticket opened with the carrier, ref MPLS-88412.']] },
  { key: 'i3', title: 'Backup server latency degradation', sev: 'WARNING', status: 'OPEN', dev: 'srv-backup-01', origin: 'AUTOMATIC', openedAgo: 3 * HOUR, desc: 'RTT above 150 ms for more than 5 minutes. Backup jobs running long.' },
  { key: 'i4', title: 'Scheduled firmware upgrade — sw-core-02', sev: 'INFO', status: 'OPEN', dev: 'sw-core-02', origin: 'MANUAL', openedAgo: 5 * HOUR, assignee: nadia, desc: 'Track maintenance window for IOS-XE 17.9 upgrade (Saturday 02:00).' },
  { key: 'i5', title: 'DB server CPU saturation', sev: 'HIGH', status: 'RESOLVED', dev: 'srv-db-01', origin: 'AUTOMATIC', openedAgo: 3.5 * HOUR, assignee: op, ackAfter: 6 * MIN, resolveAfter: 52 * MIN, desc: 'CPU > 90% for 10 minutes.', comments: [[op, 30 * MIN, 'Runaway reporting query identified, killed with the DBA team.']], resolution: 'Long-running analytics query terminated; query timeout added.' },
  { key: 'i6', title: 'Core uplink traffic spike', sev: 'WARNING', status: 'CLOSED', dev: 'sw-core-01', origin: 'AUTOMATIC', openedAgo: 26 * HOUR, assignee: op2, ackAfter: 8 * MIN, resolveAfter: 40 * MIN, closeAfter: 3 * HOUR, desc: 'Inbound traffic anomaly on Te1/1/1.', resolution: 'Planned VM migration between hosts; no action needed.' },
  { key: 'i7', title: 'Firewall HA heartbeat flapping', sev: 'HIGH', status: 'CLOSED', dev: 'fw-edge-01', origin: 'MANUAL', openedAgo: 3 * DAY, assignee: nadia, ackAfter: 3 * MIN, resolveAfter: 2.2 * HOUR, closeAfter: 20 * HOUR, desc: 'HA link reported down/up 6 times in 10 minutes.', resolution: 'Replaced faulty SFP on ha port.' },
  { key: 'i8', title: 'Lab host unreachable (expected)', sev: 'INFO', status: 'CLOSED', dev: 'lab-unreachable', origin: 'AUTOMATIC', openedAgo: 6 * DAY, assignee: op, ackAfter: 15 * MIN, resolveAfter: 20 * MIN, closeAfter: 30 * MIN, desc: 'Test target in the simulation lab is intentionally unreachable.', resolution: 'Expected behaviour — lab scenario.' },
  { key: 'i9', title: 'Wi-Fi controller certificate expiring', sev: 'WARNING', status: 'RESOLVED', origin: 'MANUAL', openedAgo: 9 * DAY, assignee: op2, ackAfter: 1 * HOUR, resolveAfter: 1.5 * DAY, desc: 'Certificate expires in 14 days.', resolution: 'Certificate renewed.' },
  { key: 'i10', title: 'App server memory leak', sev: 'HIGH', status: 'CLOSED', dev: 'srv-app-02', origin: 'AUTOMATIC', openedAgo: 12 * DAY, assignee: op, ackAfter: 20 * MIN, resolveAfter: 5 * HOUR, closeAfter: 1 * DAY, desc: 'Memory above 92% for 15 minutes.', resolution: 'Service restarted, fix deployed in v2.4.1.' },
  { key: 'i11', title: 'Lyon switch reboot', sev: 'WARNING', status: 'CLOSED', dev: 'sw-lyon-01', origin: 'AUTOMATIC', openedAgo: 17 * DAY, assignee: op2, ackAfter: 5 * MIN, resolveAfter: 25 * MIN, closeAfter: 2 * HOUR, desc: 'sysUpTime reset detected.', resolution: 'Power outage at branch; UPS battery replaced.' },
  { key: 'i12', title: 'Edge firewall high session count', sev: 'WARNING', status: 'CLOSED', dev: 'fw-edge-01', origin: 'AUTOMATIC', openedAgo: 23 * DAY, assignee: nadia, ackAfter: 9 * MIN, resolveAfter: 1.1 * HOUR, closeAfter: 4 * HOUR, desc: 'Sessions above 80% of the platform limit.', resolution: 'Blocked scanning source at the ISP edge.' },
]

export const incidents: MockIncident[] = incDefs.map((d, i) => {
  const opened = BOOT - d.openedAgo
  const device = d.dev ? deviceByName(d.dev) : undefined
  const timeline: TimelineEvent[] = [ev('CREATED', d.origin === 'AUTOMATIC' ? 'system' : (d.assignee ?? nadia).username, opened, undefined, 'OPEN', { origin: d.origin })]
  if (d.origin === 'AUTOMATIC') timeline.push(ev('ALERT_LINKED', 'system', opened + 1000, undefined, undefined, { title: d.title }))
  if (d.assignee) timeline.push(ev('ASSIGNED', 'k.benali', opened + 60_000, undefined, d.assignee.username))
  const ackAt = d.ackAfter ? opened + d.ackAfter : undefined
  if (ackAt) timeline.push(ev('STATUS_CHANGED', (d.assignee ?? op).username, ackAt, 'OPEN', 'ACKNOWLEDGED'))
  if (['IN_PROGRESS', 'RESOLVED', 'CLOSED'].includes(d.status) && ackAt) timeline.push(ev('STATUS_CHANGED', (d.assignee ?? op).username, ackAt + 2 * MIN, 'ACKNOWLEDGED', 'IN_PROGRESS'))
  const comments: Comment[] = (d.comments ?? []).map(([u, after, body], ci) => {
    timeline.push(ev('COMMENTED', u.username, opened + after))
    return { id: seededUuid(`c:${d.key}:${ci}`), authorId: u.id, authorUsername: u.username, body, createdAt: iso(opened + after) }
  })
  const resolvedAt = d.resolveAfter ? opened + d.resolveAfter : undefined
  if (resolvedAt) timeline.push(ev('STATUS_CHANGED', (d.assignee ?? op).username, resolvedAt, 'IN_PROGRESS', 'RESOLVED'))
  const closedAt = d.closeAfter && resolvedAt ? resolvedAt + d.closeAfter : undefined
  if (closedAt) timeline.push(ev('STATUS_CHANGED', nadia.username, closedAt, 'RESOLVED', 'CLOSED'))
  timeline.sort((a, b) => a.occurredAt.localeCompare(b.occurredAt))
  return {
    id: seededUuid(`inc:${d.key}`), number: 1040 + incDefs.length - i, title: d.title, severity: d.sev, status: d.status,
    origin: d.origin, deviceId: device?.id, deviceName: device?.name, assignee: d.assignee ? summary(d.assignee) : undefined,
    openedAt: iso(opened), acknowledgedAt: ackAt ? iso(ackAt) : undefined, resolvedAt: resolvedAt ? iso(resolvedAt) : undefined,
    closedAt: closedAt ? iso(closedAt) : undefined, durationSeconds: 0, alertCount: d.origin === 'AUTOMATIC' ? 1 : 0, version: 0,
    description: d.desc, resolutionNote: d.resolution, createdBy: d.origin === 'AUTOMATIC' ? 'system' : (d.assignee ?? nadia).username,
    comments, timeline,
  }
})

const alertDef = (key: string, source: Alert['source'], sev: Severity, status: Alert['status'], title: string, dev: string,
  metricKey: string | undefined, observed: number | undefined, threshold: number | undefined, firstAgo: number, lastAgo: number, count: number, incKey?: string): Alert => {
  const inc = incKey ? incidents.find((i) => i.id === seededUuid(`inc:${incKey}`)) : undefined
  const d = deviceByName(dev)
  return {
    id: seededUuid(`alert:${key}`), fingerprint: `${d.id.slice(0, 8)}|${metricKey ?? 'status'}|${source}`, source, severity: sev, status, title,
    message: undefined, deviceId: d.id, deviceName: d.name, metricKey, observedValue: observed, thresholdValue: threshold,
    firstSeenAt: ago(firstAgo), lastSeenAt: ago(lastAgo), occurrenceCount: count,
    acknowledgedBy: status !== 'FIRING' ? op.username : undefined, incidentId: inc?.id, incidentNumber: inc?.number, dataSource: 'SIMULATED',
  }
}
export const alerts: Alert[] = [
  alertDef('al1', 'STATUS', 'CRITICAL', 'ACKNOWLEDGED', 'Device DOWN — 3 consecutive ICMP failures', 'ap-floor-3', 'icmp.reachable', 0, 1, 47 * MIN, 30_000, 47, 'i1'),
  alertDef('al2', 'RULE', 'HIGH', 'ACKNOWLEDGED', 'Packet loss ≥ 5% for 5 min', 'rt-lyon-01', 'icmp.loss_pct', 11.5, 5, 93 * MIN, 60_000, 19, 'i2'),
  alertDef('al3', 'RULE', 'WARNING', 'FIRING', 'Latency > 150 ms for 5 min', 'srv-backup-01', 'icmp.rtt_avg_ms', 182.4, 150, 3 * HOUR, 60_000, 38, 'i3'),
  alertDef('al4', 'ANOMALY', 'HIGH', 'FIRING', 'Latency anomaly (z-score 41σ)', 'srv-backup-01', 'icmp.rtt_avg_ms', 182.4, 6.4, 190 * MIN, 2 * MIN, 38),
  alertDef('al5', 'ANOMALY', 'WARNING', 'FIRING', 'Repeated input errors on Gi1/0/5', 'sw-access-02', 'if.in_errors', 37, 2, 52 * MIN, 3 * MIN, 14),
  alertDef('al6', 'ANOMALY', 'HIGH', 'FIRING', 'Packet loss anomaly (EWMA band)', 'rt-lyon-01', 'icmp.loss_pct', 11.5, 2, 95 * MIN, 60_000, 19),
  alertDef('al7', 'STATUS', 'INFO', 'FIRING', 'Device DOWN — lab test target', 'lab-unreachable', 'icmp.reachable', 0, 1, 6 * DAY, 30_000, 8600),
  alertDef('al8', 'RULE', 'HIGH', 'RESOLVED', 'CPU > 90% for 10 min', 'srv-db-01', 'cpu.util_pct', 94.2, 90, 3.5 * HOUR, 2.6 * HOUR, 9, 'i5'),
  alertDef('al9', 'ANOMALY', 'WARNING', 'RESOLVED', 'Inbound traffic anomaly on Te1/1/1', 'sw-core-01', 'if.in_bps', 812e6, 420e6, 26 * HOUR, 25 * HOUR, 4, 'i6'),
  alertDef('al10', 'ANOMALY', 'INFO', 'RESOLVED', 'CPU above moving-average band', 'fw-edge-01', 'cpu.util_pct', 63, 45, 25 * HOUR, 24.8 * HOUR, 3),
]
for (const inc of incidents) inc.alertCount = alerts.filter((a) => a.incidentId === inc.id).length

// ------------------------------------------------------------------ discovery & audit
export const authorizedNetworks: AuthorizedNetwork[] = [
  { id: seededUuid('an:lab'), cidr: '192.168.77.0/24', description: 'Docker simulation lab', createdAt: ago(30 * DAY) },
  { id: seededUuid('an:srv'), cidr: '10.0.10.0/24', description: 'Paris server VLAN', createdAt: ago(20 * DAY) },
]

export const auditEvents: AuditEvent[] = [
  ['auth', 'admin', 'USER_LOGIN', 'User', 'admin', 1 * HOUR],
  ['inventory', 'n.martin', 'DEVICE_UPDATED', 'NetworkDevice', 'sw-core-02', 5 * HOUR],
  ['incident', 'k.benali', 'INCIDENT_STATUS_CHANGED', 'Incident', 'INC-001052', 40 * MIN],
  ['inventory', 'n.martin', 'CREDENTIAL_UPDATED', 'DeviceCredential', 'core-snmpv3', 2 * DAY],
  ['inventory', 'admin', 'AUTHORIZED_NETWORK_ADDED', 'AuthorizedNetwork', '10.0.10.0/24', 20 * DAY],
  ['auth', 'admin', 'ROLE_CHANGED', 'User', 'l.dubois', 21 * DAY],
  ['auth', undefined, 'USER_LOGIN_FAILED', 'User', 'root', 3 * HOUR],
  ['inventory', 'n.martin', 'DISCOVERY_STARTED', 'DiscoveryJob', '192.168.77.0/24', 29 * DAY],
].map(([service, actor, action, rtype, rid, agoMs], i) => ({
  id: 900 - i, service: service as string, occurredAt: ago(agoMs as number), actorUsername: actor as string | undefined,
  action: action as string, resourceType: rtype as string, resourceId: rid as string, clientIp: '10.0.20.57', details: {},
}))
