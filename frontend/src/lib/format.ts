import type { DeviceType, Instant } from '@/types/api'

const nf = (digits: number) => new Intl.NumberFormat('en-US', { maximumFractionDigits: digits, minimumFractionDigits: 0 })

export function formatNumber(v: number | null | undefined, digits = 1): string {
  if (v === null || v === undefined || Number.isNaN(v)) return '—'
  return nf(digits).format(v)
}

export function formatPct(v: number | null | undefined, digits = 1): string {
  if (v === null || v === undefined || Number.isNaN(v)) return '—'
  return `${v.toFixed(digits)}%`
}

export function formatMs(v: number | null | undefined): string {
  if (v === null || v === undefined || Number.isNaN(v)) return '—'
  if (v < 1) return `${v.toFixed(2)} ms`
  if (v < 100) return `${v.toFixed(1)} ms`
  return `${Math.round(v)} ms`
}

const BPS_UNITS = ['bps', 'Kbps', 'Mbps', 'Gbps', 'Tbps']
export function formatBps(v: number | null | undefined, digits = 1): string {
  if (v === null || v === undefined || Number.isNaN(v)) return '—'
  let i = 0
  let n = Math.abs(v)
  while (n >= 1000 && i < BPS_UNITS.length - 1) { n /= 1000; i++ }
  return `${n.toFixed(n >= 100 || i === 0 ? 0 : digits)} ${BPS_UNITS[i]}`
}

export function formatSpeed(bps: number | null | undefined): string {
  if (!bps) return '—'
  return formatBps(bps, 0).replace('bps', 'b/s')
}

export function formatDuration(totalSeconds: number | null | undefined): string {
  if (totalSeconds === null || totalSeconds === undefined) return '—'
  const s = Math.max(0, Math.floor(totalSeconds))
  const d = Math.floor(s / 86400)
  const h = Math.floor((s % 86400) / 3600)
  const m = Math.floor((s % 3600) / 60)
  if (d > 0) return `${d}d ${h}h`
  if (h > 0) return `${h}h ${m}m`
  if (m > 0) return `${m}m ${s % 60}s`
  return `${s}s`
}

const rtf = new Intl.RelativeTimeFormat('en', { numeric: 'auto' })
export function formatRelative(ts: Instant | undefined | null, now = Date.now()): string {
  if (!ts) return '—'
  const diff = (new Date(ts).getTime() - now) / 1000
  const abs = Math.abs(diff)
  if (abs < 45) return 'just now'
  if (abs < 3600) return rtf.format(Math.round(diff / 60), 'minute')
  if (abs < 86400) return rtf.format(Math.round(diff / 3600), 'hour')
  return rtf.format(Math.round(diff / 86400), 'day')
}

const dtf = new Intl.DateTimeFormat('en-GB', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' })
const dtfFull = new Intl.DateTimeFormat('en-GB', { day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit' })
export function formatDateTime(ts: Instant | undefined | null, full = false): string {
  if (!ts) return '—'
  return (full ? dtfFull : dtf).format(new Date(ts))
}

export function formatAxisTime(ts: string, spanMs: number): string {
  const d = new Date(ts)
  if (spanMs <= 2 * 86400_000) return d.toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit' })
  return d.toLocaleDateString('en-GB', { day: '2-digit', month: 'short' })
}

export const DEVICE_TYPE_LABEL: Record<DeviceType, string> = {
  ROUTER: 'Router',
  SWITCH: 'Switch',
  FIREWALL: 'Firewall',
  SERVER: 'Server',
  ACCESS_POINT: 'Access point',
  LINUX_HOST: 'Linux host',
  VIRTUAL_MACHINE: 'Virtual machine',
}

export function incidentRef(n: number): string {
  return `INC-${String(n).padStart(6, '0')}`
}

export function titleCase(s: string): string {
  return s.replace(/_/g, ' ').toLowerCase().replace(/^\w/, (c) => c.toUpperCase())
}
