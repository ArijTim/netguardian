import { BellRing, Check, CheckCheck, FilePlus2, MoreHorizontal, Plus, Search, Siren, X } from 'lucide-react'
import { useEffect, useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { toast } from 'sonner'
import { DataTable } from '@/components/common/DataTable'
import { DataSourceBadge, IncidentStatusBadge, SeverityBadge } from '@/components/common/badges'
import { PageHeader } from '@/components/common/PageHeader'
import { EmptyState } from '@/components/common/states'
import { CreateIncidentDialog } from '@/components/incidents/CreateIncidentDialog'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { Input, NativeSelect } from '@/components/ui/input'
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger } from '@/components/ui/overlays'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/primitives'
import { usePermissions } from '@/contexts/AuthContext'
import { usePrefs, useRangeQuery } from '@/contexts/PreferencesContext'
import { useDebounced, useQuery } from '@/hooks/useQuery'
import { formatDateTime, formatDuration, formatRelative, incidentRef, titleCase } from '@/lib/format'
import { api } from '@/services/api'
import { errorMessage } from '@/services/errors'
import { INCIDENT_STATUSES, SEVERITIES, type Alert, type AlertStatus, type IncidentStatus, type Severity } from '@/types/api'
import { useLiveRefresh } from '@/hooks/useLiveEvents'

export default function IncidentsPage() {
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') ?? 'incidents'
  const { canOperate } = usePermissions()
  const [creating, setCreating] = useState(false)
  const navigate = useNavigate()
  const firing = useQuery(() => api.incidents.alerts({ status: 'FIRING', size: 1 }), [], { refreshMs: 30_000 })
  useLiveRefresh(['device.status'], () => firing.reload())

  return (
    <>
      <PageHeader title="Alerts & incidents" description="Alerts are signals raised by rules, status changes and anomaly detection. Incidents are the work items operators own until resolution."
        actions={canOperate && <Button onClick={() => setCreating(true)}><Plus />New incident</Button>} />
      <Tabs value={tab} onValueChange={(t) => setParams({ tab: t }, { replace: true })}>
        <TabsList>
          <TabsTrigger value="incidents"><Siren />Incidents</TabsTrigger>
          <TabsTrigger value="alerts"><BellRing />Alerts {!!firing.data?.totalElements && <Badge variant="crit" className="px-1 py-0">{firing.data.totalElements}</Badge>}</TabsTrigger>
        </TabsList>
        <TabsContent value="incidents"><IncidentList /></TabsContent>
        <TabsContent value="alerts"><AlertList onChange={() => void firing.reload()} /></TabsContent>
      </Tabs>
      <CreateIncidentDialog open={creating} onOpenChange={setCreating} onCreated={(i) => navigate(`/incidents/${i.id}`)} />
    </>
  )
}

