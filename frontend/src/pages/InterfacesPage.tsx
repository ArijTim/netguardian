import { AlertTriangle, Cable, Search, X } from 'lucide-react'
import { useMemo, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { ChartCard, TimeSeriesChart } from '@/components/charts/charts'
import { DataTable, sortRows } from '@/components/common/DataTable'
import { DataSourceBadge, StatusBadge } from '@/components/common/badges'
import { KeyValue, PageHeader } from '@/components/common/PageHeader'
import { EmptyState } from '@/components/common/states'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Input, NativeSelect } from '@/components/ui/input'
import { Skeleton } from '@/components/ui/primitives'
import { usePrefs, useRangeQuery } from '@/contexts/PreferencesContext'
import { useQuery } from '@/hooks/useQuery'
import { useScrollIntoViewOnChange } from '@/hooks/useScrollIntoView'
import { formatBps, formatDateTime, formatPct, formatRelative, formatSpeed } from '@/lib/format'
import { cn } from '@/lib/utils'
import { api } from '@/services/api'
import type { InterfaceStatus } from '@/types/api'

const SATURATION = 85

export default function InterfacesPage() {
  const [params, setParams] = useSearchParams()
  const deviceId = params.get('device') ?? ''
  const selectedId = params.get('if')
  const { live } = usePrefs()
  const q = useRangeQuery()
  const [search, setSearch] = useState('')
  const [status, setStatus] = useState<'' | 'UP' | 'DOWN' | 'HOT'>('')
  const [sort, setSort] = useState('util,desc')

  const devices = useQuery(() => api.devices.list({ size: 200, sort: 'name,asc' }), [])
  const list = useQuery(() => api.monitoring.interfaces({ deviceId: deviceId || undefined }), [deviceId], { refreshMs: live ? 30_000 : undefined })

  const set = (k: string, v: string | null) => setParams((p) => { const n = new URLSearchParams(p); if (v) n.set(k, v); else n.delete(k); return n }, { replace: true })
  const util = (i: InterfaceStatus) => Math.max(i.utilInPct ?? -1, i.utilOutPct ?? -1)

  const rows = useMemo(() => {
    const s = search.trim().toLowerCase()
    const filtered = (list.data ?? []).filter((i) => i.monitored || i.speedBps).filter((i) =>
      (!s || i.name.toLowerCase().includes(s) || i.deviceName.toLowerCase().includes(s) || (i.description ?? '').toLowerCase().includes(s)) &&
      (!status || (status === 'HOT' ? util(i) >= SATURATION : status === 'UP' ? i.operStatus === 'UP' : i.operStatus !== 'UP')))
    return sortRows(filtered, sort, (i, k) => (k === 'util' ? util(i) : k === 'in' ? i.inBps : k === 'out' ? i.outBps : k === 'err' ? i.inErrorsPerS : k === 'name' ? `${i.deviceName} ${i.name}` : undefined))
  }, [list.data, search, status, sort])
  const hot = (list.data ?? []).filter((i) => util(i) >= SATURATION).length
  const selected = list.data?.find((i) => i.id === selectedId)
  const detailRef = useScrollIntoViewOnChange<HTMLDivElement>(selectedId)

  return (
    <>
      <PageHeader title="Interface monitoring" description="IF-MIB counters converted to rates between polls (64-bit counters preferred, wraps and agent restarts handled)." />

      <div className="grid gap-4 2xl:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
        <Card className="animate-fade-up">
          <div className="flex flex-wrap items-center gap-2 border-b border-border p-3">
            <div className="relative w-full sm:w-56">
              <Search className="pointer-events-none absolute left-2.5 top-1/2 size-4 -translate-y-1/2 text-muted-foreground" />
              <Input value={search} onChange={(e) => setSearch(e.target.value)} placeholder="Interface or device" className="pl-8" aria-label="Search interfaces" />
            </div>
            <NativeSelect value={deviceId} onChange={(e) => set('device', e.target.value)} className="w-auto min-w-40" aria-label="Device">
              <option value="">All devices</option>
              {devices.data?.content.filter((d) => d.credential).map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}
            </NativeSelect>
            <NativeSelect value={status} onChange={(e) => setStatus(e.target.value as typeof status)} className="w-auto" aria-label="Status">
              <option value="">All states</option><option value="UP">Oper up</option><option value="DOWN">Oper down</option><option value="HOT">Utilization ≥ {SATURATION}%</option>
            </NativeSelect>
            {hot > 0 && <Badge variant="warn" className="ml-auto"><AlertTriangle className="size-3" />{hot} near saturation</Badge>}
          </div>
          <DataTable rows={rows} rowKey={(i) => i.id} loading={list.loading} error={list.error} onRetry={list.reload} dense
            sort={sort} onSortChange={setSort} onRowClick={(i) => set('if', i.id)}
            rowClassName={(i) => cn(i.id === selectedId && 'bg-accent/70', util(i) >= SATURATION && 'shadow-[inset_3px_0_0_var(--status-warning)]')}
            empty={<EmptyState icon={Cable} title="No interface" description="Interfaces are collected from devices with an SNMP credential." />}
            columns={[
              { key: 'name', header: 'Interface', sortKey: 'name', cell: (i) => <span className="block min-w-0"><span className="font-mono text-[12.5px] font-medium">{i.name}</span> <span className="font-mono text-[11px] text-muted-foreground">{i.deviceName}</span><span className="block max-w-56 truncate text-[11px] text-muted-foreground">{i.description}</span></span> },
              { key: 'st', header: 'Admin / oper', cell: (i) => <span className="flex items-center gap-1.5"><span className="font-mono text-[10.5px] text-muted-foreground">{i.adminStatus}</span><StatusBadge status={i.operStatus === 'UP' ? 'UP' : i.adminStatus === 'DOWN' ? 'UNKNOWN' : 'DOWN'} /></span> },
              { key: 'in', header: 'In', sortKey: 'in', cell: (i) => <span className="num text-xs">{formatBps(i.inBps)}</span> },
              { key: 'out', header: 'Out', sortKey: 'out', hideBelow: 'sm', cell: (i) => <span className="num text-xs">{formatBps(i.outBps)}</span> },
              { key: 'util', header: 'Utilization', sortKey: 'util', cell: (i) => <UtilBar value={util(i) >= 0 ? util(i) : undefined} /> },
              { key: 'err', header: 'Err/s', sortKey: 'err', hideBelow: 'md', cell: (i) => <span className={cn('num text-xs', (i.inErrorsPerS ?? 0) > 5 && 'font-semibold text-crit')}>{i.inErrorsPerS !== undefined ? i.inErrorsPerS.toFixed(1) : '—'}</span> },
            ]} />
        </Card>

        <div ref={detailRef} className="scroll-mt-4 space-y-4">
          {!selected ? (
            <Card className="animate-fade-up"><EmptyState icon={Cable} title="Select an interface" description="Traffic history, utilization, errors and status changes appear here." className="py-24" /></Card>
          ) : <InterfaceDetail iface={selected} range={q} onClose={() => set('if', null)} />}
        </div>
      </div>
    </>
  )
}

