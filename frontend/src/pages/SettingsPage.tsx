import { KeyRound, Network, Pencil, Plus, ScrollText, ServerCog, ShieldCheck, SlidersHorizontal, Trash2, User as UserIcon, Users } from 'lucide-react'
import { useEffect, useState, type FormEvent } from 'react'
import { useSearchParams } from 'react-router'
import { toast } from 'sonner'
import { useConfirm } from '@/components/common/ConfirmDialog'
import { DataTable } from '@/components/common/DataTable'
import { SeverityBadge } from '@/components/common/badges'
import { KeyValue, PageHeader } from '@/components/common/PageHeader'
import { EmptyState, ErrorState } from '@/components/common/states'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Field, Input, NativeSelect } from '@/components/ui/input'
import { Dialog, DialogContent, DialogFooter } from '@/components/ui/overlays'
import { Checkbox, Switch, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/primitives'
import { useAuth, usePermissions } from '@/contexts/AuthContext'
import { RANGE_OPTIONS, usePrefs, type Theme } from '@/contexts/PreferencesContext'
import { useQuery } from '@/hooks/useQuery'
import { DEVICE_TYPE_LABEL, formatDateTime, formatRelative, titleCase } from '@/lib/format'
import { api, USE_MOCKS } from '@/services/api'
import { ApiError, errorMessage } from '@/services/errors'
import { DEVICE_TYPES, SEVERITIES, type Comparator, type CredentialRequest, type MonitoringRule, type Role, type User } from '@/types/api'

const fieldErrors = (e: unknown) => (e instanceof ApiError && e.problem.errors ? Object.fromEntries(e.problem.errors.map((x) => [x.field, x.message])) : {})

export default function SettingsPage() {
  const [params, setParams] = useSearchParams()
  const { isAdmin, canManageDevices } = usePermissions()
  const tab = params.get('tab') ?? 'profile'
  return (
    <>
      <PageHeader title="Settings" description="Your profile, platform users, SNMP credentials, alert rules and discovery scope." />
      <Tabs value={tab} onValueChange={(t) => setParams({ tab: t }, { replace: true })}>
        <TabsList>
          <TabsTrigger value="profile"><UserIcon />Profile</TabsTrigger>
          {isAdmin && <TabsTrigger value="users"><Users />Users & roles</TabsTrigger>}
          {canManageDevices && <TabsTrigger value="credentials"><KeyRound />SNMP credentials</TabsTrigger>}
          <TabsTrigger value="rules"><SlidersHorizontal />Alert rules</TabsTrigger>
          {canManageDevices && <TabsTrigger value="networks"><Network />Authorized networks</TabsTrigger>}
          {isAdmin && <TabsTrigger value="audit"><ScrollText />Audit log</TabsTrigger>}
          <TabsTrigger value="system"><ServerCog />System</TabsTrigger>
        </TabsList>
        <TabsContent value="profile"><ProfileTab /></TabsContent>
        {isAdmin && <TabsContent value="users"><UsersTab /></TabsContent>}
        {canManageDevices && <TabsContent value="credentials"><CredentialsTab /></TabsContent>}
        <TabsContent value="rules"><RulesTab /></TabsContent>
        {canManageDevices && <TabsContent value="networks"><NetworksTab /></TabsContent>}
        {isAdmin && <TabsContent value="audit"><AuditTab /></TabsContent>}
        <TabsContent value="system"><SystemTab /></TabsContent>
      </Tabs>
    </>
  )
}

// ------------------------------------------------------------------ profile
function ProfileTab() {
  const { user, refreshUser } = useAuth()
  const { theme, setTheme, rangeKey, setRange } = usePrefs()
  const [form, setForm] = useState({ fullName: user?.fullName ?? '', email: user?.email ?? '' })
  const [pw, setPw] = useState({ current: '', next: '', confirm: '' })
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [saving, setSaving] = useState(false)
  if (!user) return null

  async function saveProfile(e: FormEvent) {
    e.preventDefault(); setSaving(true)
    try { await api.auth.updateMe({ fullName: form.fullName, email: form.email, preferences: { theme, defaultRange: rangeKey } }); await refreshUser(); toast.success('Profile saved') }
    catch (err) { toast.error('Could not save profile', { description: errorMessage(err) }) } finally { setSaving(false) }
  }
  async function changePassword(e: FormEvent) {
    e.preventDefault(); setErrors({})
    if (pw.next !== pw.confirm) { setErrors({ confirm: 'Passwords do not match' }); return }
    try { await api.auth.changePassword(pw.current, pw.next); setPw({ current: '', next: '', confirm: '' }); toast.success('Password changed') }
    catch (err) { setErrors(fieldErrors(err)); toast.error('Password not changed', { description: errorMessage(err) }) }
  }

  return (
    <div className="grid gap-4 xl:grid-cols-2">
      <Card>
        <CardHeader><div><CardTitle>Profile</CardTitle><CardDescription>Roles: {user.roles.map((r) => <Badge key={r} variant="outline" className="ml-1 font-mono">{r}</Badge>)}</CardDescription></div></CardHeader>
        <CardContent>
          <form onSubmit={saveProfile} className="space-y-4">
            <Field label="Username" htmlFor="p-user"><Input id="p-user" value={user.username} disabled className="font-mono" /></Field>
            <Field label="Full name" htmlFor="p-name"><Input id="p-name" value={form.fullName} onChange={(e) => setForm({ ...form, fullName: e.target.value })} /></Field>
            <Field label="Email" htmlFor="p-mail"><Input id="p-mail" type="email" value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} /></Field>
            <div className="grid gap-4 sm:grid-cols-2">
              <Field label="Theme" htmlFor="p-theme"><NativeSelect id="p-theme" value={theme} onChange={(e) => setTheme(e.target.value as Theme)}><option value="light">Light</option><option value="dark">Dark</option><option value="system">System</option></NativeSelect></Field>
              <Field label="Default time range" htmlFor="p-range"><NativeSelect id="p-range" value={rangeKey === 'custom' ? '24h' : rangeKey} onChange={(e) => setRange(e.target.value as typeof rangeKey)}>{RANGE_OPTIONS.map((r) => <option key={r.key} value={r.key}>{r.label}</option>)}</NativeSelect></Field>
            </div>
            <div className="flex justify-end"><Button type="submit" disabled={saving}>{saving ? 'Saving…' : 'Save profile'}</Button></div>
          </form>
        </CardContent>
      </Card>
      <Card>
        <CardHeader><div><CardTitle>Change password</CardTitle><CardDescription>At least 12 characters including a letter and a digit. Stored as a BCrypt hash.</CardDescription></div></CardHeader>
        <CardContent>
          <form onSubmit={changePassword} className="space-y-4">
            <Field label="Current password" error={errors.currentPassword} htmlFor="pw-cur"><Input id="pw-cur" type="password" autoComplete="current-password" value={pw.current} onChange={(e) => setPw({ ...pw, current: e.target.value })} /></Field>
            <Field label="New password" error={errors.newPassword} htmlFor="pw-new"><Input id="pw-new" type="password" autoComplete="new-password" value={pw.next} onChange={(e) => setPw({ ...pw, next: e.target.value })} /></Field>
            <Field label="Confirm new password" error={errors.confirm} htmlFor="pw-conf"><Input id="pw-conf" type="password" autoComplete="new-password" value={pw.confirm} onChange={(e) => setPw({ ...pw, confirm: e.target.value })} /></Field>
            <div className="flex justify-end"><Button type="submit" disabled={!pw.current || !pw.next}>Change password</Button></div>
          </form>
        </CardContent>
      </Card>
    </div>
  )
}

