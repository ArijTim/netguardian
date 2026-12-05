import { Activity, ArrowLeft, ArrowRight, Cable, History, Pencil, RefreshCw, Settings2, Siren, Trash2, Wifi } from 'lucide-react'
import { useState } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { toast } from 'sonner'
import { ChartCard, TimeSeriesChart } from '@/components/charts/charts'
import { DataTable } from '@/components/common/DataTable'
import { useConfirm } from '@/components/common/ConfirmDialog'
import { DataSourceBadge, IncidentStatusBadge, SeverityBadge, StatusBadge, StatusDot, seriesSource } from '@/components/common/badges'
import { KeyValue, PageHeader } from '@/components/common/PageHeader'
import { EmptyState, ErrorState } from '@/components/common/states'
import { ConnectivityTestDialog } from '@/components/devices/ConnectivityTestDialog'
import { DeviceTypeIcon } from '@/components/devices/DeviceTypeIcon'
import { MonitoringConfigForm } from '@/components/monitoring/MonitoringConfigForm'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Skeleton, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/primitives'
import { usePermissions } from '@/contexts/AuthContext'
import { usePrefs, useRangeQuery } from '@/contexts/PreferencesContext'
import { useQuery } from '@/hooks/useQuery'
import { DEVICE_TYPE_LABEL, formatBps, formatDateTime, formatDuration, formatMs, formatPct, formatRelative, formatSpeed, incidentRef } from '@/lib/format'
import { cn } from '@/lib/utils'
import { api } from '@/services/api'
import { errorMessage } from '@/services/errors'
import { useLiveRefresh } from '@/hooks/useLiveEvents'

