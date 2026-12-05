// Deterministic SIMULATED time series. Values depend only on (series key, minute), so any
// time range or resolution returns consistent numbers, and "now" keeps advancing in real time.
import type { DeviceInterface, Point, Series } from '@/types/api'
import { gaussian, noise } from './rng'
import { BOOT, type MockDevice } from './seed'

const MIN = 60_000
const HOUR = 3_600_000
const DAY = 86_400_000

export function pickStep(spanMs: number, targetPoints = 160): number {
  const steps = [MIN, 5 * MIN, 15 * MIN, 30 * MIN, HOUR, 3 * HOUR, 6 * HOUR, 12 * HOUR, DAY]
  return steps.find((s) => spanMs / s <= targetPoints) ?? DAY
}
export function resolutionOf(step: number): Series['resolution'] {
  return step <= MIN ? 'raw' : step <= 5 * MIN ? '5m' : '1h'
}
export function timeline(fromMs: number, toMs: number, step: number): number[] {
  const end = Math.min(toMs, Date.now())
  const out: number[] = []
  for (let t = Math.ceil(fromMs / step) * step; t <= end; t += step) out.push(t)
  return out
}

/** Business-hours shape in [0,1], peaking early afternoon (local time). */
function diurnal(t: number): number {
  const d = new Date(t)
  const h = d.getHours() + d.getMinutes() / 60
  const weekend = d.getDay() === 0 || d.getDay() === 6 ? 0.35 : 1
  return h < 7 || h > 20 ? 0.05 : Math.max(0.05, Math.sin((Math.PI * (h - 7)) / 13)) * weekend
}

const minute = (t: number) => Math.floor(t / MIN)
const clamp = (v: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, v))

/** Short historical outages so availability is realistic (99.x%) rather than flat 100%. */
function inHistoricalOutage(d: MockDevice, t: number): boolean {
  if (d.environment === 'LAB' && !d.profile.downSince) return false
  const day = Math.floor(t / DAY)
  if (noise(`${d.id}:outage`, day) > 0.12) return false
  const start = day * DAY + Math.floor(noise(`${d.id}:outage-start`, day) * 20 + 2) * HOUR
  const len = (4 + Math.floor(noise(`${d.id}:outage-len`, day) * 22)) * MIN
  return t >= start && t < start + len && t < BOOT - 2 * HOUR
}

export function reachable(d: MockDevice, t: number): boolean {
  if (!d.monitoringEnabled) return false
  if (d.profile.downSince && t >= d.profile.downSince) return false
  return !inHistoricalOutage(d, t)
}

const DEGRADED_SINCE = { latency: BOOT - 190 * MIN, loss: BOOT - 95 * MIN }

export function deviceValue(d: MockDevice, key: string, t: number): number | null {
  if (t < Date.parse(d.createdAt)) return null
  const m = minute(t)
  const up = reachable(d, t)
  const p = d.profile
  switch (key) {
    case 'icmp.reachable':
      return up ? 1 : 0
    case 'icmp.rtt_avg_ms':
    case 'icmp.rtt_max_ms': {
      if (!up) return null
      let base = p.rttBase
      if (p.degraded === 'latency') base = t >= DEGRADED_SINCE.latency ? p.rttBase : 3.1
      const v = base * (1 + 0.12 * gaussian(`${d.id}:rtt`, m) + 0.25 * diurnal(t))
      return Math.max(0.05, key === 'icmp.rtt_max_ms' ? v * (1.4 + noise(`${d.id}:rttmax`, m)) : v)
    }
    case 'icmp.loss_pct': {
      if (!up) return 100
      if (p.degraded === 'loss' && t >= DEGRADED_SINCE.loss) return clamp(p.lossBase + 3.5 * gaussian(`${d.id}:loss`, m), 2, 30)
      return noise(`${d.id}:loss`, m) < 0.015 ? 25 : 0
    }
    case 'cpu.util_pct': {
      if (!up || !p.snmp) return null
      if (d.name === 'srv-db-01' && t >= BOOT - 210 * MIN && t <= BOOT - 160 * MIN) return clamp(92 + 2 * gaussian(`${d.id}:cpu`, m), 85, 99)
      return clamp(p.cpuBase + 14 * diurnal(t) + 4 * gaussian(`${d.id}:cpu`, m), 1, 99)
    }
    case 'mem.util_pct': {
      if (!up || !p.snmp) return null
      const drift = 4 * Math.sin((2 * Math.PI * t) / (7 * DAY) + p.memBase)
      return clamp(p.memBase + drift + 1.5 * gaussian(`${d.id}:mem`, m), 5, 99)
    }
    default:
      return null
  }
}