// ------------------------------------------------------------------ users
const ROLES: Role[] = ['ADMIN', 'NETWORK_ADMIN', 'NETWORK_OPERATOR', 'VIEWER']
function UsersTab() {
  const users = useQuery(() => api.users.list(), [])
  const { user: me } = useAuth()
  const confirm = useConfirm()
  const [editing, setEditing] = useState<User | 'new' | null>(null)

  async function remove(u: User) {
    if (!(await confirm({ title: `Delete ${u.username}?`, description: 'The account is removed immediately; incident history keeps the username.', confirmLabel: 'Delete user', destructive: true }))) return
    try { await api.users.remove(u.id); toast.success('User deleted'); void users.reload() } catch (e) { toast.error('Delete failed', { description: errorMessage(e) }) }
  }
  return (
    <Card>
      <div className="flex items-center justify-between border-b border-border px-4 py-3"><span className="text-[13px] font-semibold">Users</span><Button size="sm" onClick={() => setEditing('new')}><Plus />Add user</Button></div>
      <DataTable rows={users.data?.content} rowKey={(u) => u.id} loading={users.loading} error={users.error} onRetry={users.reload}
        columns={[
          { key: 'u', header: 'User', cell: (u) => <span><span className="font-medium">{u.fullName}</span><span className="block font-mono text-[11px] text-muted-foreground">{u.username} · {u.email}</span></span> },
          { key: 'r', header: 'Roles', cell: (u) => <span className="flex flex-wrap gap-1">{u.roles.map((r) => <Badge key={r} variant={r === 'ADMIN' ? 'crit' : r === 'NETWORK_ADMIN' ? 'info' : r === 'NETWORK_OPERATOR' ? 'up' : 'outline'} className="font-mono text-[10px]">{r}</Badge>)}</span> },
          { key: 's', header: 'State', cell: (u) => u.enabled ? <Badge variant="up">active</Badge> : <Badge variant="outline">disabled</Badge> },
          { key: 'l', header: 'Last login', hideBelow: 'md', cell: (u) => <span className="text-xs text-muted-foreground">{formatRelative(u.lastLoginAt)}</span> },
          { key: 'a', header: <span className="sr-only">Actions</span>, className: 'text-right', cell: (u) => <span className="flex justify-end gap-1">
            <Button variant="ghost" size="icon-sm" onClick={() => setEditing(u)} aria-label={`Edit ${u.username}`}><Pencil /></Button>
            {u.id !== me?.id && <Button variant="ghost" size="icon-sm" onClick={() => void remove(u)} aria-label={`Delete ${u.username}`} className="text-crit"><Trash2 /></Button>}
          </span> },
        ]} />
      <UserDialog user={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); void users.reload() }} />
    </Card>
  )
}
function UserDialog({ user, onClose, onSaved }: { user: User | 'new' | null; onClose: () => void; onSaved: () => void }) {
  const isNew = user === 'new'
  const [form, setForm] = useState({ username: '', email: '', fullName: '', password: '', enabled: true, roles: ['VIEWER'] as Role[] })
  const [errors, setErrors] = useState<Record<string, string>>({})
  useEffect(() => {
    setErrors({})
    if (user && user !== 'new') setForm({ username: user.username, email: user.email, fullName: user.fullName, password: '', enabled: user.enabled, roles: user.roles })
    else setForm({ username: '', email: '', fullName: '', password: '', enabled: true, roles: ['VIEWER'] })
  }, [user])
  async function save(e: FormEvent) {
    e.preventDefault()
    try {
      if (isNew) await api.users.create(form)
      else if (user) await api.users.update(user.id, { email: form.email, fullName: form.fullName, enabled: form.enabled, roles: form.roles })
      toast.success(isNew ? 'User created' : 'User updated'); onSaved()
    } catch (err) { setErrors(fieldErrors(err)); toast.error('Could not save user', { description: errorMessage(err) }) }
  }
  return (
    <Dialog open={!!user} onOpenChange={(o) => !o && onClose()}>
      <DialogContent title={isNew ? 'Add user' : `Edit ${form.username}`}>
        <form onSubmit={save} className="space-y-4">
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label="Username" error={errors.username} htmlFor="u-name"><Input id="u-name" value={form.username} disabled={!isNew} onChange={(e) => setForm({ ...form, username: e.target.value })} className="font-mono" /></Field>
            <Field label="Full name" htmlFor="u-full"><Input id="u-full" value={form.fullName} onChange={(e) => setForm({ ...form, fullName: e.target.value })} /></Field>
          </div>
          <Field label="Email" htmlFor="u-mail"><Input id="u-mail" type="email" value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} /></Field>
          {isNew && <Field label="Initial password" hint="The user should change it at first login." htmlFor="u-pw"><Input id="u-pw" type="password" autoComplete="new-password" value={form.password} onChange={(e) => setForm({ ...form, password: e.target.value })} /></Field>}
          <Field label="Roles" error={errors.roles}>
            <div className="grid grid-cols-2 gap-2">
              {ROLES.map((r) => (
                <label key={r} className="flex cursor-pointer items-center gap-2 rounded-md border border-border px-2.5 py-2 text-xs">
                  <Checkbox checked={form.roles.includes(r)} onCheckedChange={(v) => setForm({ ...form, roles: v ? [...form.roles, r] : form.roles.filter((x) => x !== r) })} /><span className="font-mono">{r}</span>
                </label>
              ))}
            </div>
          </Field>
          <label className="flex items-center gap-2 text-[13px]"><Switch checked={form.enabled} onCheckedChange={(v) => setForm({ ...form, enabled: v })} />Account enabled</label>
          <DialogFooter><Button type="button" variant="outline" onClick={onClose}>Cancel</Button><Button type="submit">Save</Button></DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}