function UtilBar({ value }: { value?: number }) {
  if (value === undefined) return <span className="text-xs text-muted-foreground">—</span>
  const color = value >= SATURATION ? 'bg-crit' : value >= 60 ? 'bg-warn' : 'bg-primary'
  return (
    <span className="flex items-center gap-2">
      <span className="h-1.5 w-16 overflow-hidden rounded-full bg-muted"><span className={cn('block h-full rounded-full transition-[width] duration-500', color)} style={{ width: `${Math.min(100, Math.max(1, value))}%` }} /></span>
      <span className="num w-10 text-xs">{value.toFixed(0)}%</span>
    </span>
  )
}

function InterfaceDetail({ iface, range, onClose }: { iface: InterfaceStatus; range: { from: string; to: string }; onClose: () => void }) {
  const traffic = useQuery(() => api.monitoring.metrics({ interfaceId: iface.id, keys: ['if.in_bps', 'if.out_bps'], ...range }), [iface.id, range.from, range.to])
  const utilization = useQuery(() => api.monitoring.metrics({ interfaceId: iface.id, keys: ['if.util_in_pct', 'if.util_out_pct'], ...range }), [iface.id, range.from, range.to])
  const errors = useQuery(() => api.monitoring.metrics({ interfaceId: iface.id, keys: ['if.in_errors', 'if.in_discards', 'if.out_discards'], ...range }), [iface.id, range.from, range.to])
  const events = useQuery(() => api.monitoring.interfaceEvents(iface.id), [iface.id])
  const hasData = (s?: { points: { value: number | null }[] }[]) => !!s?.[0]?.points.some((p) => p.value !== null)

  return (
    <>
      <Card className="animate-fade-up">
        <CardHeader>
          <div>
            <CardTitle className="flex items-center gap-2 font-mono text-[14px]">{iface.name}<StatusBadge status={iface.operStatus === 'UP' ? 'UP' : iface.adminStatus === 'DOWN' ? 'UNKNOWN' : 'DOWN'} />{iface.source && <DataSourceBadge source={iface.source} />}</CardTitle>
            <p className="mt-0.5 text-xs text-muted-foreground"><Link to={`/devices/${iface.deviceId}`} className="font-mono hover:text-primary">{iface.deviceName}</Link> · ifIndex {iface.ifIndex}</p>
          </div>
          <Button variant="ghost" size="icon-sm" onClick={onClose} aria-label="Close interface details"><X /></Button>
        </CardHeader>
        <CardContent>
          <KeyValue className="sm:grid-cols-[auto_1fr_auto_1fr]" items={[
            ['Description', iface.description], ['Alias', iface.alias],
            ['Speed', <span className="num">{formatSpeed(iface.speedBps)}</span>], ['MAC', <span className="num">{iface.macAddress ?? '—'}</span>],
            ['Admin status', <span className="font-mono">{iface.adminStatus}</span>], ['Oper status', <span className="font-mono">{iface.operStatus}</span>],
            ['Last change', formatDateTime(iface.lastChange)], ['Last sample', formatRelative(iface.lastSampleAt)],
          ]} />
        </CardContent>
      </Card>
      <ChartCard title="Traffic" description="Inbound / outbound throughput" source={traffic.data?.[0]?.source} loading={traffic.loading} error={traffic.error} onRetry={traffic.reload} empty={!hasData(traffic.data)} emptyText="Interface down or not polled in this range.">
        {traffic.data && <TimeSeriesChart series={traffic.data} labels={['Inbound', 'Outbound']} format={(v) => formatBps(v)} colors={['var(--chart-1)', 'var(--chart-2)']} />}
      </ChartCard>
      <ChartCard title="Utilization" description={`Percentage of ${formatSpeed(iface.speedBps)} — alert above ${SATURATION}%`} loading={utilization.loading} error={utilization.error} empty={!hasData(utilization.data)} height={180}>
        {utilization.data && <TimeSeriesChart kind="line" series={utilization.data} labels={['In', 'Out']} format={(v) => formatPct(v)} yDomain={[0, 100]} thresholds={[{ value: SATURATION, label: `${SATURATION}%`, color: 'var(--status-critical)' }]} />}
      </ChartCard>
      <ChartCard title="Errors & discards" description="Per second, from ifInErrors / ifInDiscards / ifOutDiscards deltas" loading={errors.loading} error={errors.error} empty={!hasData(errors.data)} height={160}>
        {errors.data && <TimeSeriesChart kind="line" series={errors.data} labels={['In errors', 'In discards', 'Out discards']} format={(v) => v.toFixed(1)} colors={['var(--status-critical)', 'var(--status-warning)', 'var(--chart-3)']} />}
      </ChartCard>
      <Card>
        <CardHeader><CardTitle>Status history</CardTitle></CardHeader>
        <CardContent>
          {events.loading ? <Skeleton className="h-24" /> : (
            <ol className="space-y-2">
              {events.data?.map((e) => (
                <li key={e.occurredAt} className="flex items-center gap-3 text-[12.5px]">
                  <StatusBadge status={e.operStatus === 'UP' ? 'UP' : 'DOWN'} />
                  <span className="font-mono text-[11.5px] text-muted-foreground">admin {e.adminStatus} · oper {e.operStatus}</span>
                  <span className="num ml-auto text-[11px] text-muted-foreground">{formatDateTime(e.occurredAt, true)}</span>
                </li>
              ))}
            </ol>
          )}
        </CardContent>
      </Card>
    </>
  )
}
