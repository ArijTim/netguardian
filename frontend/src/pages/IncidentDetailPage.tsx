import { AlertOctagon, ArrowLeft, ArrowRight, BellRing, CheckCircle2, CircleDot, Clock, Gauge, Link2, MessageSquare, PlayCircle, Send, UserPlus, Lock, RotateCcw, Eye } from 'lucide-react'
import { useEffect, useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router'
import { toast } from 'sonner'
import { DataSourceBadge, IncidentStatusBadge, SeverityBadge } from '@/components/common/badges'
import { KeyValue, PageHeader } from '@/components/common/PageHeader'
import { ErrorState } from '@/components/common/states'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Field, NativeSelect, Textarea } from '@/components/ui/input'
import { Dialog, DialogContent, DialogFooter, DropdownMenu, DropdownMenuContent, DropdownMenuLabel, DropdownMenuRadioGroup, DropdownMenuRadioItem, DropdownMenuTrigger } from '@/components/ui/overlays'
import { Skeleton } from '@/components/ui/primitives'
import { useAuth, usePermissions } from '@/contexts/AuthContext'
import { useQuery } from '@/hooks/useQuery'
import { formatDateTime, formatDuration, formatRelative, incidentRef, titleCase } from '@/lib/format'
import { cn } from '@/lib/utils'
import { api } from '@/services/api'
import { errorMessage } from '@/services/errors'
import { INCIDENT_TRANSITIONS } from '@/services/types'
import { SEVERITIES, type IncidentDetail, type IncidentStatus, type Severity, type TimelineEvent } from '@/types/api'

const ACTION: Record<IncidentStatus, { label: string; icon: typeof CheckCircle2 }> = {
  OPEN: { label: 'Reopen', icon: RotateCcw },
  ACKNOWLEDGED: { label: 'Acknowledge', icon: Eye },
  IN_PROGRESS: { label: 'Start work', icon: PlayCircle },
  RESOLVED: { label: 'Resolve', icon: CheckCircle2 },
  CLOSED: { label: 'Close', icon: Lock },
}