// ------------------------------------------------------------------ credentials
function CredentialsTab() {
  const creds = useQuery(() => api.devices.credentials(), [])
  const confirm = useConfirm()
  const [open, setOpen] = useState(false)
  async function remove(id: string, name: string) {
    if (!(await confirm({ title: `Delete credential ${name}?`, description: 'Devices using it must be reassigned first.', confirmLabel: 'Delete', destructive: true }))) return
    try { await api.devices.removeCredential(id); toast.success('Credential deleted'); void creds.reload() } catch (e) { toast.error('Delete refused', { description: errorMessage(e) }) }
  }
  return (
    <Card>
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border px-4 py-3">
        <span className="flex items-center gap-2 text-[13px] font-semibold"><ShieldCheck className="size-4 text-up" />SNMP credentials <span className="font-normal text-muted-foreground">— secrets are encrypted (AES-256-GCM) and never returned by the API</span></span>
        <Button size="sm" onClick={() => setOpen(true)}><Plus />Add credential</Button>
      </div>
      <DataTable rows={creds.data} rowKey={(c) => c.id} loading={creds.loading} error={creds.error} onRetry={creds.reload}
        empty={<EmptyState icon={KeyRound} title="No SNMP credential" description="Devices without a credential are monitored over ICMP only." />}
        columns={[
          { key: 'n', header: 'Name', cell: (c) => <span className="font-mono font-medium">{c.name}</span> },
          { key: 'v', header: 'Version', cell: (c) => <Badge variant={c.snmpVersion === 'V3' ? 'up' : 'warn'} className="font-mono">{c.snmpVersion === 'V3' ? 'v3' : 'v2c'}</Badge> },
          { key: 'd', header: 'Settings', cell: (c) => <span className="font-mono text-[11.5px] text-muted-foreground">{c.snmpVersion === 'V3' ? `${c.v3Username} · ${c.securityLevel} · ${c.authProtocol ?? '-'}/${c.privProtocol ?? '-'}` : 'community'} · udp/{c.port}</span> },
          { key: 's', header: 'Secrets', hideBelow: 'md', cell: (c) => <span className="font-mono text-[11.5px]">{[c.hasCommunity && 'community', c.hasAuthKey && 'auth key', c.hasPrivKey && 'priv key'].filter(Boolean).join(', ')} ••••••</span> },
          { key: 'u', header: 'Used by', cell: (c) => <span className="num text-xs">{c.usedByDevices} device{c.usedByDevices === 1 ? '' : 's'}</span> },
          { key: 'a', header: <span className="sr-only">Actions</span>, className: 'text-right', cell: (c) => <Button variant="ghost" size="icon-sm" className="text-crit" onClick={() => void remove(c.id, c.name)} aria-label={`Delete ${c.name}`}><Trash2 /></Button> },
        ]} />
      <CredentialDialog open={open} onOpenChange={setOpen} onSaved={() => { setOpen(false); void creds.reload() }} />
    </Card>
  )
}
function CredentialDialog({ open, onOpenChange, onSaved }: { open: boolean; onOpenChange: (o: boolean) => void; onSaved: () => void }) {
  const empty: CredentialRequest = { name: '', snmpVersion: 'V3', port: 161, securityLevel: 'AUTH_PRIV', authProtocol: 'SHA256', privProtocol: 'AES128' }
  const [f, setF] = useState<CredentialRequest>(empty)
  const [errors, setErrors] = useState<Record<string, string>>({})
  useEffect(() => { if (open) { setF(empty); setErrors({}) } /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [open])
  async function save(e: FormEvent) {
    e.preventDefault()
    try { await api.devices.createCredential(f); toast.success('Credential stored', { description: 'Secrets were encrypted and cannot be displayed again.' }); onSaved() }
    catch (err) { setErrors(fieldErrors(err)); toast.error('Could not save credential', { description: errorMessage(err) }) }
  }
  const v3 = f.snmpVersion === 'V3'
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title="Add SNMP credential" description="Write-only: secrets are sent once over TLS, encrypted at rest and never shown again.">
        <form onSubmit={save} className="space-y-4" autoComplete="off">
          <div className="grid gap-4 sm:grid-cols-[1fr_120px_90px]">
            <Field label="Name" error={errors.name} htmlFor="c-name"><Input id="c-name" value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} className="font-mono" /></Field>
            <Field label="Version" htmlFor="c-ver"><NativeSelect id="c-ver" value={f.snmpVersion} onChange={(e) => setF({ ...f, snmpVersion: e.target.value as 'V2C' | 'V3' })}><option value="V3">SNMP v3</option><option value="V2C">SNMP v2c</option></NativeSelect></Field>
            <Field label="Port" htmlFor="c-port"><Input id="c-port" type="number" value={f.port} onChange={(e) => setF({ ...f, port: Number(e.target.value) })} className="num" /></Field>
          </div>
          {!v3 ? (
            <Field label="Community" error={errors.community} hint="v2c sends the community in clear text — prefer v3 on untrusted networks." htmlFor="c-comm"><Input id="c-comm" type="password" autoComplete="new-password" value={f.community ?? ''} onChange={(e) => setF({ ...f, community: e.target.value })} /></Field>
          ) : (
            <>
              <div className="grid gap-4 sm:grid-cols-2">
                <Field label="Username" error={errors.v3Username} htmlFor="c-user"><Input id="c-user" value={f.v3Username ?? ''} onChange={(e) => setF({ ...f, v3Username: e.target.value })} className="font-mono" /></Field>
                <Field label="Security level" htmlFor="c-lvl"><NativeSelect id="c-lvl" value={f.securityLevel} onChange={(e) => setF({ ...f, securityLevel: e.target.value as CredentialRequest['securityLevel'] })}><option value="AUTH_PRIV">authPriv</option><option value="AUTH_NO_PRIV">authNoPriv</option><option value="NO_AUTH_NO_PRIV">noAuthNoPriv</option></NativeSelect></Field>
              </div>
              {f.securityLevel !== 'NO_AUTH_NO_PRIV' && (
                <div className="grid gap-4 sm:grid-cols-[140px_1fr]">
                  <Field label="Auth protocol" htmlFor="c-ap"><NativeSelect id="c-ap" value={f.authProtocol} onChange={(e) => setF({ ...f, authProtocol: e.target.value })}>{['SHA256', 'SHA384', 'SHA512', 'SHA224', 'SHA', 'MD5'].map((p) => <option key={p}>{p}</option>)}</NativeSelect></Field>
                  <Field label="Auth key" error={errors.authKey} htmlFor="c-ak"><Input id="c-ak" type="password" autoComplete="new-password" value={f.authKey ?? ''} onChange={(e) => setF({ ...f, authKey: e.target.value })} /></Field>
                </div>
              )}
              {f.securityLevel === 'AUTH_PRIV' && (
                <div className="grid gap-4 sm:grid-cols-[140px_1fr]">
                  <Field label="Privacy protocol" htmlFor="c-pp"><NativeSelect id="c-pp" value={f.privProtocol} onChange={(e) => setF({ ...f, privProtocol: e.target.value })}>{['AES128', 'AES192', 'AES256', 'DES'].map((p) => <option key={p}>{p}</option>)}</NativeSelect></Field>
                  <Field label="Privacy key" error={errors.privKey} htmlFor="c-pk"><Input id="c-pk" type="password" autoComplete="new-password" value={f.privKey ?? ''} onChange={(e) => setF({ ...f, privKey: e.target.value })} /></Field>
                </div>
              )}
            </>
          )}
          <DialogFooter><Button type="button" variant="outline" onClick={() => onOpenChange(false)}>Cancel</Button><Button type="submit">Store credential</Button></DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}

