import { Eye, MoreHorizontal, Pencil, Plus, Radar, Search, Trash2, Wifi, X } from 'lucide-react'
import { useEffect, useMemo, useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { toast } from 'sonner'
import { DataTable, type Column } from '@/components/common/DataTable'
import { useConfirm } from '@/components/common/ConfirmDialog'
import { DataSourceBadge, StatusBadge } from '@/components/common/badges'
import { PageHeader } from '@/components/common/PageHeader'
import { EmptyState } from '@/components/common/states'
import { ConnectivityTestDialog } from '@/components/devices/ConnectivityTestDialog'
import { DeviceTypeIcon } from '@/components/devices/DeviceTypeIcon'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { Input, NativeSelect } from '@/components/ui/input'
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger } from '@/components/ui/overlays'
import { usePermissions } from '@/contexts/AuthContext'
import { usePrefs } from '@/contexts/PreferencesContext'
import { useDebounced, useQuery } from '@/hooks/useQuery'
import { DEVICE_TYPE_LABEL, formatRelative, titleCase } from '@/lib/format'
import { api } from '@/services/api'
import { errorMessage } from '@/services/errors'
import { DEVICE_STATUSES, DEVICE_TYPES, type Device, type DeviceStatus, type DeviceType } from '@/types/api'
import { useLiveRefresh } from '@/hooks/useLiveEvents'