export default function IncidentDetailPage() {
  const { id = '' } = useParams()
  const { user } = useAuth()
  const { canOperate } = usePermissions()
  const inc = useQuery(() => api.incidents.get(id), [id], { refreshMs: 30_000 })
  const users = useQuery(() => api.users.assignable(), [], { enabled: canOperate })
  const [busy, setBusy] = useState(false)
  const [resolveOpen, setResolveOpen] = useState(false)
  const [note, setNote] = useState('')
  const [comment, setComment] = useState('')
  const [, setNow] = useState(Date.now())
  useEffect(() => { const t = setInterval(() => setNow(Date.now()), 1000); return () => clearInterval(t) }, [])

  if (inc.error) return <ErrorState error={inc.error} onRetry={inc.reload} />
  const i = inc.data
  const closed = i?.status === 'CLOSED'

  async function run(fn: () => Promise<IncidentDetail>, success: string) {
    setBusy(true)
    try { inc.setData(await fn()); toast.success(success) } catch (e) { toast.error('Action failed', { description: errorMessage(e) }) } finally { setBusy(false) }
  }
  const transition = (s: IncidentStatus, n?: string) => run(() => api.incidents.changeStatus(id, s, n), `Incident ${s.replace('_', ' ').toLowerCase()}`)
  async function addComment(e: FormEvent) {
    e.preventDefault()
    if (!comment.trim()) return
    setBusy(true)
    try { await api.incidents.addComment(id, comment); setComment(''); await inc.reload(); toast.success('Comment added') } catch (err) { toast.error('Could not add comment', { description: errorMessage(err) }) } finally { setBusy(false) }
  }

  const liveDuration = i ? Math.round(((i.resolvedAt ? Date.parse(i.resolvedAt) : Date.now()) - Date.parse(i.openedAt)) / 1000) : 0
  const next = i ? INCIDENT_TRANSITIONS[i.status] : []

  return (
    <>
      <PageHeader
        eyebrow={<Link to="/incidents" className="inline-flex items-center gap-1 hover:text-foreground"><ArrowLeft className="size-3" />Alerts & incidents</Link>}
        title={i ? <span className="flex flex-wrap items-center gap-2.5"><span className="num text-muted-foreground">{incidentRef(i.number)}</span>{i.title}</span> : <Skeleton className="h-7 w-96" />}
        description={i && <span className="flex flex-wrap items-center gap-2"><SeverityBadge severity={i.severity} /><IncidentStatusBadge status={i.status} /><span>{i.origin === 'AUTOMATIC' ? 'Raised automatically by monitoring' : `Opened by ${i.createdBy}`} · {formatRelative(i.openedAt)}</span></span>}
        actions={i && canOperate && !closed && <>
          {next.map((s) => {
            const A = ACTION[s]
            return <Button key={s} variant={s === 'RESOLVED' ? 'default' : 'outline'} disabled={busy} onClick={() => (s === 'RESOLVED' ? setResolveOpen(true) : void transition(s))}><A.icon />{s === 'IN_PROGRESS' && i.status === 'RESOLVED' ? 'Reopen' : A.label}</Button>
          })}
          <DropdownMenu>
            <DropdownMenuTrigger asChild><Button variant="outline" disabled={busy}><Gauge />Severity</Button></DropdownMenuTrigger>
            <DropdownMenuContent align="end">
              <DropdownMenuLabel>Change severity</DropdownMenuLabel>
              <DropdownMenuRadioGroup value={i.severity} onValueChange={(v) => void run(() => api.incidents.changeSeverity(id, v as Severity), 'Severity updated')}>
                {SEVERITIES.map((s) => <DropdownMenuRadioItem key={s} value={s}>{titleCase(s)}</DropdownMenuRadioItem>)}
              </DropdownMenuRadioGroup>
            </DropdownMenuContent>
          </DropdownMenu>
        </>} />

      {!i ? <Skeleton className="h-96" /> : (
        <div className="grid gap-4 xl:grid-cols-[minmax(0,1fr)_380px]">
          <div className="space-y-4">
            <Card className="animate-fade-up">
              <CardHeader><CardTitle>Description</CardTitle></CardHeader>
              <CardContent className="space-y-3">
                <p className="whitespace-pre-wrap text-[13.5px] leading-relaxed">{i.description ?? <span className="text-muted-foreground">No description.</span>}</p>
                {i.resolutionNote && (
                  <div className="rounded-md border border-up/30 bg-up/5 p-3 text-[13px]"><div className="mb-1 flex items-center gap-1.5 text-xs font-semibold text-[#047857] dark:text-up"><CheckCircle2 className="size-3.5" />Resolution</div>{i.resolutionNote}</div>
                )}
              </CardContent>
            </Card>

            <Card className="animate-fade-up" style={{ animationDelay: '50ms' }}>
              <CardHeader><CardTitle className="flex items-center gap-2"><BellRing className="size-4 text-muted-foreground" />Linked alerts</CardTitle><span className="num text-xs text-muted-foreground">{i.alerts.length}</span></CardHeader>
              <CardContent className="space-y-2">
                {i.alerts.length === 0 && <p className="text-xs text-muted-foreground">No alert linked — this incident was opened manually.</p>}
                {i.alerts.map((a) => (
                  <div key={a.id} className="flex flex-wrap items-center gap-2 rounded-md border border-border p-2.5">
                    <SeverityBadge severity={a.severity} />
                    <span className="min-w-0 flex-1"><span className="block truncate text-[13px] font-medium">{a.title}</span><span className="font-mono text-[11px] text-muted-foreground">{a.source} · {a.metricKey ?? 'status'}{a.observedValue !== undefined ? ` = ${a.observedValue}` : ''} · {a.occurrenceCount}× · last {formatRelative(a.lastSeenAt)}</span></span>
                    <IncidentStatusBadge status={a.status} /><DataSourceBadge source={a.dataSource} />
                  </div>
                ))}
              </CardContent>
            </Card>

            <Card className="animate-fade-up" style={{ animationDelay: '100ms' }}>
              <CardHeader><CardTitle className="flex items-center gap-2"><MessageSquare className="size-4 text-muted-foreground" />Comments</CardTitle><span className="num text-xs text-muted-foreground">{i.comments.length}</span></CardHeader>
              <CardContent className="space-y-3">
                {i.comments.length === 0 && <p className="text-xs text-muted-foreground">No comment yet.</p>}
                {i.comments.map((c) => (
                  <div key={c.id} className="flex gap-3">
                    <span className="grid size-8 shrink-0 place-items-center rounded-full bg-muted font-mono text-[10.5px] font-semibold uppercase">{c.authorUsername.slice(0, 2)}</span>
                    <div className="min-w-0 flex-1 rounded-lg border border-border bg-muted/30 px-3 py-2">
                      <div className="mb-0.5 flex items-center gap-2 text-[11.5px]"><span className="font-mono font-medium">{c.authorUsername}</span><span className="text-muted-foreground" title={formatDateTime(c.createdAt, true)}>{formatRelative(c.createdAt)}</span></div>
                      <p className="whitespace-pre-wrap text-[13px] leading-relaxed">{c.body}</p>
                    </div>
                  </div>
                ))}
                {canOperate && !closed && (
                  <form onSubmit={addComment} className="flex gap-3 pt-1">
                    <span className="grid size-8 shrink-0 place-items-center rounded-full bg-primary/15 font-mono text-[10.5px] font-semibold uppercase text-primary">{user?.username.slice(0, 2)}</span>
                    <div className="flex-1 space-y-2">
                      <Textarea value={comment} onChange={(e) => setComment(e.target.value)} placeholder="Add an update, finding or next step…" maxLength={5000} aria-label="New comment"
                        onKeyDown={(e) => { if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) void addComment(e) }} />
                      <div className="flex items-center justify-between"><span className="text-[11px] text-muted-foreground">Ctrl + Enter to post</span><Button type="submit" size="sm" disabled={busy || !comment.trim()}><Send />Comment</Button></div>
                    </div>
                  </form>
                )}
              </CardContent>
            </Card>
          </div>

          <div className="space-y-4">
            <Card className="animate-fade-up" style={{ animationDelay: '40ms' }}>
              <CardHeader><CardTitle>Details</CardTitle></CardHeader>
              <CardContent className="space-y-4">
                <div className="flex items-center gap-3 rounded-lg border border-border bg-muted/30 p-3">
                  <Clock className={cn('size-5', i.resolvedAt ? 'text-up' : 'text-warn')} />
                  <div><div className="num text-xl font-semibold">{formatDuration(liveDuration)}</div><div className="text-[11px] text-muted-foreground">{i.resolvedAt ? 'time to resolution' : 'open for'}</div></div>
                </div>
                <KeyValue items={[
                  ['Device', i.deviceId ? <Link to={`/devices/${i.deviceId}`} className="font-mono text-primary hover:underline">{i.deviceName}</Link> : '—'],
                  ['Assignee', canOperate && !closed ? (
                    <NativeSelect value={i.assignee?.id ?? ''} disabled={busy} onChange={(e) => void run(() => api.incidents.assign(id, e.target.value || null), e.target.value ? 'Incident assigned' : 'Incident unassigned')} className="h-8 text-xs" aria-label="Assignee">
                      <option value="">Unassigned</option>
                      {users.data?.map((u) => <option key={u.id} value={u.id}>{u.fullName}</option>)}
                    </NativeSelect>
                  ) : i.assignee?.fullName ?? 'Unassigned'],
                  ['Origin', i.origin === 'AUTOMATIC' ? 'Monitoring rule' : 'Manual'],
                  ['Opened', <span className="num text-xs">{formatDateTime(i.openedAt, true)}</span>],
                  ['Acknowledged', <span className="num text-xs">{formatDateTime(i.acknowledgedAt, true)}</span>],
                  ['Resolved', <span className="num text-xs">{formatDateTime(i.resolvedAt, true)}</span>],
                  ['Closed', <span className="num text-xs">{formatDateTime(i.closedAt, true)}</span>],
                ]} />
                {canOperate && !closed && !i.assignee && user && (
                  <Button variant="outline" size="sm" className="w-full" disabled={busy} onClick={() => void run(() => api.incidents.assign(id, user.id), 'Assigned to you')}><UserPlus />Assign to me</Button>
                )}
              </CardContent>
            </Card>

            <Card className="animate-fade-up" style={{ animationDelay: '90ms' }}>
              <CardHeader><CardTitle>Timeline</CardTitle><span className="num text-xs text-muted-foreground">{i.timeline.length} events</span></CardHeader>
              <CardContent>
                <ol className="relative ml-1.5 space-y-4 border-l border-border pl-5">
                  {[...i.timeline].reverse().map((e) => <TimelineItem key={e.id} e={e} />)}
                </ol>
              </CardContent>
            </Card>
          </div>
        </div>
      )}

      <Dialog open={resolveOpen} onOpenChange={setResolveOpen}>
        <DialogContent title="Resolve incident" description="Describe the root cause or the fix — it is shown on the incident and used in reports.">
          <Field label="Resolution note" htmlFor="res-note"><Textarea id="res-note" autoFocus value={note} onChange={(e) => setNote(e.target.value)} placeholder="Replaced faulty patch cable on sw-access-02 Gi1/0/5" /></Field>
          <DialogFooter>
            <Button variant="outline" onClick={() => setResolveOpen(false)}>Cancel</Button>
            <Button disabled={busy || !note.trim()} onClick={async () => { await transition('RESOLVED', note.trim()); setResolveOpen(false); setNote('') }}><CheckCircle2 />Resolve</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  )
}