// ------------------------------------------------------------------ rules
const CMP: Record<Comparator, string> = { GT: '>', GTE: '≥', LT: '<', LTE: '≤' }
const METRIC_KEYS = ['icmp.rtt_avg_ms', 'icmp.loss_pct', 'cpu.util_pct', 'mem.util_pct', 'if.util_in_pct', 'if.util_out_pct', 'if.in_errors', 'if.in_discards']
function RulesTab() {
  const rules = useQuery(() => api.monitoring.rules(), [])
  const { canManageDevices } = usePermissions()
  const confirm = useConfirm()
  const [editing, setEditing] = useState<MonitoringRule | 'new' | null>(null)
  async function toggle(r: MonitoringRule, enabled: boolean) {
    try { await api.monitoring.saveRule({ ...r, enabled }); void rules.reload() } catch (e) { toast.error('Could not update rule', { description: errorMessage(e) }) }
  }
  async function remove(r: MonitoringRule) {
    if (!(await confirm({ title: `Delete rule “${r.name}”?`, confirmLabel: 'Delete', destructive: true }))) return
    try { await api.monitoring.removeRule(r.id); toast.success('Rule deleted'); void rules.reload() } catch (e) { toast.error('Delete failed', { description: errorMessage(e) }) }
  }
  return (
    <Card>
      <div className="flex items-center justify-between border-b border-border px-4 py-3">
        <span className="text-[13px] font-semibold">Threshold alert rules <span className="font-normal text-muted-foreground">— evaluated on every new sample; must hold for the sustain duration</span></span>
        {canManageDevices && <Button size="sm" onClick={() => setEditing('new')}><Plus />Add rule</Button>}
      </div>
      <DataTable rows={rules.data} rowKey={(r) => r.id} loading={rules.loading} error={rules.error} onRetry={rules.reload}
        columns={[
          { key: 'e', header: 'On', cell: (r) => <Switch checked={r.enabled} disabled={!canManageDevices} onCheckedChange={(v) => void toggle(r, v)} aria-label={`Enable ${r.name}`} /> },
          { key: 'n', header: 'Rule', cell: (r) => <span className="font-medium">{r.name}</span> },
          { key: 'c', header: 'Condition', cell: (r) => <span className="font-mono text-[12px]">{r.metricKey} {CMP[r.comparator]} {r.threshold}{r.sustainS ? <span className="text-muted-foreground"> for {r.sustainS / 60} min</span> : null}</span> },
          { key: 's', header: 'Severity', cell: (r) => <SeverityBadge severity={r.severity} /> },
          { key: 'scope', header: 'Scope', hideBelow: 'md', cell: (r) => <span className="text-xs text-muted-foreground">{r.deviceType ? DEVICE_TYPE_LABEL[r.deviceType] : 'All devices'}</span> },
          { key: 'i', header: 'Auto incident', hideBelow: 'lg', cell: (r) => r.autoIncident ? <Badge variant="info">yes</Badge> : <span className="text-xs text-muted-foreground">alert only</span> },
          { key: 'a', header: <span className="sr-only">Actions</span>, className: 'text-right', cell: (r) => canManageDevices && <span className="flex justify-end gap-1"><Button variant="ghost" size="icon-sm" onClick={() => setEditing(r)} aria-label={`Edit ${r.name}`}><Pencil /></Button><Button variant="ghost" size="icon-sm" className="text-crit" onClick={() => void remove(r)} aria-label={`Delete ${r.name}`}><Trash2 /></Button></span> },
        ]} />
      <RuleDialog rule={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); void rules.reload() }} />
    </Card>
  )
}
function RuleDialog({ rule, onClose, onSaved }: { rule: MonitoringRule | 'new' | null; onClose: () => void; onSaved: () => void }) {
  const blank: Omit<MonitoringRule, 'id'> & { id?: string } = { name: '', metricKey: 'icmp.rtt_avg_ms', comparator: 'GT', threshold: 100, sustainS: 300, severity: 'WARNING', autoIncident: false, enabled: true }
  const [f, setF] = useState(blank)
  const [errors, setErrors] = useState<Record<string, string>>({})
  useEffect(() => { setErrors({}); setF(rule && rule !== 'new' ? rule : blank) /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [rule])
  async function save(e: FormEvent) {
    e.preventDefault()
    try { await api.monitoring.saveRule(f); toast.success('Rule saved'); onSaved() } catch (err) { setErrors(fieldErrors(err)); toast.error('Could not save rule', { description: errorMessage(err) }) }
  }
  return (
    <Dialog open={!!rule} onOpenChange={(o) => !o && onClose()}>
      <DialogContent title={rule === 'new' ? 'New alert rule' : 'Edit alert rule'}>
        <form onSubmit={save} className="space-y-4">
          <Field label="Name" error={errors.name} htmlFor="r-name"><Input id="r-name" value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
          <div className="grid gap-3 sm:grid-cols-[1fr_80px_110px]">
            <Field label="Metric" htmlFor="r-metric"><NativeSelect id="r-metric" value={f.metricKey} onChange={(e) => setF({ ...f, metricKey: e.target.value })} className="font-mono text-xs">{METRIC_KEYS.map((k) => <option key={k}>{k}</option>)}</NativeSelect></Field>
            <Field label="Op." htmlFor="r-cmp"><NativeSelect id="r-cmp" value={f.comparator} onChange={(e) => setF({ ...f, comparator: e.target.value as Comparator })}>{(Object.keys(CMP) as Comparator[]).map((c) => <option key={c} value={c}>{CMP[c]}</option>)}</NativeSelect></Field>
            <Field label="Threshold" error={errors.threshold} htmlFor="r-th"><Input id="r-th" type="number" step="any" value={f.threshold} onChange={(e) => setF({ ...f, threshold: Number(e.target.value) })} className="num" /></Field>
          </div>
          <div className="grid gap-3 sm:grid-cols-3">
            <Field label="Sustain (s)" htmlFor="r-sus"><Input id="r-sus" type="number" min={0} value={f.sustainS} onChange={(e) => setF({ ...f, sustainS: Number(e.target.value) })} className="num" /></Field>
            <Field label="Severity" htmlFor="r-sev"><NativeSelect id="r-sev" value={f.severity} onChange={(e) => setF({ ...f, severity: e.target.value as MonitoringRule['severity'] })}>{SEVERITIES.map((s) => <option key={s} value={s}>{titleCase(s)}</option>)}</NativeSelect></Field>
            <Field label="Device type" htmlFor="r-type"><NativeSelect id="r-type" value={f.deviceType ?? ''} onChange={(e) => setF({ ...f, deviceType: (e.target.value || undefined) as MonitoringRule['deviceType'] })}><option value="">All</option>{DEVICE_TYPES.map((t) => <option key={t} value={t}>{DEVICE_TYPE_LABEL[t]}</option>)}</NativeSelect></Field>
          </div>
          <label className="flex items-center gap-2 text-[13px]"><Switch checked={f.autoIncident} onCheckedChange={(v) => setF({ ...f, autoIncident: v })} />Automatically open an incident when this rule fires</label>
          <DialogFooter><Button type="button" variant="outline" onClick={onClose}>Cancel</Button><Button type="submit">Save rule</Button></DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}

// ------------------------------------------------------------------ networks
function NetworksTab() {
  const nets = useQuery(() => api.discovery.authorizedNetworks(), [])
  const { isAdmin } = usePermissions()
  const confirm = useConfirm()
  const [cidr, setCidr] = useState('')
  const [desc, setDesc] = useState('')
  const [errors, setErrors] = useState<Record<string, string>>({})
  async function add(e: FormEvent) {
    e.preventDefault(); setErrors({})
    try { await api.discovery.addAuthorizedNetwork(cidr, desc); setCidr(''); setDesc(''); toast.success('Range authorized'); void nets.reload() }
    catch (err) { setErrors(fieldErrors(err)); toast.error('Range refused', { description: errorMessage(err) }) }
  }
  async function remove(id: string, c: string) {
    if (!(await confirm({ title: `Revoke ${c}?`, description: 'New discovery jobs will no longer be allowed in this range.', confirmLabel: 'Revoke', destructive: true }))) return
    try { await api.discovery.removeAuthorizedNetwork(id); void nets.reload() } catch (e) { toast.error('Failed', { description: errorMessage(e) }) }
  }
  return (
    <div className="grid gap-4 xl:grid-cols-[1fr_380px]">
      <Card>
        <div className="border-b border-border px-4 py-3 text-[13px] font-semibold">Approved discovery ranges</div>
        <DataTable rows={nets.data} rowKey={(n) => n.id} loading={nets.loading} error={nets.error} onRetry={nets.reload}
          empty={<EmptyState icon={Network} title="No authorized range" description="Discovery is disabled until an administrator approves a range." />}
          columns={[
            { key: 'c', header: 'CIDR', cell: (n) => <span className="num font-medium">{n.cidr}</span> },
            { key: 'd', header: 'Description', cell: (n) => n.description },
            { key: 't', header: 'Approved', cell: (n) => <span className="text-xs text-muted-foreground">{formatDateTime(n.createdAt)}</span> },
            { key: 'a', header: <span className="sr-only">Actions</span>, className: 'text-right', cell: (n) => isAdmin && <Button variant="ghost" size="icon-sm" className="text-crit" onClick={() => void remove(n.id, n.cidr)} aria-label={`Revoke ${n.cidr}`}><Trash2 /></Button> },
          ]} />
      </Card>
      {isAdmin ? (
        <Card>
          <CardHeader><div><CardTitle>Authorize a range</CardTitle><CardDescription>Private RFC 1918 ranges only, /16 or smaller. Every change is audited.</CardDescription></div></CardHeader>
          <CardContent>
            <form onSubmit={add} className="space-y-4">
              <Field label="CIDR" error={errors.cidr} htmlFor="n-cidr"><Input id="n-cidr" value={cidr} onChange={(e) => setCidr(e.target.value)} placeholder="10.0.20.0/23" className="font-mono" /></Field>
              <Field label="Description" htmlFor="n-desc"><Input id="n-desc" value={desc} onChange={(e) => setDesc(e.target.value)} placeholder="Paris users VLAN" /></Field>
              <Button type="submit" className="w-full" disabled={!cidr}><ShieldCheck />Authorize range</Button>
            </form>
          </CardContent>
        </Card>
      ) : <Card><CardContent className="pt-4 text-xs text-muted-foreground">Only administrators can approve new ranges.</CardContent></Card>}
    </div>
  )
}

// ------------------------------------------------------------------ audit / system
function AuditTab() {
  const { range } = usePrefs()
  const audit = useQuery(() => api.users.audit(range), [])
  if (audit.error) return <ErrorState error={audit.error} onRetry={audit.reload} />
  return (
    <Card>
      <DataTable rows={audit.data?.content} rowKey={(a) => `${a.service}-${a.id}`} loading={audit.loading} dense
        columns={[
          { key: 't', header: 'Time', cell: (a) => <span className="num text-xs">{formatDateTime(a.occurredAt, true)}</span> },
          { key: 's', header: 'Service', cell: (a) => <Badge variant="outline" className="font-mono">{a.service}</Badge> },
          { key: 'u', header: 'Actor', cell: (a) => <span className="font-mono text-xs">{a.actorUsername ?? 'anonymous'}</span> },
          { key: 'a', header: 'Action', cell: (a) => <span className={a.action.includes('FAILED') ? 'font-mono text-xs font-semibold text-crit' : 'font-mono text-xs'}>{a.action}</span> },
          { key: 'r', header: 'Resource', cell: (a) => <span className="text-xs">{a.resourceType} <span className="font-mono text-muted-foreground">{a.resourceId}</span></span> },
          { key: 'ip', header: 'Client IP', hideBelow: 'md', cell: (a) => <span className="num text-xs text-muted-foreground">{a.clientIp}</span> },
        ]} />
    </Card>
  )
}

function SystemTab() {
  const health = useQuery(() => api.monitoring.health(), [])
  return (
    <div className="grid gap-4 xl:grid-cols-2">
      <Card>
        <CardHeader><CardTitle>Platform</CardTitle></CardHeader>
        <CardContent>
          <KeyValue items={[
            ['API mode', USE_MOCKS ? <Badge variant="outline" className="border-dashed">Mock — in-browser simulated data</Badge> : <Badge variant="up">Live — API gateway</Badge>],
            ['Collectors', health.data ? `${health.data.status} · ${health.data.pollingDevices} devices · last poll ${formatRelative(health.data.lastPollAt)}` : '…'],
            ['Frontend', 'React 19 · TypeScript · Vite · Tailwind CSS'],
            ['Backend', 'Spring Boot 3.5 · Spring Cloud 2025.0 (gateway, Eureka)'],
            ['Collectors & AI', 'Python 3.12 · FastAPI · pysnmp · scikit-learn'],
          ]} />
        </CardContent>
      </Card>
      <Card>
        <CardHeader><CardTitle>Data retention</CardTitle></CardHeader>
        <CardContent>
          <KeyValue items={[
            ['Raw metric samples', '7 days (daily partitions)'],
            ['5-minute rollups', '90 days'],
            ['1-hour rollups', '730 days'],
            ['ICMP / SNMP checks', '30 days'],
            ['Incidents, anomalies, events', 'kept'],
          ]} />
          <p className="mt-3 text-[11.5px] text-muted-foreground">Configured with RETENTION_* environment variables on monitoring-service.</p>
        </CardContent>
      </Card>
    </div>
  )
}
