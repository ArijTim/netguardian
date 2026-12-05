import { Activity, AlertTriangle, ArrowRight, CheckCircle2, Gauge, Server, Siren, XCircle } from 'lucide-react'
import { Link, useNavigate } from 'react-router'
import { BarsChart, ChartCard, DonutChart, Legend, TimeSeriesChart } from '@/components/charts/charts'
import { KpiCard } from '@/components/dashboard/KpiCard'
import { IncidentStatusBadge, SEVERITY_COLOR, SeverityBadge, StatusDot, seriesSource } from '@/components/common/badges'
import { PageHeader } from '@/components/common/PageHeader'
import { EmptyState, ErrorState } from '@/components/common/states'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/primitives'
import { usePrefs, useRangeQuery, RANGE_OPTIONS } from '@/contexts/PreferencesContext'
import { useLiveRefresh } from '@/hooks/useLiveEvents'
import { useQuery } from '@/hooks/useQuery'
import { formatBps, formatDateTime, formatDuration, formatPct, formatRelative, incidentRef } from '@/lib/format'
import { api } from '@/services/api'
import { SEVERITIES, type DeviceStatus } from '@/types/api'

const STATUS_COLORS: Record<DeviceStatus, string> = { UP: 'var(--status-up)', WARNING: 'var(--status-warning)', DOWN: 'var(--status-critical)', UNKNOWN: 'var(--status-unknown)' }