export function interfaceValue(d: MockDevice, i: DeviceInterface, key: string, t: number): number | null {
  if (t < Date.parse(d.createdAt) || !reachable(d, t) || i.operStatus !== 'UP' || !i.speedBps) return null
  const m = minute(t)
  const base = 0.02 + noise(`${i.id}:util`, 0) * (i.name.startsWith('Te') || i.name === 'internal' || i.name.startsWith('wan') ? 0.38 : 0.22)
  let inBps = i.speedBps * base * (0.25 + 0.75 * diurnal(t)) * (1 + 0.18 * gaussian(`${i.id}:in`, m))
  if (d.name === 'sw-core-01' && i.name === 'Te1/1/1' && t >= BOOT - 26 * HOUR && t <= BOOT - 25 * HOUR) inBps = 7.8e8 + 4e7 * gaussian(`${i.id}:spike`, m)
  inBps = clamp(inBps, 0, i.speedBps * 0.98)
  const outBps = clamp(inBps * (0.45 + 0.3 * noise(`${i.id}:ratio`, 0)) * (1 + 0.12 * gaussian(`${i.id}:out`, m)), 0, i.speedBps * 0.98)
  switch (key) {
    case 'if.in_bps': return inBps
    case 'if.out_bps': return outBps
    case 'if.util_in_pct': return (inBps / i.speedBps) * 100
    case 'if.util_out_pct': return (outBps / i.speedBps) * 100
    case 'if.in_errors': {
      if (d.name === 'sw-access-02' && i.name === 'Gi1/0/5' && t >= BOOT - 52 * MIN) return clamp(28 + 8 * gaussian(`${i.id}:err`, m), 5, 60)
      return noise(`${i.id}:err`, m) < 0.01 ? 1 + Math.floor(noise(`${i.id}:errn`, m) * 4) : 0
    }
    case 'if.out_errors': return 0
    case 'if.in_discards': return noise(`${i.id}:disc`, m) < 0.03 ? Math.floor(noise(`${i.id}:discn`, m) * 12) : 0
    case 'if.out_discards': return inBps / i.speedBps > 0.6 ? Math.floor(noise(`${i.id}:odisc`, m) * 30) : 0
    default: return null
  }
}

/** Mean of the series over each step bucket (sampled each minute up to 15 samples). */
export function bucketMean(fn: (t: number) => number | null, start: number, step: number): number | null {
  const samples = Math.min(15, Math.max(1, Math.round(step / MIN)))
  const stride = step / samples
  let sum = 0
  let n = 0
  for (let k = 0; k < samples; k++) {
    const t = start - step + (k + 1) * stride
    if (t > Date.now()) break
    const v = fn(t)
    if (v !== null) { sum += v; n++ }
  }
  return n ? sum / n : null
}

export function buildPoints(fn: (t: number) => number | null, fromMs: number, toMs: number, step: number): Point[] {
  return timeline(fromMs, toMs, step).map((t) => {
    const v = step <= MIN ? fn(t) : bucketMean(fn, t, step)
    return { ts: new Date(t).toISOString(), value: v === null ? null : round(v) }
  })
}

export function round(v: number): number {
  const a = Math.abs(v)
  return a >= 1000 ? Math.round(v) : a >= 10 ? Math.round(v * 10) / 10 : Math.round(v * 1000) / 1000
}

/** Availability of a device over a range, sampled every `step` (default 5 min). */
export function availability(d: MockDevice, fromMs: number, toMs: number, step = 5 * MIN) {
  const ts = timeline(Math.max(fromMs, Date.parse(d.createdAt)), toMs, step)
  if (!ts.length) return { pct: 100, downtimeMinutes: 0, outages: 0 }
  let up = 0
  let outages = 0
  let prev = true
  for (const t of ts) {
    const r = reachable(d, t)
    if (r) up++
    if (!r && prev) outages++
    prev = r
  }
  return { pct: (up / ts.length) * 100, downtimeMinutes: ((ts.length - up) * step) / MIN, outages }
}

export const METRIC_UNITS: Record<string, string> = {
  'icmp.reachable': 'bool', 'icmp.rtt_avg_ms': 'ms', 'icmp.rtt_max_ms': 'ms', 'icmp.loss_pct': '%',
  'cpu.util_pct': '%', 'mem.util_pct': '%', 'if.in_bps': 'bps', 'if.out_bps': 'bps',
  'if.util_in_pct': '%', 'if.util_out_pct': '%', 'if.in_errors': 'err/s', 'if.out_errors': 'err/s',
  'if.in_discards': 'pkt/s', 'if.out_discards': 'pkt/s', 'availability_pct': '%',
}
