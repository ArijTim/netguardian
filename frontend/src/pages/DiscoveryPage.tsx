import { Ban, CheckCircle2, Download, Loader2, Play, Radar, ShieldCheck, Square } from 'lucide-react'
import { useEffect, useMemo, useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { toast } from 'sonner'
import { DataTable } from '@/components/common/DataTable'
import { PageHeader } from '@/components/common/PageHeader'
import { EmptyState, ErrorState } from '@/components/common/states'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Field, Input, NativeSelect } from '@/components/ui/input'
import { Checkbox } from '@/components/ui/primitives'
import { usePermissions } from '@/contexts/AuthContext'
import { useQuery } from '@/hooks/useQuery'
import { DEVICE_TYPE_LABEL, formatDateTime, formatMs } from '@/lib/format'
import { hostCount, parseCidr } from '@/lib/net'
import { cn } from '@/lib/utils'
import { api } from '@/services/api'
import { ApiError, errorMessage } from '@/services/errors'
import { DEVICE_TYPES, type DeviceType, type DiscoveryJob } from '@/types/api'

export default function DiscoveryPage() {
  const { canManageDevices, isAdmin } = usePermissions()
  const networks = useQuery(() => api.discovery.authorizedNetworks(), [], { enabled: canManageDevices })
  const credentials = useQuery(() => api.devices.credentials(), [], { enabled: canManageDevices })
  const sites = useQuery(() => api.devices.sites(), [])
  const jobs = useQuery(() => api.discovery.jobs(), [], { enabled: canManageDevices })
  const [jobId, setJobId] = useState<string | null>(null)

  const [form, setForm] = useState({ cidr: '', useSnmp: true, credentialId: '', timeoutMs: 1000, rateLimitPps: 20 })
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [starting, setStarting] = useState(false)

  useEffect(() => { if (!form.cidr && networks.data?.[0]) setForm((f) => ({ ...f, cidr: networks.data?.[0]?.cidr ?? '' })) }, [networks.data, form.cidr])
  useEffect(() => { if (!jobId && jobs.data?.[0]) setJobId(jobs.data[0].id) }, [jobs.data, jobId])

  const job = useQuery(() => api.discovery.job(jobId as string), [jobId], { enabled: !!jobId, refreshMs: 1000 })
  const running = job.data?.status === 'RUNNING' || job.data?.status === 'QUEUED'
  useEffect(() => { if (job.data && !running) void jobs.reload() /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [job.data?.status])

  if (!canManageDevices) return <ErrorState error={new Error('Network discovery requires the NETWORK_ADMIN role.')} />

  const parsed = parseCidr(form.cidr)
  const estimate = parsed ? hostCount(parsed) : 0

  async function start(e: FormEvent) {
    e.preventDefault()
    setErrors({})
    setStarting(true)
    try {
      const j = await api.discovery.start({ cidr: form.cidr.trim(), useSnmp: form.useSnmp, credentialId: form.useSnmp ? form.credentialId || undefined : undefined, timeoutMs: form.timeoutMs, rateLimitPps: form.rateLimitPps })
      setJobId(j.id)
      toast.success('Discovery started', { description: `${j.cidr} — ${j.totalHosts} addresses at ${form.rateLimitPps} probes/s` })
      void jobs.reload()
    } catch (err) {
      if (err instanceof ApiError && err.problem.errors) setErrors(Object.fromEntries(err.problem.errors.map((x) => [x.field, x.message])))
      toast.error(err instanceof ApiError ? err.problem.title : 'Discovery refused', { description: errorMessage(err) })
    } finally { setStarting(false) }
  }

  return (
    <>
      <PageHeader title="Network discovery" description="Find reachable hosts in administrator-approved ranges, review them, then import into the inventory." />
      <div className="mb-4 flex items-start gap-3 rounded-lg border border-primary/25 bg-primary/[0.05] px-4 py-3 text-[12.5px] animate-fade-up">
        <ShieldCheck className="mt-0.5 size-4 shrink-0 text-primary" />
        <p className="text-muted-foreground">
          <span className="font-medium text-foreground">Authorized scope only.</span> Jobs must fall inside an approved private range (max /22 per job), use ICMP echo plus an optional SNMP GET of the system group with the selected credential, and are rate-limited. No port scanning, no credential guessing.
        </p>
      </div>

      <div className="grid gap-4 xl:grid-cols-[360px_1fr]">
        <div className="space-y-4">
          <Card className="animate-fade-up">
            <CardHeader><div><CardTitle>New discovery job</CardTitle><CardDescription>Probes run from the Python collector.</CardDescription></div></CardHeader>
            <CardContent>
              <form onSubmit={start} className="space-y-4" noValidate>
                <Field label="Range (CIDR)" error={errors.cidr} hint={parsed ? `${estimate} addresses · ~${Math.ceil(estimate / form.rateLimitPps)} s at this rate` : 'e.g. 192.168.77.0/24'} htmlFor="cidr">
                  <Input id="cidr" list="authorized-ranges" value={form.cidr} onChange={(e) => setForm({ ...form, cidr: e.target.value })} className="font-mono" aria-invalid={!!errors.cidr} />
                  <datalist id="authorized-ranges">{networks.data?.map((n) => <option key={n.id} value={n.cidr}>{n.description}</option>)}</datalist>
                </Field>
                <label className="flex cursor-pointer items-center gap-2 text-[13px]"><Checkbox checked={form.useSnmp} onCheckedChange={(v) => setForm({ ...form, useSnmp: v === true })} />Query SNMP system group</label>
                {form.useSnmp && (
                  <Field label="SNMP credential" htmlFor="cred">
                    <NativeSelect id="cred" value={form.credentialId} onChange={(e) => setForm({ ...form, credentialId: e.target.value })}>
                      <option value="">Select a credential…</option>
                      {credentials.data?.map((c) => <option key={c.id} value={c.id}>{c.name} ({c.snmpVersion === 'V3' ? 'v3' : 'v2c'})</option>)}
                    </NativeSelect>
                  </Field>
                )}
                <div className="grid grid-cols-2 gap-3">
                  <Field label="Timeout (ms)" htmlFor="timeout"><Input id="timeout" type="number" min={100} max={10000} value={form.timeoutMs} onChange={(e) => setForm({ ...form, timeoutMs: Number(e.target.value) })} className="num" /></Field>
                  <Field label="Rate (probes/s)" htmlFor="rate"><Input id="rate" type="number" min={1} max={50} value={form.rateLimitPps} onChange={(e) => setForm({ ...form, rateLimitPps: Number(e.target.value) })} className="num" /></Field>
                </div>
                <Button type="submit" className="w-full" disabled={starting || running || !form.cidr}>
                  {starting ? <Loader2 className="animate-spin" /> : <Play />}{running ? 'A job is running' : 'Start discovery'}
                </Button>
              </form>
            </CardContent>
          </Card>

          <Card className="animate-fade-up" style={{ animationDelay: '60ms' }}>
            <CardHeader><div><CardTitle>Authorized networks</CardTitle><CardDescription>{isAdmin ? 'Managed in Settings.' : 'Approved by an administrator.'}</CardDescription></div>
              {isAdmin && <Link to="/settings?tab=networks" className="text-xs text-primary hover:underline">Manage</Link>}</CardHeader>
            <CardContent className="space-y-1.5">
              {networks.data?.length === 0 && <p className="text-xs text-muted-foreground">No range approved yet — discovery is disabled.</p>}
              {networks.data?.map((n) => (
                <button key={n.id} type="button" onClick={() => setForm((f) => ({ ...f, cidr: n.cidr }))} className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-md border border-border px-3 py-2 text-left hover:border-primary/50">
                  <span className="num text-[12.5px] font-medium">{n.cidr}</span><span className="truncate text-[11.5px] text-muted-foreground">{n.description}</span>
                </button>
              ))}
            </CardContent>
          </Card>

          <Card className="animate-fade-up" style={{ animationDelay: '120ms' }}>
            <CardHeader><CardTitle>Recent jobs</CardTitle></CardHeader>
            <CardContent className="space-y-1.5">
              {jobs.data?.length === 0 && <p className="text-xs text-muted-foreground">No discovery job yet.</p>}
              {jobs.data?.slice(0, 8).map((j) => (
                <button key={j.id} type="button" onClick={() => setJobId(j.id)} className={cn('flex w-full cursor-pointer items-center justify-between gap-2 rounded-md border px-3 py-2 text-left', j.id === jobId ? 'border-primary bg-accent' : 'border-border hover:border-primary/40')}>
                  <span><span className="num block text-[12.5px] font-medium">{j.cidr}</span><span className="text-[11px] text-muted-foreground">{formatDateTime(j.createdAt)}</span></span>
                  <JobStatus status={j.status} />
                </button>
              ))}
            </CardContent>
          </Card>
        </div>

        <div>
          {!jobId ? (
            <Card className="animate-fade-up"><EmptyState icon={Radar} title="No discovery job selected" description="Pick an authorized range and start a job. Discovered hosts appear here before anything is added to the inventory." className="py-20" /></Card>
          ) : job.error ? <Card><ErrorState error={job.error} onRetry={job.reload} /></Card> : job.data ? (
            <JobResults job={job.data} sites={sites.data ?? []} credentials={credentials.data ?? []} onImported={() => void job.reload()} onCancel={async () => { await api.discovery.cancel(job.data?.id as string); void job.reload(); toast('Discovery cancelled') }} />
          ) : <Card className="h-96 animate-pulse" />}
        </div>
      </div>
    </>
  )
}

function JobStatus({ status }: { status: DiscoveryJob['status'] }) {
  const v = status === 'COMPLETED' ? 'up' : status === 'FAILED' ? 'crit' : status === 'CANCELLED' ? 'outline' : 'info'
  return <Badge variant={v} className="font-mono text-[10.5px]">{status === 'RUNNING' && <Loader2 className="size-3 animate-spin" />}{status}</Badge>
}

interface Draft { selected: boolean; name: string; type: DeviceType }

function JobResults({ job, sites, credentials, onImported, onCancel }: {
  job: DiscoveryJob; sites: { id: string; name: string }[]; credentials: { id: string; name: string }[]; onImported: () => void; onCancel: () => void
}) {
  const [drafts, setDrafts] = useState<Record<string, Draft>>({})
  const [siteId, setSiteId] = useState('')
  const [credentialId, setCredentialId] = useState('')
  const [importing, setImporting] = useState(false)
  const hosts = useMemo(() => job.hosts ?? [], [job.hosts])
  const pct = job.totalHosts ? Math.round((job.scannedHosts / job.totalHosts) * 100) : 0
  const running = job.status === 'RUNNING' || job.status === 'QUEUED'

  useEffect(() => {
    setDrafts((prev) => {
      const next = { ...prev }
      for (const h of hosts) if (!next[h.id]) next[h.id] = { selected: false, name: (h.sysName ?? h.hostname?.split('.')[0] ?? `host-${h.ipAddress.replace(/\./g, '-')}`).toLowerCase(), type: h.suggestedType ?? 'LINUX_HOST' }
      return next
    })
  }, [hosts])

  const importable = hosts.filter((h) => h.status === 'NEW')
  const selected = importable.filter((h) => drafts[h.id]?.selected)
  const patch = (id: string, p: Partial<Draft>) => setDrafts((d) => ({ ...d, [id]: { ...(d[id] as Draft), ...p } }))

  async function importSelected() {
    setImporting(true)
    try {
      const created = await api.discovery.importHosts(job.id, selected.map((h) => ({ hostId: h.id, name: drafts[h.id]?.name ?? h.ipAddress, type: drafts[h.id]?.type ?? 'LINUX_HOST', siteId: siteId || undefined, credentialId: credentialId || undefined })))
      toast.success(`${created.length} device(s) imported`, { description: 'Monitoring starts on the next polling cycle.' })
      onImported()
    } catch (e) { toast.error('Import failed', { description: errorMessage(e) }) } finally { setImporting(false) }
  }

  return (
    <Card className="animate-fade-up">
      <CardHeader className="flex-wrap">
        <div>
          <CardTitle className="flex items-center gap-2"><span className="num">{job.cidr}</span><JobStatus status={job.status} /></CardTitle>
          <CardDescription className="num">{job.scannedHosts}/{job.totalHosts} probed · {job.foundHosts} responding{job.useSnmp ? ' · SNMP on' : ''}{job.finishedAt ? ` · finished ${formatDateTime(job.finishedAt)}` : ''}</CardDescription>
        </div>
        {running && <Button variant="outline" size="sm" onClick={onCancel}><Square />Cancel</Button>}
      </CardHeader>
      <div className="px-4 pb-3">
        <div className="h-1.5 overflow-hidden rounded-full bg-muted" role="progressbar" aria-valuenow={pct} aria-valuemin={0} aria-valuemax={100} aria-label="Discovery progress">
          <div className={cn('h-full rounded-full transition-[width] duration-700', job.status === 'COMPLETED' ? 'bg-up' : job.status === 'CANCELLED' ? 'bg-unknown' : 'bg-primary')} style={{ width: `${pct}%` }} />
        </div>
      </div>
      {importable.length > 0 && (
        <div className="flex flex-wrap items-center gap-2 border-y border-border bg-muted/30 px-4 py-2.5">
          <span className="text-xs text-muted-foreground num">{selected.length} selected</span>
          <NativeSelect value={siteId} onChange={(e) => setSiteId(e.target.value)} className="h-8 w-auto text-xs" aria-label="Site for imported devices">
            <option value="">Site: none</option>{sites.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
          </NativeSelect>
          <NativeSelect value={credentialId} onChange={(e) => setCredentialId(e.target.value)} className="h-8 w-auto text-xs" aria-label="SNMP credential for imported devices">
            <option value="">Credential: none</option>{credentials.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}
          </NativeSelect>
          <Button size="sm" className="ml-auto" disabled={!selected.length || importing} onClick={importSelected}><Download />Import {selected.length || ''} into inventory</Button>
        </div>
      )}
      <DataTable rows={hosts} rowKey={(h) => h.id} dense
        empty={<EmptyState icon={running ? Loader2 : Ban} title={running ? 'Probing…' : 'No host answered'} description={running ? 'Responding hosts appear as they are found.' : 'Nothing in this range replied to ICMP within the timeout.'} />}
        columns={[
          { key: 'sel', header: <span className="sr-only">Select</span>, className: 'w-8', cell: (h) => h.status === 'NEW' ? <Checkbox checked={drafts[h.id]?.selected ?? false} onCheckedChange={(v) => patch(h.id, { selected: v === true })} aria-label={`Select ${h.ipAddress}`} /> : null },
          { key: 'ip', header: 'IP address', cell: (h) => <span className="num text-[12.5px]">{h.ipAddress}</span> },
          { key: 'rtt', header: 'RTT', cell: (h) => <span className="num text-xs">{formatMs(h.rttMs)}</span> },
          { key: 'id', header: 'Identification', cell: (h) => <span className="block max-w-72"><span className="block truncate text-[12.5px]">{h.sysName ?? h.hostname ?? <span className="text-muted-foreground">no name</span>}</span><span className="block truncate text-[11px] text-muted-foreground">{h.sysDescr ?? (h.vendor ? h.vendor : 'No SNMP answer')}</span></span> },
          { key: 'type', header: 'Type', cell: (h) => h.status === 'NEW' ? (
            <NativeSelect value={drafts[h.id]?.type ?? 'LINUX_HOST'} onChange={(e) => patch(h.id, { type: e.target.value as DeviceType })} className="h-7 w-36 text-xs" aria-label={`Type for ${h.ipAddress}`}>
              {DEVICE_TYPES.map((t) => <option key={t} value={t}>{DEVICE_TYPE_LABEL[t]}</option>)}
            </NativeSelect>
          ) : <span className="text-xs text-muted-foreground">{h.suggestedType ? DEVICE_TYPE_LABEL[h.suggestedType] : '—'}</span> },
          { key: 'conf', header: 'Confidence', hideBelow: 'lg', cell: (h) => h.typeConfidence ? <Badge variant={h.typeConfidence === 'HIGH' ? 'up' : h.typeConfidence === 'MEDIUM' ? 'warn' : 'outline'}>{h.typeConfidence.toLowerCase()}</Badge> : <span className="text-xs text-muted-foreground">unknown</span> },
          { key: 'name', header: 'Name in inventory', cell: (h) => h.status === 'NEW' ? <Input value={drafts[h.id]?.name ?? ''} onChange={(e) => patch(h.id, { name: e.target.value })} className="h-7 w-40 font-mono text-xs" aria-label={`Name for ${h.ipAddress}`} /> : null },
          { key: 'status', header: 'Status', cell: (h) => h.status === 'ALREADY_KNOWN' ? <Badge variant="outline">in inventory</Badge> : h.status === 'IMPORTED' ? <Badge variant="up"><CheckCircle2 className="size-3" />imported</Badge> : <Badge variant="info">new</Badge> },
        ]} />
    </Card>
  )
}
