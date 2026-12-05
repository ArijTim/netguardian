// HTTP implementation of NetGuardianApi against the Spring Cloud Gateway (/api).
// Paths and shapes follow docs/API_CONTRACTS.md.
import type { Problem, StreamEvent } from '@/types/api'
import { toQueryString } from '@/lib/utils'
import { ApiError } from './errors'
import { session } from './session'
import type { NetGuardianApi } from './types'

const BASE = '/api'

/**
 * The Java services serialise absent optional fields as `null`, while the contract types them as optional (`?:`).
 * Normalise at the boundary: object properties that are null become absent, except the two fields the contract
 * declares `| null` on purpose (Point.value = gap in a series, Kpi.previous = no previous period). Array items are
 * left untouched.
 */
const NULLABLE_FIELDS = new Set(['value', 'previous'])
function reviveNulls(this: unknown, key: string, v: unknown) {
  return v === null && !Array.isArray(this) && !NULLABLE_FIELDS.has(key) ? undefined : v
}
export const parseJson = <T>(text: string): T => JSON.parse(text, reviveNulls) as T

async function request<T>(method: string, path: string, body?: unknown, accept = 'application/json'): Promise<T> {
  const headers: Record<string, string> = { Accept: accept }
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const token = session.token
  if (token) headers.Authorization = `Bearer ${token}`
  let res: Response
  try {
    res = await fetch(BASE + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) })
  } catch {
    throw new ApiError({ type: 'about:blank', title: 'Network error', status: 0, detail: 'The API gateway is unreachable.' })
  }
  if (res.status === 401 && token) session.clear()
  if (!res.ok) {
    let p: Problem = { type: 'about:blank', title: res.statusText || 'Request failed', status: res.status }
    try { p = { ...p, ...(await res.json()) } } catch { /* non-JSON error body */ }
    throw new ApiError(p)
  }
  if (res.status === 204) return undefined as T
  if (accept === 'text/csv') return (await res.blob()) as T
  const text = await res.text()
  return (text ? parseJson<T>(text) : undefined) as T
}
const get = <T>(path: string, q?: object) => request<T>('GET', path + (q ? toQueryString(q) : ''))
const post = <T>(path: string, body?: unknown) => request<T>('POST', path, body ?? {})
const put = <T>(path: string, body: unknown) => request<T>('PUT', path, body)
const del = (path: string) => request<void>('DELETE', path)

/** SSE over fetch so the bearer token stays in a header (EventSource cannot set headers). */
function subscribe(listener: (e: StreamEvent) => void): () => void {
  const ctrl = new AbortController()
  let retry = 2000
  const run = async () => {
    while (!ctrl.signal.aborted) {
      try {
        const res = await fetch(`${BASE}/monitoring/stream`, { headers: { Accept: 'text/event-stream', Authorization: `Bearer ${session.token ?? ''}` }, signal: ctrl.signal })
        if (!res.ok || !res.body) throw new Error(`stream ${res.status}`)
        retry = 2000
        const reader = res.body.pipeThrough(new TextDecoderStream()).getReader()
        let buf = ''
        for (;;) {
          const { value, done } = await reader.read()
          if (done) break
          buf += value
          let idx
          while ((idx = buf.indexOf('\n\n')) >= 0) {
            const chunk = buf.slice(0, idx)
            buf = buf.slice(idx + 2)
            const data = chunk.split('\n').filter((l) => l.startsWith('data:')).map((l) => l.slice(5).trim()).join('\n')
            if (data) { try { listener(parseJson<StreamEvent>(data)) } catch { /* ignore malformed event */ } }
          }
        }
      } catch {
        if (ctrl.signal.aborted) return
      }
      await new Promise((r) => setTimeout(r, retry))
      retry = Math.min(retry * 2, 30_000)
    }
  }
  void run()
  return () => ctrl.abort()
}