export default function DevicesPage() {
  const [params, setParams] = useSearchParams()
  const navigate = useNavigate()
  const confirm = useConfirm()
  const { canManageDevices, canOperate } = usePermissions()
  const { environment, live } = usePrefs()
  const [testing, setTesting] = useState<Device | null>(null)

  const q = params.get('q') ?? ''
  const type = (params.get('type') ?? '') as DeviceType | ''
  const status = (params.get('status') ?? '') as DeviceStatus | ''
  const siteId = params.get('site') ?? ''
  const page = Number(params.get('page') ?? 0)
  const size = Number(params.get('size') ?? 20)
  const sort = params.get('sort') ?? 'name,asc'
  const [search, setSearch] = useState(q)
  const dq = useDebounced(search.trim(), 250)
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { if (dq !== q) update({ q: dq, page: '' }) }, [dq])

  function update(patch: Record<string, string>) {
    setParams((p) => {
      const next = new URLSearchParams(p)
      for (const [k, v] of Object.entries(patch)) { if (v) next.set(k, v); else next.delete(k) }
      return next
    }, { replace: true })
  }

  const sites = useQuery(() => api.devices.sites(), [])
  const env = environment === 'ALL' ? undefined : environment
  const list = useQuery(() => api.devices.list({ q: q || undefined, type: type || undefined, status: status || undefined, siteId: siteId || undefined, environment: env, page, size, sort }),
    [q, type, status, siteId, env, page, size, sort], { refreshMs: live ? 30_000 : undefined })
  useLiveRefresh(['device.status'], () => list.reload())

  const filtered = !!(q || type || status || siteId)

  async function remove(d: Device) {
    const ok = await confirm({ title: `Delete ${d.name}?`, description: <>This removes the device, its interfaces and documented links, and purges its monitoring history. <strong>This cannot be undone.</strong></>, confirmLabel: 'Delete device', destructive: true })
    if (!ok) return
    try { await api.devices.remove(d.id); toast.success(`${d.name} deleted`); void list.reload() } catch (e) { toast.error('Delete failed', { description: errorMessage(e) }) }
  }

  const columns = useMemo<Column<Device>[]>(() => [
    { key: 'status', header: 'Status', sortKey: 'status', cell: (d) => <StatusBadge status={d.status} />, className: 'w-[96px]' },
    {
      key: 'name', header: 'Device', sortKey: 'name', cell: (d) => (
        <Link to={`/devices/${d.id}`} onClick={(e) => e.stopPropagation()} className="group flex items-center gap-2.5">
          <span className="grid size-8 shrink-0 place-items-center rounded-md border border-border bg-muted/50"><DeviceTypeIcon type={d.type} /></span>
          <span className="min-w-0">
            <span className="flex items-center gap-1.5 font-medium group-hover:text-primary">{d.name}{d.environment === 'LAB' && <DataSourceBadge environment="LAB" />}</span>
            <span className="block truncate text-[11.5px] text-muted-foreground">{[d.manufacturer, d.model].filter(Boolean).join(' ') || '—'}</span>
          </span>
        </Link>
      ),
    },
    { key: 'ip', header: 'IP address', sortKey: 'ipAddress', cell: (d) => <span className="num text-[12.5px]">{d.ipAddress}</span> },
    { key: 'type', header: 'Type', sortKey: 'type', hideBelow: 'md', cell: (d) => <span className="text-muted-foreground">{DEVICE_TYPE_LABEL[d.type]}</span> },
    { key: 'site', header: 'Location', sortKey: 'site', hideBelow: 'lg', cell: (d) => <span className="text-muted-foreground">{d.site?.name ?? '—'}{d.segment && <span className="block font-mono text-[11px]">{d.segment.name} · {d.segment.cidr}</span>}</span> },
    { key: 'os', header: 'OS', hideBelow: 'xl', cell: (d) => <span className="text-muted-foreground">{d.operatingSystem ?? '—'}</span> },
    { key: 'snmp', header: 'SNMP', hideBelow: 'xl', cell: (d) => d.credential ? <span className="font-mono text-[11.5px]">{d.credential.snmpVersion === 'V3' ? 'v3' : 'v2c'}</span> : <span className="text-muted-foreground">—</span> },
    { key: 'last', header: 'Last check', sortKey: 'lastSuccessfulCheck', hideBelow: 'sm', cell: (d) => <span className="text-[12px] text-muted-foreground">{d.monitoringEnabled ? formatRelative(d.lastSuccessfulCheck) : 'Not monitored'}</span> },
    {
      key: 'actions', header: <span className="sr-only">Actions</span>, className: 'w-10 text-right', cell: (d) => (
        <DropdownMenu>
          <DropdownMenuTrigger asChild>
            <Button variant="ghost" size="icon-sm" aria-label={`Actions for ${d.name}`} onClick={(e) => e.stopPropagation()}><MoreHorizontal /></Button>
          </DropdownMenuTrigger>
          <DropdownMenuContent align="end" onClick={(e) => e.stopPropagation()}>
            <DropdownMenuItem onSelect={() => navigate(`/devices/${d.id}`)}><Eye />View details</DropdownMenuItem>
            {canOperate && <DropdownMenuItem onSelect={() => setTesting(d)}><Wifi />Test connectivity</DropdownMenuItem>}
            {canManageDevices && <DropdownMenuItem onSelect={() => navigate(`/devices/${d.id}/edit`)}><Pencil />Edit</DropdownMenuItem>}
            {canManageDevices && <><DropdownMenuSeparator /><DropdownMenuItem onSelect={() => void remove(d)} className="text-crit [&_svg]:text-crit"><Trash2 />Delete</DropdownMenuItem></>}
          </DropdownMenuContent>
        </DropdownMenu>
      ),
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
  ], [canManageDevices, canOperate])

  return (
    <>
      <PageHeader title="Network devices" description="Inventory of routers, switches, firewalls, servers, access points and hosts under supervision."
        actions={canManageDevices && <>
          <Button variant="outline" asChild><Link to="/discovery"><Radar />Discover</Link></Button>
          <Button asChild><Link to="/devices/new"><Plus />Add device</Link></Button>
        </>} />

      <Card className="animate-fade-up">
        <div className="flex flex-wrap items-center gap-2 border-b border-border p-3">
          <div className="relative w-full sm:w-72">
            <Search className="pointer-events-none absolute left-2.5 top-1/2 size-4 -translate-y-1/2 text-muted-foreground" />
            <Input value={search} onChange={(e) => setSearch(e.target.value)} placeholder="Search hostname or IP prefix" className="pl-8" aria-label="Search devices" />
          </div>
          <NativeSelect value={type} onChange={(e) => update({ type: e.target.value, page: '' })} className="w-auto min-w-36" aria-label="Filter by type">
            <option value="">All types</option>
            {DEVICE_TYPES.map((t) => <option key={t} value={t}>{DEVICE_TYPE_LABEL[t]}</option>)}
          </NativeSelect>
          <NativeSelect value={status} onChange={(e) => update({ status: e.target.value, page: '' })} className="w-auto min-w-32" aria-label="Filter by status">
            <option value="">All statuses</option>
            {DEVICE_STATUSES.map((s) => <option key={s} value={s}>{titleCase(s)}</option>)}
          </NativeSelect>
          <NativeSelect value={siteId} onChange={(e) => update({ site: e.target.value, page: '' })} className="w-auto min-w-36" aria-label="Filter by location">
            <option value="">All locations</option>
            {sites.data?.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
          </NativeSelect>
          {filtered && <Button variant="ghost" size="sm" onClick={() => { setSearch(''); setParams({}, { replace: true }) }}><X />Clear</Button>}
          <span className="ml-auto text-xs text-muted-foreground num">{list.data ? `${list.data.totalElements} device${list.data.totalElements === 1 ? '' : 's'}` : ''}</span>
        </div>
        <DataTable columns={columns} rows={list.data?.content} rowKey={(d) => d.id} loading={list.loading} error={list.error} onRetry={list.reload}
          onRowClick={(d) => navigate(`/devices/${d.id}`)}
          rowClassName={(d) => (d.status === 'DOWN' ? 'bg-crit/[0.035]' : undefined)}
          sort={sort} onSortChange={(s) => update({ sort: s })}
          page={page} size={size} total={list.data?.totalElements} onPageChange={(p) => update({ page: String(p) })} onSizeChange={(s) => update({ size: String(s), page: '' })}
          empty={filtered
            ? <EmptyState title="No device matches these filters" action={<Button variant="outline" size="sm" onClick={() => { setSearch(''); setParams({}, { replace: true }) }}>Clear filters</Button>} />
            : <EmptyState title="No device yet" description="Add a device manually or run an authorized discovery." action={canManageDevices && <Button size="sm" asChild><Link to="/devices/new"><Plus />Add device</Link></Button>} />} />
      </Card>
      <ConnectivityTestDialog device={testing} open={!!testing} onOpenChange={(o) => !o && setTesting(null)} />
    </>
  )
}