function IncidentList() {
  const navigate = useNavigate()
  const { live } = usePrefs()
  const range = useRangeQuery()
  const [status, setStatus] = useState<IncidentStatus | 'ACTIVE' | ''>('ACTIVE')
  const [severity, setSeverity] = useState<Severity | ''>('')
  const [deviceId, setDeviceId] = useState('')
  const [search, setSearch] = useState('')
  const [page, setPage] = useState(0)
  const [sort, setSort] = useState('openedAt,desc')
  const dq = useDebounced(search.trim())
  useEffect(() => setPage(0), [status, severity, deviceId, dq])
  const devices = useQuery(() => api.devices.list({ size: 200, sort: 'name,asc' }), [])

  const statusFilter = status === 'ACTIVE' ? (['OPEN', 'ACKNOWLEDGED', 'IN_PROGRESS'] as IncidentStatus[]) : status || undefined
  const list = useQuery(() => api.incidents.list({ status: statusFilter, severity: severity || undefined, deviceId: deviceId || undefined, q: dq || undefined, from: range.from, page, size: 20, sort }),
    [status, severity, deviceId, dq, page, sort, range.from], { refreshMs: live ? 30_000 : undefined })
  useLiveRefresh(['device.status', 'anomaly.detected'], () => list.reload(), { debounceMs: 2500 })

  const filtered = status !== 'ACTIVE' || severity || deviceId || dq
  return (
    <Card>
      <div className="flex flex-wrap items-center gap-2 border-b border-border p-3">
        <div className="relative w-full sm:w-64">
          <Search className="pointer-events-none absolute left-2.5 top-1/2 size-4 -translate-y-1/2 text-muted-foreground" />
          <Input value={search} onChange={(e) => setSearch(e.target.value)} placeholder="Title, INC number or device" className="pl-8" aria-label="Search incidents" />
        </div>
        <NativeSelect value={status} onChange={(e) => setStatus(e.target.value as typeof status)} className="w-auto" aria-label="Status">
          <option value="ACTIVE">Active (not resolved)</option>
          <option value="">All statuses</option>
          {INCIDENT_STATUSES.map((s) => <option key={s} value={s}>{titleCase(s)}</option>)}
        </NativeSelect>
        <NativeSelect value={severity} onChange={(e) => setSeverity(e.target.value as Severity | '')} className="w-auto" aria-label="Severity">
          <option value="">All severities</option>
          {SEVERITIES.map((s) => <option key={s} value={s}>{titleCase(s)}</option>)}
        </NativeSelect>
        <NativeSelect value={deviceId} onChange={(e) => setDeviceId(e.target.value)} className="w-auto max-w-48" aria-label="Device">
          <option value="">All devices</option>
          {devices.data?.content.map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}
        </NativeSelect>
        {filtered && <Button variant="ghost" size="sm" onClick={() => { setStatus('ACTIVE'); setSeverity(''); setDeviceId(''); setSearch('') }}><X />Reset</Button>}
        <span className="ml-auto text-[11px] text-muted-foreground">Resolved incidents limited to the selected time range</span>
      </div>
      <DataTable rows={list.data?.content} rowKey={(i) => i.id} loading={list.loading} error={list.error} onRetry={list.reload}
        onRowClick={(i) => navigate(`/incidents/${i.id}`)} sort={sort} onSortChange={setSort}
        page={page} size={20} total={list.data?.totalElements} onPageChange={setPage}
        empty={<EmptyState icon={CheckCheck} title={filtered ? 'No incident matches' : 'No active incident'} description={filtered ? 'Try other filters.' : 'Everything is under control.'} />}
        columns={[
          { key: 'ref', header: 'Ref', sortKey: 'number', cell: (i) => <span className="num text-xs text-muted-foreground">{incidentRef(i.number)}</span> },
          { key: 'sev', header: 'Severity', sortKey: 'severity', cell: (i) => <SeverityBadge severity={i.severity} /> },
          { key: 'title', header: 'Incident', sortKey: 'title', cell: (i) => <span className="block max-w-[420px]"><span className="block truncate font-medium">{i.title}</span><span className="font-mono text-[11px] text-muted-foreground">{i.deviceName ?? 'no device'} · {i.origin === 'AUTOMATIC' ? 'auto' : 'manual'}{i.alertCount ? ` · ${i.alertCount} alert${i.alertCount > 1 ? 's' : ''}` : ''}</span></span> },
          { key: 'status', header: 'Status', sortKey: 'status', cell: (i) => <IncidentStatusBadge status={i.status} /> },
          { key: 'assignee', header: 'Assignee', hideBelow: 'md', cell: (i) => i.assignee ? <span className="text-[12.5px]">{i.assignee.fullName}</span> : <span className="text-xs italic text-muted-foreground">Unassigned</span> },
          { key: 'opened', header: 'Opened', sortKey: 'openedAt', hideBelow: 'lg', cell: (i) => <span className="text-xs text-muted-foreground" title={formatDateTime(i.openedAt, true)}>{formatRelative(i.openedAt)}</span> },
          { key: 'dur', header: 'Duration', sortKey: 'durationSeconds', cell: (i) => <span className="num text-xs">{formatDuration(i.durationSeconds)}</span> },
        ]} />
    </Card>
  )
}