const EVENT_ICON: Record<TimelineEvent['type'], typeof CircleDot> = {
  CREATED: AlertOctagon, STATUS_CHANGED: ArrowRight, SEVERITY_CHANGED: Gauge, ASSIGNED: UserPlus, UNASSIGNED: UserPlus,
  COMMENTED: MessageSquare, ALERT_LINKED: Link2, ALERT_RESOLVED: CheckCircle2,
}

function TimelineItem({ e }: { e: TimelineEvent }) {
  const Icon = EVENT_ICON[e.type]
  const text = (() => {
    switch (e.type) {
      case 'CREATED': return <>opened the incident{e.details?.origin === 'AUTOMATIC' ? ' (automatic)' : ''}</>
      case 'STATUS_CHANGED': return <>changed status <span className="font-mono text-[11px]">{e.fromValue} → {e.toValue}</span>{typeof e.details?.note === 'string' && <span className="block text-muted-foreground">“{e.details.note}”</span>}</>
      case 'SEVERITY_CHANGED': return <>changed severity <span className="font-mono text-[11px]">{e.fromValue} → {e.toValue}</span></>
      case 'ASSIGNED': return <>assigned to <span className="font-mono">{e.toValue}</span></>
      case 'UNASSIGNED': return <>removed assignee <span className="font-mono">{e.fromValue}</span></>
      case 'COMMENTED': return <>added a comment</>
      case 'ALERT_LINKED': return <>linked alert “{String(e.details?.title ?? '')}”</>
      case 'ALERT_RESOLVED': return <>alert cleared “{String(e.details?.title ?? '')}”</>
    }
  })()
  const tone = e.type === 'STATUS_CHANGED' && e.toValue === 'RESOLVED' ? 'bg-up text-white' : e.type === 'CREATED' ? 'bg-crit text-white' : 'bg-card text-muted-foreground border border-border'
  return (
    <li className="relative text-[12.5px]">
      <span className={cn('absolute -left-[31px] top-0 grid size-5 place-items-center rounded-full ring-4 ring-card', tone)}><Icon className="size-3" /></span>
      <div><span className="font-mono font-medium">{e.actor}</span> {text}</div>
      <div className="num text-[11px] text-muted-foreground">{formatDateTime(e.occurredAt, true)}</div>
    </li>
  )
}