export const httpApi: NetGuardianApi = {
  mode: 'live',
  auth: {
    login: (req) => post('/auth/login', req),
    register: (req) => post('/auth/register', req),
    me: () => get('/auth/me'),
    updateMe: (req) => put('/auth/me', req),
    changePassword: (currentPassword, newPassword) => put('/auth/me/password', { currentPassword, newPassword }),
  },
  users: {
    list: (q) => get('/users', { q, size: 200 }),
    create: (req) => post('/users', req),
    update: (id, req) => put(`/users/${id}`, req),
    remove: (id) => del(`/users/${id}`),
    assignable: () => get('/users/assignable'),
    audit: (q) => get('/audit', q),
  },
  devices: {
    list: (q) => get('/devices', q),
    get: (id) => get(`/devices/${id}`),
    create: (req) => post('/devices', req),
    update: (id, req) => put(`/devices/${id}`, req),
    remove: (id) => del(`/devices/${id}`),
    testConnectivity: (id) => post(`/devices/${id}/connectivity-test`),
    interfaces: (id) => get(`/devices/${id}/interfaces`),
    sites: () => get('/sites'),
    segments: () => get('/segments'),
    credentials: () => get('/credentials'),
    createCredential: (req) => post('/credentials', req),
    removeCredential: (id) => del(`/credentials/${id}`),
  },
  topology: {
    get: () => get('/topology'),
    createLink: (req) => post('/topology/links', req),
    removeLink: (id) => del(`/topology/links/${id}`),
  },
  discovery: {
    authorizedNetworks: () => get('/authorized-networks'),
    addAuthorizedNetwork: (cidr, description) => post('/authorized-networks', { cidr, description }),
    removeAuthorizedNetwork: (id) => del(`/authorized-networks/${id}`),
    jobs: () => get('/discovery/jobs'),
    job: (id) => get(`/discovery/jobs/${id}`),
    start: (req) => post('/discovery/jobs', req),
    cancel: (id) => post(`/discovery/jobs/${id}/cancel`),
    importHosts: (jobId, hosts) => post(`/discovery/jobs/${jobId}/import`, { hosts }),
  },
  monitoring: {
    health: () => get('/monitoring/health'),
    overview: (q) => get('/monitoring/overview', q),
    config: (id) => get(`/monitoring/devices/${id}/config`),
    updateConfig: (id, cfg) => put(`/monitoring/devices/${id}/config`, cfg),
    state: (id) => get(`/monitoring/devices/${id}/state`),
    states: () => get('/monitoring/states'),
    checks: (id, q) => get(`/monitoring/devices/${id}/checks`, { ...q, type: 'ICMP', size: 200 }),
    transitions: (q) => get(q.deviceId ? `/monitoring/devices/${q.deviceId}/transitions` : '/monitoring/transitions', q),
    pollNow: (id) => post(`/monitoring/devices/${id}/poll-now`),
    metrics: (q) => get('/monitoring/metrics', q),
    aggregate: (q) => get('/monitoring/metrics/aggregate', q),
    interfaces: (q) => get('/monitoring/interfaces', q),
    interfaceEvents: (id) => get(`/monitoring/interfaces/${id}/events`),
    rules: () => get('/monitoring/rules'),
    saveRule: (rule) => (rule.id ? put(`/monitoring/rules/${rule.id}`, rule) : post('/monitoring/rules', rule)),
    removeRule: (id) => del(`/monitoring/rules/${id}`),
    anomalies: (q) => get('/monitoring/anomalies', q),
    analyze: (deviceId) => post('/monitoring/anomalies/analyze', { deviceId }),
    subscribe,
  },
  incidents: {
    alerts: (q) => get('/alerts', q),
    acknowledgeAlert: (id) => post(`/alerts/${id}/acknowledge`),
    resolveAlert: (id) => post(`/alerts/${id}/resolve`),
    incidentFromAlert: (id) => post(`/alerts/${id}/incident`),
    list: (q) => get('/incidents', q),
    get: (id) => get(`/incidents/${id}`),
    create: (req) => post('/incidents', req),
    changeStatus: (id, status, note) => post(`/incidents/${id}/status`, { status, note }),
    changeSeverity: (id, severity, reason) => post(`/incidents/${id}/severity`, { severity, reason }),
    assign: (id, assigneeId) => post(`/incidents/${id}/assign`, { assigneeId }),
    addComment: (id, body) => post(`/incidents/${id}/comments`, { body }),
  },
  analytics: {
    availability: (q) => get('/analytics/availability', q),
    uptimeSummary: (q) => get('/analytics/uptime-summary', q),
    bandwidth: (q) => get('/analytics/bandwidth', q),
    latency: (q) => get('/analytics/latency', q),
    packetLoss: (q) => get('/analytics/packet-loss', q),
    interfaceUtilization: (q) => get('/analytics/interface-utilization', q),
    deviceComparison: (q) => get('/analytics/device-comparison', q),
    incidents: (q) => get('/analytics/incidents', q),
    compare: (q) => get('/analytics/compare', q),
    reportCsv: (type, q) => request<Blob>('GET', `/reports/${type}.csv${toQueryString(q)}`, undefined, 'text/csv'),
  },
}