function AlertList({ onChange }: { onChange: () => void }) {
  const navigate = useNavigate()
  const { canOperate } = usePermissions()
  const { live } = usePrefs()
  const [status, setStatus] = useState<AlertStatus | ''>('FIRING')
  const [severity, setSeverity] = useState<Severity | ''>('')
  const [page, setPage] = useState(0)
  useEffect(() => setPage(0), [status, severity])
  const list = useQuery(() => api.incidents.alerts({ status: status || undefined, severity: severity || undefined, page, size: 20, sort: 'lastSeenAt,desc' }), [status, severity, page], { refreshMs: live ? 30_000 : undefined })
  useLiveRefresh(['device.status', 'anomaly.detected'], () => list.reload(), { debounceMs: 2500 })

  async function act(a: Alert, action: 'ack' | 'resolve' | 'incident') {
    try {
      if (action === 'ack') { await api.incidents.acknowledgeAlert(a.id); toast.success('Alert acknowledged') }
      if (action === 'resolve') { await api.incidents.resolveAlert(a.id); toast.success('Alert resolved') }
      if (action === 'incident') { const inc = await api.incidents.incidentFromAlert(a.id); toast.success(`${incidentRef(inc.number)} created`); navigate(`/incidents/${inc.id}`); return }
      void list.reload(); onChange()
    } catch (e) { toast.error('Action failed', { description: errorMessage(e) }) }
  }

  return (
    <Card>
      <div className="flex flex-wrap items-center gap-2 border-b border-border p-3">
        <NativeSelect value={status} onChange={(e) => setStatus(e.target.value as AlertStatus | '')} className="w-auto" aria-label="Alert status">
          <option value="FIRING">Firing</option><option value="ACKNOWLEDGED">Acknowledged</option><option value="RESOLVED">Resolved</option><option value="">All</option>
        </NativeSelect>
        <NativeSelect value={severity} onChange={(e) => setSeverity(e.target.value as Severity | '')} className="w-auto" aria-label="Severity">
          <option value="">All severities</option>{SEVERITIES.map((s) => <option key={s} value={s}>{titleCase(s)}</option>)}
        </NativeSelect>
        <span className="ml-auto text-[11px] text-muted-foreground">Repeated signals update the same alert (fingerprint de-duplication)</span>
      </div>
      <DataTable rows={list.data?.content} rowKey={(a) => a.id} loading={list.loading} error={list.error} onRetry={list.reload}
        page={page} size={20} total={list.data?.totalElements} onPageChange={setPage}
        empty={<EmptyState icon={CheckCheck} title="No alert" description="No alert matches these filters." />}
        columns={[
          { key: 'sev', header: 'Severity', cell: (a) => <SeverityBadge severity={a.severity} /> },
          { key: 'title', header: 'Alert', cell: (a) => <span className="block max-w-[420px]"><span className="block truncate font-medium">{a.title}</span><span className="font-mono text-[11px] text-muted-foreground">{a.deviceName} · {a.metricKey ?? 'status'}{a.observedValue !== undefined ? ` = ${a.observedValue}` : ''}{a.thresholdValue !== undefined ? ` (limit ${a.thresholdValue})` : ''}</span></span> },
          { key: 'src', header: 'Source', hideBelow: 'md', cell: (a) => <span className="flex items-center gap-1.5"><Badge variant="outline" className="font-mono text-[10px]">{a.source}</Badge><DataSourceBadge source={a.dataSource} /></span> },
          { key: 'status', header: 'Status', cell: (a) => <IncidentStatusBadge status={a.status} /> },
          { key: 'count', header: 'Count', hideBelow: 'lg', cell: (a) => <span className="num text-xs">{a.occurrenceCount}×</span> },
          { key: 'seen', header: 'Last seen', hideBelow: 'sm', cell: (a) => <span className="text-xs text-muted-foreground" title={`first ${formatDateTime(a.firstSeenAt, true)}`}>{formatRelative(a.lastSeenAt)}</span> },
          { key: 'inc', header: 'Incident', hideBelow: 'lg', cell: (a) => a.incidentId ? <Link to={`/incidents/${a.incidentId}`} className="num text-xs text-primary hover:underline">{incidentRef(a.incidentNumber ?? 0)}</Link> : <span className="text-xs text-muted-foreground">—</span> },
          {
            key: 'act', header: <span className="sr-only">Actions</span>, className: 'w-10 text-right', cell: (a) => canOperate && a.status !== 'RESOLVED' ? (
              <DropdownMenu>
                <DropdownMenuTrigger asChild><Button variant="ghost" size="icon-sm" aria-label={`Actions for alert ${a.title}`}><MoreHorizontal /></Button></DropdownMenuTrigger>
                <DropdownMenuContent align="end">
                  {a.status === 'FIRING' && <DropdownMenuItem onSelect={() => void act(a, 'ack')}><Check />Acknowledge</DropdownMenuItem>}
                  {!a.incidentId && <DropdownMenuItem onSelect={() => void act(a, 'incident')}><FilePlus2 />Create incident</DropdownMenuItem>}
                  <DropdownMenuItem onSelect={() => void act(a, 'resolve')}><CheckCheck />Resolve</DropdownMenuItem>
                </DropdownMenuContent>
              </DropdownMenu>
            ) : null,
          },
        ]} />
    </Card>
  )
}
