import { Activity, ArrowRight, Radio, Settings2 } from 'lucide-react'
import { useMemo, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { DataTable, sortRows } from '@/components/common/DataTable'
import { StatusBadge, StatusDot } from '@/components/common/badges'
import { PageHeader } from '@/components/common/PageHeader'
import { EmptyState } from '@/components/common/states'
import { DeviceTypeIcon } from '@/components/devices/DeviceTypeIcon'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { NativeSelect } from '@/components/ui/input'
import { Skeleton } from '@/components/ui/primitives'
import { usePrefs, useRangeQuery } from '@/contexts/PreferencesContext'
import { useLiveEvents, useLiveRefresh } from '@/hooks/useLiveEvents'
import { useQuery } from '@/hooks/useQuery'
import { formatDateTime, formatMs, formatPct, formatRelative } from '@/lib/format'
import { cn } from '@/lib/utils'
import { api } from '@/services/api'
import type { DeviceMonitoringState, DeviceStatus, StreamEvent } from '@/types/api'

export default function MonitoringPage() {
  const navigate = useNavigate()
  const { live, environment } = usePrefs()
  const q = useRangeQuery()
  const refreshMs = live ? 15_000 : undefined
  const [status, setStatus] = useState<DeviceStatus | ''>('')
  const [sort, setSort] = useState('status,asc')

  const devices = useQuery(() => api.devices.list({ size: 200, environment: q.environment }), [q.environment], { refreshMs })
  const states = useQuery(() => api.monitoring.states(), [], { refreshMs })
  const transitions = useQuery(() => api.monitoring.transitions(q), [q.from, q.to, q.environment], { refreshMs })
  const rules = useQuery(() => api.monitoring.rules(), [])
  const [events, setEvents] = useState<(StreamEvent & { key: number })[]>([])
  useLiveEvents((e) => setEvents((prev) => [{ ...e, key: Date.now() + Math.random() }, ...prev].slice(0, 12)))
  useLiveRefresh(['device.status'], () => Promise.all([states.reload(), transitions.reload()]))
  useLiveRefresh(['check.completed'], () => states.reload(), { debounceMs: 3000 })

  const rows = useMemo(() => {
    const byId = new Map((states.data ?? []).map((s) => [s.deviceId, s]))
    return (devices.data?.content ?? []).flatMap((d) => {
      const s = byId.get(d.id)
      return s ? [{ device: d, state: s }] : []
    })
  }, [devices.data, states.data])
  const nameOf = (id: string) => devices.data?.content.find((d) => d.id === id)?.name ?? id.slice(0, 8)

  const order: Record<DeviceStatus, number> = { DOWN: 0, WARNING: 1, UNKNOWN: 2, UP: 3 }
  const visible = sortRows(rows.filter((r) => !status || r.state.status === status), sort, (r, k) =>
    k === 'status' ? order[r.state.status] : k === 'name' ? r.device.name : k === 'rtt' ? r.state.lastRttMs : k === 'loss' ? r.state.lastLossPct : k === 'avail' ? r.state.availabilityPct24h : k === 'fail' ? r.state.consecutiveFailures : undefined)

  const loading = devices.loading || states.loading
  const monitored = rows.filter((r) => r.device.monitoringEnabled)
  const avgRtt = avg(monitored.map((r) => r.state.lastRttMs).filter((v): v is number => v !== undefined && Number.isFinite(v)))
  const failing = monitored.filter((r) => r.state.consecutiveFailures > 0).length
  const checksPerMin = monitored.length // 60 s default interval → ~1 check / device / minute

  return (
    <>
      <PageHeader title="Monitoring" description={`Live ICMP state of every monitored device${environment !== 'ALL' ? ` · ${environment.toLowerCase()}` : ''}. Status changes only after the configured consecutive-failure threshold.`}
        actions={<Button variant="outline" asChild><Link to="/settings?tab=rules"><Settings2 />Alert rules</Link></Button>} />

      <div className="mb-4 grid grid-cols-2 gap-3 lg:grid-cols-4">
        {[
          ['Devices polled', loading ? null : String(monitored.length), 'ICMP every 60 s (default)'],
          ['Checks per minute', loading ? null : `≈ ${checksPerMin}`, 'across all collectors'],
          ['Mean RTT now', loading ? null : formatMs(avgRtt), 'reachable devices'],
          ['Failing checks', loading ? null : String(failing), failing ? 'consecutive failures in progress' : 'no failure in progress'],
        ].map(([label, value, hint], i) => (
          <Card key={label} className="px-4 py-3 animate-fade-up" style={{ animationDelay: `${i * 40}ms` }}>
            <div className="text-[11.5px] text-muted-foreground">{label}</div>
            {value === null ? <Skeleton className="mt-1.5 h-6 w-20" /> : <div className={cn('num mt-0.5 text-2xl font-semibold', label === 'Failing checks' && failing > 0 && 'text-crit')}>{value}</div>}
            <div className="text-[11px] text-muted-foreground">{hint}</div>
          </Card>
        ))}
      </div>

      <div className="grid gap-4 2xl:grid-cols-[1fr_380px]">
        <Card className="animate-fade-up">
          <CardHeader className="items-center">
            <CardTitle>Device monitoring state</CardTitle>
            <NativeSelect value={status} onChange={(e) => setStatus(e.target.value as DeviceStatus | '')} className="h-8 w-auto text-xs" aria-label="Filter by status">
              <option value="">All statuses</option><option value="DOWN">Down</option><option value="WARNING">Warning</option><option value="UP">Up</option><option value="UNKNOWN">Unknown</option>
            </NativeSelect>
          </CardHeader>
          <DataTable rows={visible} rowKey={(r) => r.device.id} loading={loading} error={devices.error ?? states.error} onRetry={() => { void devices.reload(); void states.reload() }}
            sort={sort} onSortChange={setSort} onRowClick={(r) => navigate(`/devices/${r.device.id}?tab=history`)} dense
            rowClassName={(r) => (r.state.status === 'DOWN' ? 'bg-crit/[0.035]' : undefined)}
            empty={<EmptyState title="No device in this state" />}
            columns={[
              { key: 'status', header: 'Status', sortKey: 'status', cell: (r) => <StatusBadge status={r.state.status} /> },
              { key: 'name', header: 'Device', sortKey: 'name', cell: (r) => <span className="flex items-center gap-2"><DeviceTypeIcon type={r.device.type} className="size-3.5" /><span className="font-mono text-[12.5px] font-medium">{r.device.name}</span></span> },
              { key: 'ip', header: 'IP', hideBelow: 'md', cell: (r) => <span className="num text-xs text-muted-foreground">{r.device.ipAddress}</span> },
              { key: 'rtt', header: 'RTT', sortKey: 'rtt', cell: (r) => <span className={cn('num text-xs', (r.state.lastRttMs ?? 0) > 150 && 'font-semibold text-[#b45309] dark:text-warn')}>{r.state.status === 'DOWN' ? '—' : formatMs(r.state.lastRttMs)}</span> },
              { key: 'loss', header: 'Loss', sortKey: 'loss', cell: (r) => <span className={cn('num text-xs', (r.state.lastLossPct ?? 0) >= 5 && 'font-semibold text-crit')}>{formatPct(r.state.lastLossPct, 0)}</span> },
              { key: 'avail', header: 'Availability 24 h', sortKey: 'avail', hideBelow: 'sm', cell: (r) => <AvailabilityBar value={r.state.availabilityPct24h} /> },
              { key: 'fail', header: 'Fail streak', sortKey: 'fail', hideBelow: 'lg', cell: (r) => <FailureStreak state={r.state} /> },
              { key: 'last', header: 'Last check', hideBelow: 'xl', cell: (r) => <span className="text-xs text-muted-foreground">{formatRelative(r.state.lastCheckAt)}</span> },
            ]} />
        </Card>

        <div className="space-y-4">
          <Card className="animate-fade-up" style={{ animationDelay: '80ms' }}>
            <CardHeader><CardTitle className="flex items-center gap-2"><Radio className="size-4 text-up" />Live check stream</CardTitle><Badge variant="outline" className="font-mono">SSE</Badge></CardHeader>
            <CardContent className="space-y-1">
              {events.length === 0 && <p className="py-4 text-center text-xs text-muted-foreground">Waiting for the next check result…</p>}
              {events.map((e) => e.type === 'check.completed' && (
                <div key={e.key} className="flex items-center gap-2 rounded px-1 py-1 text-[12px] animate-fade-up">
                  <StatusDot status={e.success ? 'UP' : 'DOWN'} />
                  <span className="font-mono">{nameOf(e.deviceId)}</span>
                  <span className="num ml-auto text-muted-foreground">{e.success ? formatMs(e.rttMs) : 'timeout'}</span>
                  <span className="num w-16 text-right text-[10.5px] text-muted-foreground">{new Date(e.at).toLocaleTimeString('en-GB')}</span>
                </div>
              ))}
            </CardContent>
          </Card>

          <Card className="animate-fade-up" style={{ animationDelay: '120ms' }}>
            <CardHeader><CardTitle className="flex items-center gap-2"><Activity className="size-4 text-muted-foreground" />Status transitions</CardTitle><span className="num text-xs text-muted-foreground">{transitions.data?.length ?? 0}</span></CardHeader>
            <CardContent className="max-h-80 space-y-2.5 overflow-y-auto scrollbar-thin">
              {transitions.loading ? <Skeleton className="h-32" /> : transitions.data?.length === 0 ? <p className="text-xs text-muted-foreground">No transition in the selected range.</p> : transitions.data?.slice(0, 30).map((t) => (
                <Link key={t.deviceId + t.occurredAt} to={`/devices/${t.deviceId}?tab=history`} className="flex items-start gap-2 rounded text-[12px] hover:text-primary">
                  <span className="mt-1 flex items-center gap-0.5"><StatusDot status={t.fromStatus} className="size-1.5" /><ArrowRight className="size-2.5 text-muted-foreground" /><StatusDot status={t.toStatus} className="size-1.5" /></span>
                  <span className="min-w-0 flex-1"><span className="font-mono font-medium">{t.deviceName}</span> <span className="text-muted-foreground">→ {t.toStatus}</span><span className="block truncate text-[11px] text-muted-foreground">{t.reason}</span></span>
                  <span className="num shrink-0 text-[10.5px] text-muted-foreground">{formatDateTime(t.occurredAt)}</span>
                </Link>
              ))}
            </CardContent>
          </Card>

          <Card className="animate-fade-up" style={{ animationDelay: '160ms' }}>
            <CardHeader><CardTitle>Active alert rules</CardTitle><Link to="/settings?tab=rules" className="text-xs text-primary hover:underline">Edit</Link></CardHeader>
            <CardContent className="space-y-1.5">
              {rules.data?.filter((r) => r.enabled).map((r) => (
                <div key={r.id} className="flex items-center justify-between gap-2 text-[12px]">
                  <span className="truncate">{r.name}</span>
                  <span className="num shrink-0 text-[11px] text-muted-foreground">{r.metricKey} {r.comparator === 'GT' ? '>' : r.comparator === 'GTE' ? '≥' : r.comparator === 'LT' ? '<' : '≤'} {r.threshold}{r.sustainS ? ` for ${r.sustainS / 60} min` : ''}</span>
                </div>
              ))}
            </CardContent>
          </Card>
        </div>
      </div>
    </>
  )
}

const avg = (v: number[]) => (v.length ? v.reduce((a, b) => a + b, 0) / v.length : undefined)

function AvailabilityBar({ value }: { value?: number }) {
  if (value === undefined) return <span className="text-xs text-muted-foreground">—</span>
  const color = value >= 99.5 ? 'bg-up' : value >= 98 ? 'bg-warn' : 'bg-crit'
  return (
    <span className="flex items-center gap-2">
      <span className="h-1.5 w-20 overflow-hidden rounded-full bg-muted"><span className={cn('block h-full rounded-full', color)} style={{ width: `${Math.max(2, value)}%` }} /></span>
      <span className="num text-xs">{value.toFixed(2)}%</span>
    </span>
  )
}

function FailureStreak({ state }: { state: DeviceMonitoringState }) {
  if (state.consecutiveFailures === 0) return <span className="num text-xs text-muted-foreground">0</span>
  return <span className="num text-xs font-semibold text-crit">{state.consecutiveFailures} failed</span>
}
