import { Download, GitCompareArrows } from 'lucide-react'
import { useMemo, useState } from 'react'
import { useSearchParams } from 'react-router'
import { toast } from 'sonner'
import { DevicePicker, downloadCsv } from '@/components/analytics/DevicePicker'
import { BarsChart, ChartCard, TimeSeriesChart } from '@/components/charts/charts'
import { DataTable, sortRows } from '@/components/common/DataTable'
import { SEVERITY_COLOR, seriesSource } from '@/components/common/badges'
import { PageHeader } from '@/components/common/PageHeader'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { NativeSelect } from '@/components/ui/input'
import { Skeleton, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/primitives'
import { useRangeQuery } from '@/contexts/PreferencesContext'
import { useQuery } from '@/hooks/useQuery'
import { DEVICE_TYPE_LABEL, formatBps, formatDateTime, formatMs, formatPct } from '@/lib/format'
import { cn } from '@/lib/utils'
import { api } from '@/services/api'
import { errorMessage } from '@/services/errors'
import { SEVERITIES, type ReportType } from '@/types/api'

export default function AnalyticsPage() {
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') ?? 'availability'
  const range = useRangeQuery()
  const [deviceIds, setDeviceIds] = useState<string[]>([])
  const q = useMemo(() => ({ ...range, deviceIds: deviceIds.length ? deviceIds : undefined }), [range, deviceIds])
  const deps = [q.from, q.to, q.environment, deviceIds.join()]

  async function exportCsv(type: ReportType) {
    try { await downloadCsv(await api.analytics.reportCsv(type, q), `netguardian-${type}-${q.from.slice(0, 10)}_${q.to.slice(0, 10)}.csv`); toast.success('CSV exported') } catch (e) { toast.error('Export failed', { description: errorMessage(e) }) }
  }

  return (
    <>
      <PageHeader title="Network analytics" description={<>Historical analysis from {formatDateTime(q.from)} to {formatDateTime(q.to)} — change the period with the time range selector.</>}
        actions={<DevicePicker value={deviceIds} onChange={setDeviceIds} />} />
      <Tabs value={tab} onValueChange={(t) => setParams({ tab: t }, { replace: true })}>
        <TabsList>
          <TabsTrigger value="availability">Availability</TabsTrigger>
          <TabsTrigger value="performance">Latency & loss</TabsTrigger>
          <TabsTrigger value="bandwidth">Bandwidth</TabsTrigger>
          <TabsTrigger value="incidents">Incidents & MTTR</TabsTrigger>
          <TabsTrigger value="compare"><GitCompareArrows />Compare periods</TabsTrigger>
        </TabsList>
        <TabsContent value="availability"><AvailabilityTab q={q} deps={deps} onExport={() => exportCsv('availability')} /></TabsContent>
        <TabsContent value="performance"><PerformanceTab q={q} deps={deps} onExport={exportCsv} /></TabsContent>
        <TabsContent value="bandwidth"><BandwidthTab q={q} deps={deps} onExport={exportCsv} /></TabsContent>
        <TabsContent value="incidents"><IncidentsTab q={q} deps={deps} onExport={() => exportCsv('incidents')} /></TabsContent>
        <TabsContent value="compare"><CompareTab range={range} /></TabsContent>
      </Tabs>
    </>
  )
}

type Q = ReturnType<typeof useRangeQuery> & { deviceIds?: string[] }
const ExportButton = ({ onClick }: { onClick: () => void }) => <Button variant="outline" size="sm" onClick={onClick}><Download />CSV</Button>

function Stat({ label, value, tone }: { label: string; value?: string; tone?: 'good' | 'warn' | 'crit' }) {
  return (
    <Card className="px-4 py-3">
      <div className="text-[11.5px] text-muted-foreground">{label}</div>
      {value === undefined ? <Skeleton className="mt-1.5 h-6 w-20" /> : <div className={cn('num mt-0.5 text-2xl font-semibold', tone === 'good' && 'text-up', tone === 'warn' && 'text-[#b45309] dark:text-warn', tone === 'crit' && 'text-crit')}>{value}</div>}
    </Card>
  )
}

function AvailabilityTab({ q, deps, onExport }: { q: Q; deps: unknown[]; onExport: () => void }) {
  const summary = useQuery(() => api.analytics.uptimeSummary(q), deps)
  const rows = useQuery(() => api.analytics.availability(q), deps)
  const [sort, setSort] = useState('availabilityPct,asc')
  const s = summary.data
  return (
    <div className="space-y-4">
      <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <Stat label="Network availability" value={s && formatPct(s.networkAvailabilityPct, 3)} tone={s ? (s.networkAvailabilityPct >= 99.5 ? 'good' : s.networkAvailabilityPct >= 98 ? 'warn' : 'crit') : undefined} />
        <Stat label="Total downtime" value={s && `${Math.round(s.totalDowntimeMinutes).toLocaleString('en')} min`} />
        <Stat label="Outages" value={s && String(s.outages)} />
        <Stat label="Devices below 99.5%" value={rows.data && String(rows.data.filter((r) => r.availabilityPct < 99.5).length)} />
      </div>
      <ChartCard title="Network uptime" description="Mean device availability per interval" source={api.mode === 'mock' ? 'SIMULATED' : undefined} loading={summary.loading} error={summary.error} empty={!s?.series.length}>
        {s && <TimeSeriesChart series={[{ metricKey: 'availability_pct', unit: '%', source: api.mode === 'mock' ? 'SIMULATED' : 'REAL', resolution: '1h', deviceId: 'network', points: s.series }]} labels={['Availability']} format={(v) => formatPct(v, 2)} yDomain={['dataMin', 100]} thresholds={[{ value: 99.5, label: 'SLO 99.5%' }]} />}
      </ChartCard>
      <Card>
        <div className="flex items-center justify-between border-b border-border px-4 py-3"><span className="text-[13px] font-semibold">Device availability report</span><ExportButton onClick={onExport} /></div>
        <DataTable rows={rows.data && sortRows(rows.data, sort, (r, k) => (r as unknown as Record<string, unknown>)[k])} rowKey={(r) => r.deviceId} loading={rows.loading} error={rows.error} onRetry={rows.reload} sort={sort} onSortChange={setSort} dense
          columns={[
            { key: 'name', header: 'Device', sortKey: 'deviceName', cell: (r) => <span className="font-mono text-[12.5px] font-medium">{r.deviceName}</span> },
            { key: 'type', header: 'Type', hideBelow: 'md', cell: (r) => <span className="text-xs text-muted-foreground">{DEVICE_TYPE_LABEL[r.type]}</span> },
            { key: 'avail', header: 'Availability', sortKey: 'availabilityPct', cell: (r) => <span className={cn('num text-xs font-semibold', r.availabilityPct < 98 ? 'text-crit' : r.availabilityPct < 99.5 ? 'text-[#b45309] dark:text-warn' : '')}>{formatPct(r.availabilityPct, 3)}</span> },
            { key: 'down', header: 'Downtime', sortKey: 'downtimeMinutes', cell: (r) => <span className="num text-xs">{r.downtimeMinutes} min</span> },
            { key: 'out', header: 'Outages', sortKey: 'outages', cell: (r) => <span className="num text-xs">{r.outages}</span> },
            { key: 'rtt', header: 'Avg RTT', sortKey: 'avgRttMs', hideBelow: 'sm', cell: (r) => <span className="num text-xs">{formatMs(r.avgRttMs)}</span> },
            { key: 'loss', header: 'Avg loss', sortKey: 'avgLossPct', hideBelow: 'sm', cell: (r) => <span className="num text-xs">{formatPct(r.avgLossPct, 2)}</span> },
          ]} />
      </Card>
    </div>
  )
}

function PerformanceTab({ q, deps, onExport }: { q: Q; deps: unknown[]; onExport: (t: ReportType) => void }) {
  const lat = useQuery(() => api.analytics.latency(q), deps)
  const loss = useQuery(() => api.analytics.packetLoss(q), deps)
  const cmp = useQuery(() => api.analytics.deviceComparison(q), deps)
  const keys = [['icmp.rtt_avg_ms', 'RTT', formatMs], ['icmp.loss_pct', 'Loss', (v: number) => formatPct(v, 2)], ['cpu.util_pct', 'CPU', (v: number) => formatPct(v, 0)], ['mem.util_pct', 'Memory', (v: number) => formatPct(v, 0)]] as const
  return (
    <div className="space-y-4">
      <div className="grid gap-4 xl:grid-cols-2">
        <ChartCard title="Latency evolution" description="ICMP average RTT per device" source={seriesSource(lat.data)} loading={lat.loading} error={lat.error} empty={!lat.data?.length} actions={<ExportButton onClick={() => onExport('latency')} />} height={260}>
          {lat.data && <TimeSeriesChart kind="line" series={lat.data} format={(v) => formatMs(v)} />}
        </ChartCard>
        <ChartCard title="Packet loss history" description="Percentage of lost ICMP probes" source={seriesSource(loss.data)} loading={loss.loading} error={loss.error} empty={!loss.data?.length} actions={<ExportButton onClick={() => onExport('packet-loss')} />} height={260}>
          {loss.data && <TimeSeriesChart kind="line" series={loss.data} format={(v) => formatPct(v, 1)} thresholds={[{ value: 5, label: '5% rule', color: 'var(--status-critical)' }]} />}
        </ChartCard>
      </div>
      <Card>
        <div className="border-b border-border px-4 py-3"><span className="text-[13px] font-semibold">Device performance comparison</span><span className="ml-2 text-xs text-muted-foreground">avg · p95 · max over the range</span></div>
        <DataTable rows={cmp.data} rowKey={(r) => r.deviceId} loading={cmp.loading} error={cmp.error} dense
          columns={[
            { key: 'name', header: 'Device', cell: (r) => <span className="font-mono text-[12.5px] font-medium">{r.name}</span> },
            ...keys.map(([k, label, f]) => ({
              key: k, header: label, cell: (r: { metrics: Record<string, { avg: number; p95: number; max: number }> }) => {
                const m = r.metrics[k]
                return m ? <span className="num text-xs">{f(m.avg)} <span className="text-muted-foreground">· {f(m.p95)} · {f(m.max)}</span></span> : '—'
              },
            })),
          ]} />
      </Card>
    </div>
  )
}

function BandwidthTab({ q, deps, onExport }: { q: Q; deps: unknown[]; onExport: (t: ReportType) => void }) {
  const bw = useQuery(() => api.analytics.bandwidth(q), deps)
  const util = useQuery(() => api.analytics.interfaceUtilization(q), deps)
  const inbound = bw.data?.filter((s) => s.metricKey === 'if.in_bps') ?? []
  return (
    <div className="space-y-4">
      <ChartCard title="Bandwidth consumption trends" description="Inbound throughput summed over each device's interfaces" source={seriesSource(bw.data)} loading={bw.loading} error={bw.error} empty={!inbound.length} actions={<ExportButton onClick={() => onExport('bandwidth')} />} height={280}>
        <TimeSeriesChart kind="line" series={inbound} format={(v) => formatBps(v)} />
      </ChartCard>
      <div className="grid gap-4 xl:grid-cols-2">
        <ChartCard title="Top interface utilization" description="95th percentile of inbound utilization" loading={util.loading} error={util.error} empty={!util.data?.length} height={320}>
          {util.data && <BarsChart layout="vertical" data={util.data.slice(0, 10).map((r) => ({ name: `${r.deviceName} ${r.name}`, p95: r.p95Pct, avg: r.avgPct }))} xKey="name" bars={[{ key: 'avg', label: 'Average', color: 'var(--chart-2)' }, { key: 'p95', label: 'p95', color: 'var(--chart-1)' }]} format={(v) => `${Math.round(v)}%`} />}
        </ChartCard>
        <Card>
          <div className="flex items-center justify-between border-b border-border px-4 py-3"><span className="text-[13px] font-semibold">Interface utilization</span><ExportButton onClick={() => onExport('interfaces')} /></div>
          <DataTable rows={util.data} rowKey={(r) => r.interfaceId} loading={util.loading} error={util.error} dense
            columns={[
              { key: 'if', header: 'Interface', cell: (r) => <span className="font-mono text-xs"><b className="font-medium">{r.name}</b> <span className="text-muted-foreground">{r.deviceName}</span></span> },
              { key: 'avg', header: 'Avg', cell: (r) => <span className="num text-xs">{formatPct(r.avgPct)}</span> },
              { key: 'p95', header: 'p95', cell: (r) => <span className={cn('num text-xs', r.p95Pct >= 85 && 'font-semibold text-crit')}>{formatPct(r.p95Pct)}</span> },
              { key: 'max', header: 'Max', cell: (r) => <span className="num text-xs">{formatPct(r.maxPct)}</span> },
            ]} />
        </Card>
      </div>
    </div>
  )
}

function IncidentsTab({ q, deps, onExport }: { q: Q; deps: unknown[]; onExport: () => void }) {
  const a = useQuery(() => api.analytics.incidents(q), deps)
  const d = a.data
  const total = d ? Object.values(d.bySeverity).reduce((x, y) => x + y, 0) : undefined
  return (
    <div className="space-y-4">
      <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <Stat label="Incidents opened" value={total !== undefined ? String(total) : undefined} />
        <Stat label="MTTR (mean time to resolve)" value={d && (d.mttrMinutes ? `${d.mttrMinutes} min` : 'n/a')} />
        <Stat label="MTTA (mean time to acknowledge)" value={d && (d.mttaMinutes ? `${d.mttaMinutes} min` : 'n/a')} />
        <Stat label="Critical + high" value={d && String(d.bySeverity.CRITICAL + d.bySeverity.HIGH)} tone={d && d.bySeverity.CRITICAL ? 'crit' : undefined} />
      </div>
      <div className="grid gap-4 xl:grid-cols-3">
        <ChartCard className="xl:col-span-2" title="Incident frequency" description="Incidents opened per day" loading={a.loading} error={a.error} empty={!d?.frequency.length} actions={<ExportButton onClick={onExport} />}>
          {d && <BarsChart data={d.frequency.map((p) => ({ day: new Date(p.ts).toLocaleDateString('en-GB', { day: '2-digit', month: 'short' }), count: p.value }))} xKey="day" bars={[{ key: 'count', label: 'Incidents', color: 'var(--chart-1)' }]} format={(v) => String(Math.round(v))} />}
        </ChartCard>
        <ChartCard title="By severity" loading={a.loading} error={a.error} empty={!total}>
          {d && <BarsChart layout="vertical" data={SEVERITIES.map((s) => ({ name: s.toLowerCase(), count: d.bySeverity[s], fill: SEVERITY_COLOR[s] }))} xKey="name" bars={[{ key: 'count', label: 'Incidents', color: 'var(--chart-3)' }]} format={(v) => String(Math.round(v))} />}
        </ChartCard>
      </div>
      <Card>
        <div className="border-b border-border px-4 py-3 text-[13px] font-semibold">Most affected devices</div>
        <DataTable rows={d?.byDevice} rowKey={(r) => r.deviceName} loading={a.loading} dense
          columns={[{ key: 'd', header: 'Device', cell: (r) => <span className="font-mono text-[12.5px]">{r.deviceName}</span> }, { key: 'c', header: 'Incidents', cell: (r) => <span className="num text-xs">{r.count}</span> }]} />
      </Card>
    </div>
  )
}

const COMPARE_METRICS = [
  ['availability_pct', 'Network availability', (v: number) => formatPct(v, 2)],
  ['icmp.rtt_avg_ms', 'Average latency', (v: number) => formatMs(v)],
  ['icmp.loss_pct', 'Average packet loss', (v: number) => formatPct(v, 2)],
  ['cpu.util_pct', 'Average CPU', (v: number) => formatPct(v, 1)],
  ['if.in_bps', 'WAN inbound traffic', (v: number) => formatBps(v)],
] as const

function CompareTab({ range }: { range: { from: string; to: string } }) {
  const [metric, setMetric] = useState<string>('icmp.rtt_avg_ms')
  const span = Date.parse(range.to) - Date.parse(range.from)
  const prev = { compareFrom: new Date(Date.parse(range.from) - span).toISOString(), compareTo: range.from }
  const c = useQuery(() => api.analytics.compare({ metric, ...range, ...prev }), [metric, range.from, range.to])
  const fmt = COMPARE_METRICS.find((m) => m[0] === metric)?.[2] ?? ((v: number) => String(v))
  const aligned = useMemo(() => {
    if (!c.data) return null
    const prevPts = c.data.previous.points
    return [
      c.data.current,
      { ...c.data.previous, points: c.data.current.points.map((p, i) => ({ ts: p.ts, value: prevPts[i]?.value ?? null })) },
    ]
  }, [c.data])
  const better = metric === 'availability_pct' ? (c.data?.deltaPct ?? 0) >= 0 : (c.data?.deltaPct ?? 0) <= 0
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center gap-3">
        <NativeSelect value={metric} onChange={(e) => setMetric(e.target.value)} className="w-auto" aria-label="Metric to compare">
          {COMPARE_METRICS.map(([k, label]) => <option key={k} value={k}>{label}</option>)}
        </NativeSelect>
        <span className="text-xs text-muted-foreground">Current period vs the previous period of the same length ({formatDateTime(prev.compareFrom)} → {formatDateTime(prev.compareTo)})</span>
        {c.data && <span className={cn('num ml-auto rounded-md px-2 py-1 text-sm font-semibold', better ? 'bg-up/10 text-up' : 'bg-crit/10 text-crit')}>{c.data.deltaPct > 0 ? '+' : ''}{c.data.deltaPct.toFixed(1)}%</span>}
      </div>
      <ChartCard title="Period comparison" description="Previous period shifted onto the current time axis" source={seriesSource(c.data && [c.data.current, c.data.previous])} loading={c.loading} error={c.error} empty={!aligned} height={300}>
        {aligned && <TimeSeriesChart kind="line" series={aligned} labels={['Current period', 'Previous period']} format={fmt} colors={['var(--chart-1)', '#94a3b8']} />}
      </ChartCard>
    </div>
  )
}
