import { BrainCircuit, Info, Loader2, Sparkles } from 'lucide-react'
import { useMemo, useState } from 'react'
import { Link } from 'react-router'
import { Area, ComposedChart, CartesianGrid, Line, ReferenceArea, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { toast } from 'sonner'
import { ChartCard } from '@/components/charts/charts'
import { DataTable } from '@/components/common/DataTable'
import { DataSourceBadge, SeverityBadge } from '@/components/common/badges'
import { KeyValue, PageHeader } from '@/components/common/PageHeader'
import { EmptyState } from '@/components/common/states'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { NativeSelect } from '@/components/ui/input'
import { usePermissions } from '@/contexts/AuthContext'
import { usePrefs, useRangeQuery } from '@/contexts/PreferencesContext'
import { useQuery } from '@/hooks/useQuery'
import { useScrollIntoViewOnChange } from '@/hooks/useScrollIntoView'
import { formatAxisTime, formatBps, formatDateTime, formatRelative, titleCase } from '@/lib/format'
import { cn } from '@/lib/utils'
import { api } from '@/services/api'
import { errorMessage } from '@/services/errors'
import { SEVERITIES, type Anomaly, type AnomalyMethod, type Severity } from '@/types/api'
import { useLiveRefresh } from '@/hooks/useLiveEvents'

const METHOD_LABEL: Record<AnomalyMethod, string> = {
  ISOLATION_FOREST: 'Isolation Forest', ZSCORE: 'Z-score', EWMA: 'EWMA band', THRESHOLD: 'Static threshold', AVAILABILITY_CHANGE: 'Availability change',
}
const fmtMetric = (key: string, v?: number) => (v === undefined ? '—' : key.endsWith('_bps') ? formatBps(v) : key.endsWith('_ms') ? `${v.toFixed(1)} ms` : key.endsWith('_pct') ? `${v.toFixed(1)}%` : String(Math.round(v * 100) / 100))

export default function AnomaliesPage() {
  const q = useRangeQuery()
  const { live } = usePrefs()
  const { canManageDevices } = usePermissions()
  const [status, setStatus] = useState<'ACTIVE' | 'CLEARED' | ''>('')
  const [severity, setSeverity] = useState<Severity | ''>('')
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [analyzing, setAnalyzing] = useState(false)
  const list = useQuery(() => api.monitoring.anomalies({ ...q, status: status || undefined, severity: severity || undefined }), [q.from, q.to, q.environment, status, severity], { refreshMs: live ? 60_000 : undefined })
  useLiveRefresh(['anomaly.detected'], () => list.reload())

  const rows = list.data?.content ?? []
  const selected = rows.find((a) => a.id === selectedId) ?? rows[0]
  const active = rows.filter((a) => a.status === 'ACTIVE').length
  const detailRef = useScrollIntoViewOnChange<HTMLDivElement>(selectedId)
  const byMethod = useMemo(() => Object.entries(rows.reduce<Record<string, number>>((m, a) => ({ ...m, [a.method]: (m[a.method] ?? 0) + 1 }), {})), [rows])

  async function analyze() {
    setAnalyzing(true)
    try {
      const res = await api.monitoring.analyze()
      toast.success('Analysis complete', { description: `${res.length} ongoing anomal${res.length === 1 ? 'y' : 'ies'} confirmed — existing entries updated, no duplicate created.` })
      void list.reload()
    } catch (e) { toast.error('Analysis failed', { description: errorMessage(e) }) } finally { setAnalyzing(false) }
  }

  return (
    <>
      <PageHeader title="Anomaly detection" description="Statistical and machine-learning detection on collected metrics (z-score, EWMA bands, Isolation Forest)."
        actions={canManageDevices && <Button onClick={analyze} disabled={analyzing}>{analyzing ? <Loader2 className="animate-spin" /> : <Sparkles />}Run analysis now</Button>} />

      <div className="mb-4 flex items-start gap-3 rounded-lg border border-border bg-card px-4 py-3 text-[12.5px] animate-fade-up">
        <Info className="mt-0.5 size-4 shrink-0 text-primary" />
        <p className="text-muted-foreground"><span className="font-medium text-foreground">An anomaly is not an incident.</span> It is unusual behaviour relative to the device's own baseline. An ongoing anomaly is updated in place (same fingerprint) and may raise an alert; operators decide whether it becomes an incident.</p>
      </div>

      <div className="mb-4 grid grid-cols-2 gap-3 lg:grid-cols-4">
        <Card className="px-4 py-3"><div className="text-[11.5px] text-muted-foreground">Active anomalies</div><div className={cn('num text-2xl font-semibold', active > 0 && 'text-high')}>{list.loading ? '…' : active}</div></Card>
        <Card className="px-4 py-3"><div className="text-[11.5px] text-muted-foreground">Detected in range</div><div className="num text-2xl font-semibold">{list.loading ? '…' : rows.length}</div></Card>
        <Card className="col-span-2 px-4 py-3">
          <div className="text-[11.5px] text-muted-foreground">By detection method</div>
          <div className="mt-1.5 flex flex-wrap gap-1.5">{byMethod.length === 0 ? <span className="text-xs text-muted-foreground">—</span> : byMethod.map(([m, n]) => <Badge key={m} variant="outline" className="font-mono">{METHOD_LABEL[m as AnomalyMethod]} · {n}</Badge>)}</div>
        </Card>
      </div>

      <div className="grid gap-4 2xl:grid-cols-[minmax(0,1.1fr)_minmax(0,1fr)]">
        <Card className="animate-fade-up">
          <div className="flex flex-wrap items-center gap-2 border-b border-border p-3">
            <NativeSelect value={status} onChange={(e) => setStatus(e.target.value as typeof status)} className="w-auto" aria-label="Status">
              <option value="">Active & cleared</option><option value="ACTIVE">Active</option><option value="CLEARED">Cleared</option>
            </NativeSelect>
            <NativeSelect value={severity} onChange={(e) => setSeverity(e.target.value as Severity | '')} className="w-auto" aria-label="Severity">
              <option value="">All severities</option>{SEVERITIES.map((s) => <option key={s} value={s}>{titleCase(s)}</option>)}
            </NativeSelect>
          </div>
          <DataTable rows={rows} rowKey={(a) => a.id} loading={list.loading} error={list.error} onRetry={list.reload} onRowClick={(a) => setSelectedId(a.id)}
            rowClassName={(a) => (a.id === selected?.id ? 'bg-accent/70' : undefined)}
            empty={<EmptyState icon={BrainCircuit} title="No anomaly" description="Nothing unusual detected in this range." />}
            columns={[
              { key: 'sev', header: 'Severity', cell: (a) => <SeverityBadge severity={a.severity} /> },
              { key: 'dev', header: 'Device / metric', cell: (a) => <span><span className="font-mono text-[12.5px] font-medium">{a.deviceName}</span><span className="block font-mono text-[11px] text-muted-foreground">{a.metricKey}</span></span> },
              { key: 'obs', header: 'Observed vs expected', cell: (a) => <span className="num text-xs"><b className="font-semibold">{fmtMetric(a.metricKey, a.observedValue)}</b><span className="block text-muted-foreground">{fmtMetric(a.metricKey, a.expectedLow)} – {fmtMetric(a.metricKey, a.expectedHigh)}</span></span> },
              { key: 'score', header: 'Score', hideBelow: 'md', cell: (a) => <ScoreBar score={a.score} /> },
              { key: 'method', header: 'Method', hideBelow: 'lg', cell: (a) => <span className="text-xs">{METHOD_LABEL[a.method]}</span> },
              { key: 'status', header: 'State', cell: (a) => <Badge variant={a.status === 'ACTIVE' ? 'high' : 'outline'} className="font-mono text-[10.5px]">{a.status}</Badge> },
              { key: 'last', header: 'Last seen', hideBelow: 'sm', cell: (a) => <span className="text-xs text-muted-foreground">{formatRelative(a.lastDetectedAt)}</span> },
            ]} />
        </Card>
        <div ref={detailRef} className="scroll-mt-4">{selected ? <AnomalyDetail a={selected} /> : !list.loading && <Card><EmptyState title="Select an anomaly" /></Card>}</div>
      </div>
    </>
  )
}

function ScoreBar({ score }: { score?: number }) {
  if (score === undefined) return <span className="text-xs text-muted-foreground">—</span>
  return (
    <span className="flex items-center gap-2">
      <span className="h-1.5 w-14 overflow-hidden rounded-full bg-muted"><span className="block h-full rounded-full bg-gradient-to-r from-primary to-high" style={{ width: `${score * 100}%` }} /></span>
      <span className="num text-xs">{score.toFixed(2)}</span>
    </span>
  )
}

function AnomalyDetail({ a }: { a: Anomaly }) {
  const isIf = a.metricKey.startsWith('if.')
  // window: 6 h before first detection → now (or 2 h after last)
  const from = new Date(Date.parse(a.firstDetectedAt) - 6 * 3_600_000).toISOString()
  const to = new Date(Math.min(Date.now(), Date.parse(a.lastDetectedAt) + 2 * 3_600_000)).toISOString()
  const ifaces = useQuery(() => api.monitoring.interfaces({ deviceId: a.deviceId }), [a.deviceId], { enabled: isIf })
  const ifaceId = a.interfaceId ?? ifaces.data?.find((i) => i.name.startsWith('Te') || i.name === 'Gi1/0/5')?.id
  const metricKey = a.metricKey === 'icmp.reachable' ? 'icmp.rtt_avg_ms' : a.metricKey
  const series = useQuery(() => api.monitoring.metrics({ deviceId: isIf ? undefined : a.deviceId, interfaceId: isIf ? ifaceId : undefined, keys: [metricKey], from, to }), [a.id, ifaceId], { enabled: !isIf || !!ifaceId })
  const data = series.data?.[0]?.points.map((p) => ({ ts: p.ts, value: p.value })) ?? []
  const span = Date.parse(to) - Date.parse(from)

  return (
    <div className="space-y-4">
      <Card className="animate-fade-up">
        <CardHeader>
          <div><CardTitle className="flex items-center gap-2"><span className="font-mono">{a.deviceName}</span><SeverityBadge severity={a.severity} /><DataSourceBadge source={a.source} /></CardTitle>
            <p className="mt-0.5 font-mono text-[11.5px] text-muted-foreground">{a.metricKey} · {METHOD_LABEL[a.method]}</p></div>
        </CardHeader>
        <CardContent className="space-y-4">
          <p className="rounded-md border-l-2 border-primary bg-primary/5 px-3 py-2 text-[13px] leading-relaxed">{a.explanation}</p>
          <KeyValue className="sm:grid-cols-[auto_1fr_auto_1fr]" items={[
            ['Observed', <span className="num font-semibold">{fmtMetric(a.metricKey, a.observedValue)}</span>],
            ['Baseline', <span className="num">{fmtMetric(a.metricKey, a.baselineValue)}</span>],
            ['Expected range', <span className="num">{fmtMetric(a.metricKey, a.expectedLow)} – {fmtMetric(a.metricKey, a.expectedHigh)}</span>],
            ['Score', <span className="num">{a.score?.toFixed(2) ?? '—'}</span>],
            ['First detected', <span className="num text-xs">{formatDateTime(a.firstDetectedAt, true)}</span>],
            ['Last detected', <span className="num text-xs">{formatDateTime(a.lastDetectedAt, true)}</span>],
            ['Occurrences', <span className="num">{a.occurrenceCount}× (deduplicated)</span>],
            ['Alert', a.alertId ? <Link to="/incidents?tab=alerts" className="text-primary hover:underline">raised</Link> : 'none'],
          ]} />
          <Button variant="outline" size="sm" asChild><Link to={`/devices/${a.deviceId}`}>Open device</Link></Button>
        </CardContent>
      </Card>
      <ChartCard title="Metric around the anomaly" description="Shaded band = expected range; dashed line = baseline; highlighted area = anomaly window" source={a.source}
        loading={series.loading} error={series.error} empty={!data.some((d) => d.value !== null)} emptyText="No sample available for this window." height={240}>
        <ResponsiveContainer width="100%" height="100%">
          <ComposedChart data={data} margin={{ top: 6, right: 8, left: 0, bottom: 0 }}>
            <CartesianGrid vertical={false} strokeDasharray="3 3" />
            <XAxis dataKey="ts" tickFormatter={(v: string) => formatAxisTime(v, span)} tickLine={false} axisLine={false} minTickGap={40} dy={6} />
            <YAxis tickFormatter={(v: number) => fmtMetric(metricKey, v)} tickLine={false} axisLine={false} width={70} />
            <Tooltip formatter={(v) => fmtMetric(metricKey, Number(v))} labelFormatter={(l) => formatDateTime(String(l), true)} contentStyle={{ background: 'var(--card)', border: '1px solid var(--border)', borderRadius: 6, fontSize: 12 }} />
            {a.expectedLow !== undefined && a.expectedHigh !== undefined && a.metricKey !== 'icmp.reachable' && <ReferenceArea y1={a.expectedLow} y2={a.expectedHigh} fill="var(--status-up)" fillOpacity={0.08} stroke="none" />}
            <ReferenceArea x1={data.find((d) => d.ts >= a.firstDetectedAt)?.ts} x2={data.filter((d) => d.ts <= a.lastDetectedAt).at(-1)?.ts} fill="var(--severity-high)" fillOpacity={0.08} stroke="none" />
            {a.baselineValue !== undefined && a.metricKey !== 'icmp.reachable' && <ReferenceLine y={a.baselineValue} stroke="var(--muted-foreground)" strokeDasharray="4 4" />}
            <Area type="monotone" dataKey="value" stroke="none" fill="var(--chart-1)" fillOpacity={0.08} isAnimationActive={false} />
            <Line type="monotone" dataKey="value" name={metricKey} stroke="var(--chart-1)" strokeWidth={1.75} dot={false} isAnimationActive={false} connectNulls={false} />
          </ComposedChart>
        </ResponsiveContainer>
      </ChartCard>
    </div>
  )
}