export default function OverviewPage() {
  const q = useRangeQuery()
  const { live, rangeKey, environment } = usePrefs()
  const navigate = useNavigate()
  const refreshMs = live ? 30_000 : undefined
  const deps = [q.from, q.to, q.environment]

  const kpis = useQuery(() => api.monitoring.overview(q), deps, { refreshMs })
  const availability = useQuery(() => api.monitoring.aggregate({ ...q, keys: ['availability_pct'], agg: 'avg' }), deps)
  const util = useQuery(async () => {
    const [avg, p95] = await Promise.all([
      api.monitoring.aggregate({ ...q, keys: ['if.util_in_pct'], agg: 'avg' }),
      api.monitoring.aggregate({ ...q, keys: ['if.util_in_pct'], agg: 'p95' }),
    ])
    return [...avg, ...p95]
  }, deps)
  const resources = useQuery(() => api.monitoring.aggregate({ ...q, keys: ['cpu.util_pct', 'mem.util_pct'], agg: 'avg' }), deps)
  const traffic = useQuery(() => api.monitoring.aggregate({ ...q, keys: ['if.in_bps', 'if.out_bps'], agg: 'sum', scope: 'wan' }), deps)
  const transitions = useQuery(() => api.monitoring.transitions(q), deps, { refreshMs })
  const incidents = useQuery(() => api.incidents.list({ size: 6, sort: 'severity,asc' }), [], { refreshMs })
  // live: a status change moves the KPIs, the availability curve, the transitions and possibly opens an incident
  useLiveRefresh(['device.status'], () => Promise.all([kpis.reload(), availability.reload(), transitions.reload(), incidents.reload()]))

  const k = kpis.data
  const rangeLabel = RANGE_OPTIONS.find((r) => r.key === rangeKey)?.label.toLowerCase() ?? 'selected range'
  const openIncidents = incidents.data?.content.filter((i) => !['RESOLVED', 'CLOSED'].includes(i.status)) ?? []

  return (
    <>
      <PageHeader
        eyebrow={environment === 'ALL' ? 'All environments' : `${environment.toLowerCase()} environment`}
        title="Network overview"
        description={<>Health of monitored infrastructure over the {rangeLabel}. {kpis.refreshing && <span className="text-primary">Refreshing…</span>}</>}
      />

      {kpis.error ? <Card><ErrorState error={kpis.error} onRetry={kpis.reload} /></Card> : (
        <div className="grid grid-cols-2 gap-3 md:grid-cols-3 2xl:grid-cols-6">
          <KpiCard index={0} label="Total devices" icon={Server} kpi={k?.totalDevices} loading={kpis.loading} onClick={() => navigate('/devices')} />
          <KpiCard index={1} label="Devices online" icon={CheckCircle2} kpi={k?.devicesUp} loading={kpis.loading} onClick={() => navigate('/devices?status=UP')} />
          <KpiCard index={2} label="Devices offline" icon={XCircle} kpi={k?.devicesDown} invert loading={kpis.loading} onClick={() => navigate('/devices?status=DOWN')} />
          <KpiCard index={3} label="With warnings" icon={AlertTriangle} kpi={k?.devicesWarning} invert loading={kpis.loading} onClick={() => navigate('/devices?status=WARNING')} />
          <KpiCard index={4} label="Active incidents" icon={Siren} kpi={k?.activeIncidents} invert loading={kpis.loading} onClick={() => navigate('/incidents')} />
          <KpiCard index={5} label="Avg. availability" icon={Gauge} kpi={k?.avgAvailabilityPct} format={(v) => formatPct(v, 2)} loading={kpis.loading} onClick={() => navigate('/analytics')} />
        </div>
      )}

      <div className="mt-4 grid gap-4 xl:grid-cols-3">
        <ChartCard index={0} className="xl:col-span-2" title="Network availability" description="Share of monitored devices answering ICMP, per interval" source={seriesSource(availability.data)}
          loading={availability.loading} error={availability.error} onRetry={availability.reload} empty={!availability.data?.[0]?.points.length}>
          {availability.data && <TimeSeriesChart series={availability.data} labels={['Availability']} format={(v) => formatPct(v, 2)} axisFormat={(v) => `${v.toFixed(1)}%`} yDomain={['dataMin', 100]} thresholds={[{ value: 99.5, label: 'SLO 99.5%' }]} />}
        </ChartCard>

        <ChartCard index={1} title="Device status" description="Current state of every monitored device" loading={kpis.loading} error={kpis.error}>
          {k && (
            <DonutChart centerValue={k.totalDevices.value} centerLabel="devices"
              data={(['UP', 'WARNING', 'DOWN', 'UNKNOWN'] as DeviceStatus[]).map((s) => ({ name: s, value: k.statusDistribution[s], color: STATUS_COLORS[s] }))} />
          )}
        </ChartCard>

        <ChartCard index={2} title="Bandwidth utilization" description="Inbound interface utilization (mean and 95th percentile)" source={seriesSource(util.data)}
          loading={util.loading} error={util.error} onRetry={util.reload} empty={!util.data?.[0]?.points.length}>
          {util.data && <TimeSeriesChart kind="line" series={util.data} labels={['Average', 'p95']} format={(v) => formatPct(v)} thresholds={[{ value: 85, label: 'Saturation 85%', color: 'var(--status-critical)' }]} />}
        </ChartCard>

        <ChartCard index={3} title="CPU & memory" description="Average across SNMP-monitored devices" source={seriesSource(resources.data)}
          loading={resources.loading} error={resources.error} onRetry={resources.reload} empty={!resources.data?.[0]?.points.length}>
          {resources.data && <TimeSeriesChart kind="line" series={resources.data} labels={['CPU', 'Memory']} format={(v) => formatPct(v)} yDomain={[0, 100]} colors={['var(--chart-1)', 'var(--chart-4)']} />}
        </ChartCard>

        <ChartCard index={4} title="Active alerts by severity" description="Alerts currently firing or acknowledged" loading={kpis.loading} error={kpis.error}
          actions={<Link to="/incidents?tab=alerts" className="text-xs text-primary hover:underline">Alerts</Link>}>
          {k && (
            <div className="flex h-full flex-col">
              <div className="min-h-0 flex-1">
                <BarsChart data={SEVERITIES.map((s) => ({ severity: s.charAt(0) + s.slice(1).toLowerCase(), count: k.alertsBySeverity[s] }))} xKey="severity" bars={[{ key: 'count', label: 'Alerts', color: 'var(--chart-1)' }]} format={(v) => String(Math.round(v))} />
              </div>
              <Legend items={SEVERITIES.map((s) => ({ label: s.toLowerCase(), color: SEVERITY_COLOR[s], value: k.alertsBySeverity[s] }))} />
            </div>
          )}
        </ChartCard>

        <ChartCard index={5} className="xl:col-span-3" title="Network traffic" description="Edge throughput (router and firewall interfaces), inbound vs outbound" source={seriesSource(traffic.data)}
          loading={traffic.loading} error={traffic.error} onRetry={traffic.reload} empty={!traffic.data?.[0]?.points.length} height={240}>
          {traffic.data && <TimeSeriesChart series={traffic.data} labels={['Inbound', 'Outbound']} format={(v) => formatBps(v)} colors={['var(--chart-1)', 'var(--chart-2)']} />}
        </ChartCard>
      </div>

      <div className="mt-4 grid gap-4 xl:grid-cols-2">
        <Card className="animate-fade-up" style={{ animationDelay: '420ms' }}>
          <CardHeader>
            <CardTitle className="flex items-center gap-2"><Activity className="size-4 text-muted-foreground" />Recent status changes</CardTitle>
            <Link to="/monitoring" className="text-xs text-primary hover:underline">Monitoring</Link>
          </CardHeader>
          <CardContent className="px-0 pb-1">
            {transitions.loading ? <ListSkeleton /> : transitions.error ? <ErrorState error={transitions.error} onRetry={transitions.reload} /> : transitions.data?.length === 0 ? (
              <EmptyState title="No status change" description="Every device kept the same state during this period." />
            ) : (
              <ul className="divide-y divide-border">
                {transitions.data?.slice(0, 7).map((t) => (
                  <li key={t.deviceId + t.occurredAt}>
                    <Link to={`/devices/${t.deviceId}`} className="flex items-center gap-3 px-4 py-2.5 hover:bg-muted/50">
                      <span className="flex items-center gap-1 font-mono text-[10.5px]">
                        <StatusDot status={t.fromStatus} /><ArrowRight className="size-3 text-muted-foreground" /><StatusDot status={t.toStatus} pulse={t.toStatus === 'DOWN'} />
                      </span>
                      <span className="min-w-0 flex-1">
                        <span className="block truncate text-[13px] font-medium">{t.deviceName} <span className="font-mono text-[11px] font-normal text-muted-foreground">{t.fromStatus} → {t.toStatus}</span></span>
                        <span className="block truncate text-[11.5px] text-muted-foreground">{t.reason}</span>
                      </span>
                      <span className="shrink-0 text-[11px] text-muted-foreground" title={formatDateTime(t.occurredAt, true)}>{formatRelative(t.occurredAt)}</span>
                    </Link>
                  </li>
                ))}
              </ul>
            )}
          </CardContent>
        </Card>

        <Card className="animate-fade-up" style={{ animationDelay: '470ms' }}>
          <CardHeader>
            <CardTitle className="flex items-center gap-2"><Siren className="size-4 text-muted-foreground" />Open incidents</CardTitle>
            <Link to="/incidents" className="text-xs text-primary hover:underline">All incidents</Link>
          </CardHeader>
          <CardContent className="px-0 pb-1">
            {incidents.loading ? <ListSkeleton /> : incidents.error ? <ErrorState error={incidents.error} onRetry={incidents.reload} /> : openIncidents.length === 0 ? (
              <EmptyState icon={CheckCircle2} title="No open incident" description="Nothing needs attention right now." />
            ) : (
              <ul className="divide-y divide-border">
                {openIncidents.map((i) => (
                  <li key={i.id}>
                    <Link to={`/incidents/${i.id}`} className="flex items-center gap-3 px-4 py-2.5 hover:bg-muted/50">
                      <SeverityBadge severity={i.severity} className="w-[74px] justify-center" />
                      <span className="min-w-0 flex-1">
                        <span className="block truncate text-[13px] font-medium">{i.title}</span>
                        <span className="block truncate font-mono text-[11px] text-muted-foreground">{incidentRef(i.number)} · {i.deviceName ?? 'no device'} · {i.assignee?.username ?? 'unassigned'}</span>
                      </span>
                      <span className="hidden shrink-0 sm:block"><IncidentStatusBadge status={i.status} /></span>
                      <span className="num w-14 shrink-0 text-right text-[11px] text-muted-foreground">{formatDuration(i.durationSeconds)}</span>
                    </Link>
                  </li>
                ))}
              </ul>
            )}
          </CardContent>
        </Card>
      </div>
    </>
  )
}

function ListSkeleton() {
  return <div className="space-y-3 px-4 py-3">{Array.from({ length: 5 }, (_, i) => <Skeleton key={i} className="h-9" />)}</div>
}