export default function DeviceDetailPage() {
  const { id = '' } = useParams()
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') ?? 'overview'
  const navigate = useNavigate()
  const confirm = useConfirm()
  const { canManageDevices, canOperate } = usePermissions()
  const { live } = usePrefs()
  const q = useRangeQuery()
  const [testOpen, setTestOpen] = useState(false)
  const [polling, setPolling] = useState(false)
  const refreshMs = live ? 30_000 : undefined

  const device = useQuery(() => api.devices.get(id), [id], { refreshMs })
  const state = useQuery(() => api.monitoring.state(id), [id], { refreshMs })
  const icmp = useQuery(() => api.monitoring.metrics({ deviceId: id, keys: ['icmp.rtt_avg_ms', 'icmp.loss_pct'], from: q.from, to: q.to }), [id, q.from, q.to])
  const res = useQuery(() => api.monitoring.metrics({ deviceId: id, keys: ['cpu.util_pct', 'mem.util_pct'], from: q.from, to: q.to }), [id, q.from, q.to])
  const ifaces = useQuery(() => api.monitoring.interfaces({ deviceId: id }), [id], { enabled: tab === 'interfaces' || tab === 'overview', refreshMs })
  const checks = useQuery(() => api.monitoring.checks(id, q), [id, q.from, q.to], { enabled: tab === 'history' })
  const transitions = useQuery(() => api.monitoring.transitions({ ...q, deviceId: id }), [id, q.from, q.to], { enabled: tab === 'history' || tab === 'overview' })
  const incidents = useQuery(() => api.incidents.list({ deviceId: id, size: 50 }), [id], { enabled: tab === 'incidents' })
  // live: every completed check of this device refreshes its state; a status change also refreshes the inventory view
  const hasResData = !!res.data?.some((x) => x.points.some((p) => p.value !== null))
  useLiveRefresh(['check.completed'], () => state.reload(), { deviceId: id, debounceMs: 800 })
  useLiveRefresh(['device.status'], () => Promise.all([device.reload(), transitions.reload()]), { deviceId: id })

  if (device.error) return <ErrorState error={device.error} onRetry={device.reload} />
  const d = device.data
  const s = state.data

  async function remove() {
    if (!d) return
    const ok = await confirm({ title: `Delete ${d.name}?`, description: 'The device, its interfaces, documented links and monitoring history will be removed. This cannot be undone.', confirmLabel: 'Delete device', destructive: true })
    if (!ok) return
    try { await api.devices.remove(d.id); toast.success(`${d.name} deleted`); navigate('/devices') } catch (e) { toast.error('Delete failed', { description: errorMessage(e) }) }
  }
  async function pollNow() {
    setPolling(true)
    try { await api.monitoring.pollNow(id); toast.success('Poll requested', { description: 'Results appear within a few seconds.' }); void state.reload(); void device.reload() } catch (e) { toast.error('Poll failed', { description: errorMessage(e) }) } finally { setPolling(false) }
  }

  const upIfaces = ifaces.data?.filter((i) => i.operStatus === 'UP').length ?? 0
  return (
    <>
      <PageHeader
        eyebrow={<Link to="/devices" className="inline-flex items-center gap-1 hover:text-foreground"><ArrowLeft className="size-3" />Network devices</Link>}
        title={d ? (
          <span className="flex flex-wrap items-center gap-3">
            <span className="grid size-9 place-items-center rounded-lg border border-border bg-card"><DeviceTypeIcon type={d.type} className="size-5" /></span>
            <span className="font-mono">{d.name}</span>
            <StatusBadge status={d.status} />
            {d.environment === 'LAB' && <DataSourceBadge environment="LAB" />}
          </span>
        ) : <Skeleton className="h-8 w-64" />}
        description={d && <span className="font-mono text-xs">{d.ipAddress} · {DEVICE_TYPE_LABEL[d.type]} · {d.site?.name ?? 'no site'}{d.segment ? ` / ${d.segment.name}` : ''}</span>}
        actions={d && <>
          {canOperate && <Button variant="outline" onClick={() => setTestOpen(true)}><Wifi />Test connectivity</Button>}
          {canOperate && <Button variant="outline" onClick={pollNow} disabled={polling}><RefreshCw className={cn(polling && 'animate-spin')} />Poll now</Button>}
          {canManageDevices && <Button variant="outline" asChild><Link to={`/devices/${d.id}/edit`}><Pencil />Edit</Link></Button>}
          {canManageDevices && <Button variant="ghost" size="icon" onClick={remove} aria-label="Delete device" className="text-crit hover:bg-crit/10"><Trash2 /></Button>}
        </>} />

      {/* status strip */}
      <Card className="mb-4 grid grid-cols-2 divide-border animate-fade-up sm:grid-cols-3 lg:grid-cols-6 lg:divide-x">
        {[
          ['Availability 24 h', s ? formatPct(s.availabilityPct24h, 2) : null],
          ['Last RTT', s ? formatMs(s.lastRttMs) : null],
          ['Packet loss', s ? formatPct(s.lastLossPct, 0) : null],
          ['Consecutive failures', s ? String(s.consecutiveFailures) : null],
          ['Last successful check', d ? formatRelative(d.lastSuccessfulCheck) : null],
          ['In this state since', d ? formatRelative(d.lastStatusChange) : null],
        ].map(([label, value]) => (
          <div key={label} className="px-4 py-3">
            <div className="text-[11px] text-muted-foreground">{label}</div>
            {value === null ? <Skeleton className="mt-1.5 h-5 w-16" /> : <div className="num mt-0.5 text-[17px] font-semibold">{value}</div>}
          </div>
        ))}
      </Card>

      <Tabs value={tab} onValueChange={(t) => setParams({ tab: t }, { replace: true })}>
        <TabsList>
          <TabsTrigger value="overview"><Activity />Overview</TabsTrigger>
          <TabsTrigger value="interfaces"><Cable />Interfaces {d && <span className="num text-[11px] text-muted-foreground">{d.interfaceCount}</span>}</TabsTrigger>
          <TabsTrigger value="history"><History />Monitoring history</TabsTrigger>
          <TabsTrigger value="incidents"><Siren />Incidents {d && d.openIncidentCount > 0 && <Badge variant="crit" className="px-1 py-0">{d.openIncidentCount}</Badge>}</TabsTrigger>
          <TabsTrigger value="config"><Settings2 />Monitoring settings</TabsTrigger>
        </TabsList>

        <TabsContent value="overview" className="space-y-4">
          <div className="grid gap-4 xl:grid-cols-3">
            <Card className="xl:row-span-2">
              <CardHeader><CardTitle>Device information</CardTitle></CardHeader>
              <CardContent>
                {!d ? <Skeleton className="h-64" /> : (
                  <KeyValue items={[
                    ['IP address', <span className="num">{d.ipAddress}</span>],
                    ['MAC address', <span className="num">{d.macAddress ?? '—'}</span>],
                    ['Type', DEVICE_TYPE_LABEL[d.type]],
                    ['Manufacturer', d.manufacturer],
                    ['Model', d.model],
                    ['Operating system', d.operatingSystem],
                    ['Site', d.site?.name],
                    ['Segment', d.segment && <span>{d.segment.name} <span className="num text-muted-foreground">{d.segment.cidr}</span></span>],
                    ['SNMP credential', d.credential ? <span className="font-mono text-xs">{d.credential.name} ({d.credential.snmpVersion === 'V3' ? 'v3' : 'v2c'})</span> : 'None — ICMP only'],
                    ['sysName', d.sysName && <span className="font-mono text-xs">{d.sysName}</span>],
                    ['sysDescr', d.sysDescr && <span className="text-xs">{d.sysDescr}</span>],
                    ['sysObjectID', d.sysObjectId && <span className="num text-xs">{d.sysObjectId}</span>],
                    ['Uptime', d.uptimeSeconds !== undefined ? formatDuration(d.uptimeSeconds) : '—'],
                    ['Description', d.description],
                    ['Added', formatDateTime(d.createdAt)],
                  ]} />
                )}
              </CardContent>
            </Card>
            <ChartCard className="xl:col-span-2" title="Latency & packet loss" description="ICMP round-trip time (ms) and loss (%)" source={seriesSource(icmp.data)}
              loading={icmp.loading} error={icmp.error} onRetry={icmp.reload} empty={!icmp.data?.[0]?.points.some((p) => p.value !== null)}>
              {icmp.data && <TimeSeriesChart kind="line" series={icmp.data} labels={['RTT (ms)', 'Loss (%)']} format={(v) => v.toFixed(1)} colors={['var(--chart-1)', 'var(--status-critical)']} />}
            </ChartCard>
            {/* gate on data, not on the credential: a series may exist without SNMP (SIMULATED demo history, badge shown) */}
            <ChartCard className="xl:col-span-2" title="CPU & memory" description={d?.credential ? 'From HOST-RESOURCES-MIB over SNMP' : hasResData ? 'No SNMP credential — stored series shown' : 'Requires an SNMP credential'} source={seriesSource(res.data)}
              loading={res.loading} error={res.error} onRetry={res.reload}
              empty={!hasResData} emptyText={d?.credential ? 'The agent does not expose HOST-RESOURCES-MIB, or no sample yet.' : 'Assign an SNMP credential to collect CPU and memory.'}>
              {res.data && <TimeSeriesChart kind="line" series={res.data} labels={['CPU', 'Memory']} format={(v) => formatPct(v)} yDomain={[0, 100]} colors={['var(--chart-1)', 'var(--chart-4)']} />}
            </ChartCard>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <Card>
              <CardHeader><CardTitle>Interfaces</CardTitle><span className="text-xs text-muted-foreground num">{upIfaces}/{ifaces.data?.length ?? 0} up</span></CardHeader>
              <CardContent className="flex flex-wrap gap-1.5">
                {ifaces.loading ? <Skeleton className="h-10 w-full" /> : ifaces.data?.length === 0 ? <p className="text-xs text-muted-foreground">No interface known yet — they appear after the first successful SNMP poll.</p> : ifaces.data?.map((i) => (
                  <Link key={i.id} to={`/interfaces?device=${id}&if=${i.id}`} title={`${i.description ?? ''} — ${i.operStatus}`}
                    className={cn('rounded border px-2 py-1 font-mono text-[11px] hover:border-primary', i.operStatus === 'UP' ? 'border-up/30 bg-up/5' : i.adminStatus === 'DOWN' ? 'border-border bg-muted text-muted-foreground' : 'border-crit/30 bg-crit/5')}>
                    {i.name}{i.utilInPct !== undefined && <span className="ml-1.5 text-muted-foreground">{i.utilInPct.toFixed(0)}%</span>}
                  </Link>
                ))}
              </CardContent>
            </Card>
            <Card>
              <CardHeader><CardTitle>Status transitions</CardTitle><button type="button" onClick={() => setParams({ tab: 'history' })} className="cursor-pointer text-xs text-primary hover:underline">History</button></CardHeader>
              <CardContent className="space-y-2">
                {transitions.loading ? <Skeleton className="h-20" /> : transitions.data?.length === 0 ? <p className="text-xs text-muted-foreground">No status change in the selected range.</p> :
                  transitions.data?.slice(0, 4).map((t) => (
                    <div key={t.occurredAt} className="flex items-center gap-2 text-[12.5px]">
                      <StatusDot status={t.fromStatus} /><ArrowRight className="size-3 text-muted-foreground" /><StatusDot status={t.toStatus} />
                      <span className="font-mono text-[11.5px]">{t.toStatus}</span><span className="truncate text-muted-foreground">{t.reason}</span>
                      <span className="ml-auto shrink-0 text-[11px] text-muted-foreground">{formatDateTime(t.occurredAt)}</span>
                    </div>
                  ))}
              </CardContent>
            </Card>
          </div>
        </TabsContent>

        <TabsContent value="interfaces">
          <Card>
            <DataTable rows={ifaces.data} rowKey={(i) => i.id} loading={ifaces.loading} error={ifaces.error} onRetry={ifaces.reload}
              onRowClick={(i) => navigate(`/interfaces?device=${id}&if=${i.id}`)}
              empty={<EmptyState icon={Cable} title="No interface yet" description="Interfaces are discovered from IF-MIB on the first successful SNMP poll." />}
              columns={[
                { key: 'idx', header: '#', cell: (i) => <span className="num text-muted-foreground">{i.ifIndex}</span>, className: 'w-10' },
                { key: 'name', header: 'Interface', cell: (i) => <span><span className="font-mono font-medium">{i.name}</span><span className="block text-[11.5px] text-muted-foreground">{i.description}</span></span> },
                { key: 'admin', header: 'Admin', cell: (i) => <span className="font-mono text-[11.5px]">{i.adminStatus}</span> },
                { key: 'oper', header: 'Oper', cell: (i) => <StatusBadge status={i.operStatus === 'UP' ? 'UP' : i.adminStatus === 'DOWN' ? 'UNKNOWN' : 'DOWN'} /> },
                { key: 'speed', header: 'Speed', hideBelow: 'md', cell: (i) => <span className="num text-xs">{formatSpeed(i.speedBps)}</span> },
                { key: 'in', header: 'In', cell: (i) => <span className="num text-xs">{formatBps(i.inBps)}</span> },
                { key: 'out', header: 'Out', cell: (i) => <span className="num text-xs">{formatBps(i.outBps)}</span> },
                { key: 'util', header: 'Util. in/out', hideBelow: 'lg', cell: (i) => <span className="num text-xs">{formatPct(i.utilInPct, 0)} / {formatPct(i.utilOutPct, 0)}</span> },
                { key: 'err', header: 'Errors/s', hideBelow: 'lg', cell: (i) => <span className={cn('num text-xs', (i.inErrorsPerS ?? 0) > 5 && 'font-semibold text-crit')}>{i.inErrorsPerS?.toFixed(1) ?? '—'}</span> },
              ]} />
          </Card>
        </TabsContent>

        <TabsContent value="history" className="space-y-4">
          <div className="grid gap-4 xl:grid-cols-[1fr_380px]">
            <Card>
              <CardHeader><CardTitle>ICMP checks</CardTitle><span className="text-xs text-muted-foreground">most recent first · max 200</span></CardHeader>
              <DataTable dense rows={checks.data?.content} rowKey={(c) => String(c.id)} loading={checks.loading} error={checks.error} onRetry={checks.reload}
                rowClassName={(c) => (c.success ? undefined : 'bg-crit/[0.04]')}
                columns={[
                  { key: 'time', header: 'Time', cell: (c) => <span className="num text-xs">{formatDateTime(c.startedAt, true)}</span> },
                  { key: 'res', header: 'Result', cell: (c) => <StatusBadge status={c.success ? 'UP' : 'DOWN'} /> },
                  { key: 'pkts', header: 'Replies', cell: (c) => <span className="num text-xs">{c.packetsReceived}/{c.packetsSent}</span> },
                  { key: 'rtt', header: 'RTT min/avg/max', cell: (c) => <span className="num text-xs">{c.success ? `${formatMs(c.rttMinMs)} / ${formatMs(c.rttAvgMs)} / ${formatMs(c.rttMaxMs)}` : c.errorMessage}</span> },
                  { key: 'dur', header: 'Duration', hideBelow: 'md', cell: (c) => <span className="num text-xs text-muted-foreground">{c.durationMs} ms</span> },
                  { key: 'src', header: '', hideBelow: 'lg', cell: (c) => <DataSourceBadge source={c.source} /> },
                ]} />
            </Card>
            <Card>
              <CardHeader><CardTitle>Status transitions</CardTitle></CardHeader>
              <CardContent>
                {transitions.loading ? <Skeleton className="h-40" /> : transitions.data?.length === 0 ? <EmptyState title="No transition" description="The status did not change in this range." /> : (
                  <ol className="relative space-y-4 border-l border-border pl-4">
                    {transitions.data?.map((t) => (
                      <li key={t.occurredAt} className="relative">
                        <span className="absolute -left-[21px] top-1"><StatusDot status={t.toStatus} className="ring-4 ring-card" /></span>
                        <div className="font-mono text-[12px] font-medium">{t.fromStatus} → {t.toStatus}</div>
                        <div className="text-[12px] text-muted-foreground">{t.reason}</div>
                        <div className="num text-[11px] text-muted-foreground">{formatDateTime(t.occurredAt, true)}</div>
                      </li>
                    ))}
                  </ol>
                )}
              </CardContent>
            </Card>
          </div>
        </TabsContent>

        <TabsContent value="incidents">
          <Card>
            <DataTable rows={incidents.data?.content} rowKey={(i) => i.id} loading={incidents.loading} error={incidents.error} onRetry={incidents.reload}
              onRowClick={(i) => navigate(`/incidents/${i.id}`)} empty={<EmptyState title="No incident for this device" />}
              columns={[
                { key: 'num', header: 'Ref', cell: (i) => <span className="num text-xs">{incidentRef(i.number)}</span> },
                { key: 'sev', header: 'Severity', cell: (i) => <SeverityBadge severity={i.severity} /> },
                { key: 'title', header: 'Title', cell: (i) => <span className="font-medium">{i.title}</span> },
                { key: 'status', header: 'Status', cell: (i) => <IncidentStatusBadge status={i.status} /> },
                { key: 'opened', header: 'Opened', hideBelow: 'md', cell: (i) => <span className="text-xs text-muted-foreground">{formatDateTime(i.openedAt)}</span> },
                { key: 'dur', header: 'Duration', cell: (i) => <span className="num text-xs">{formatDuration(i.durationSeconds)}</span> },
              ]} />
          </Card>
        </TabsContent>

        <TabsContent value="config">
          <Card><CardContent className="pt-4">{d && <MonitoringConfigForm deviceId={id} readOnly={!canManageDevices} hasCredential={!!d.credential} />}</CardContent></Card>
        </TabsContent>
      </Tabs>
      {d && <ConnectivityTestDialog device={d} open={testOpen} onOpenChange={setTestOpen} />}
    </>
  )
}
