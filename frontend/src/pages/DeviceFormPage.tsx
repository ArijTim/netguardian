import { ArrowLeft, Save } from 'lucide-react'
import { useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { toast } from 'sonner'
import { PageHeader } from '@/components/common/PageHeader'
import { ErrorState } from '@/components/common/states'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Field, Input, NativeSelect, Textarea } from '@/components/ui/input'
import { Skeleton, Switch } from '@/components/ui/primitives'
import { usePermissions } from '@/contexts/AuthContext'
import { useQuery } from '@/hooks/useQuery'
import { DEVICE_TYPE_LABEL } from '@/lib/format'
import { isValidIpv4, isValidMac } from '@/lib/net'
import { api } from '@/services/api'
import { ApiError, errorMessage } from '@/services/errors'
import { DEVICE_TYPES, type DeviceRequest } from '@/types/api'

const EMPTY: DeviceRequest = { name: '', ipAddress: '', type: 'ROUTER', environment: 'PRODUCTION', monitoringEnabled: true }

export default function DeviceFormPage() {
  const { id } = useParams()
  const editing = !!id
  const navigate = useNavigate()
  const { canManageDevices } = usePermissions()
  const [form, setForm] = useState<DeviceRequest>(EMPTY)
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [saving, setSaving] = useState(false)

  const device = useQuery(() => api.devices.get(id as string), [id], { enabled: editing })
  const sites = useQuery(() => api.devices.sites(), [])
  const segments = useQuery(() => api.devices.segments(), [])
  const credentials = useQuery(() => api.devices.credentials(), [], { enabled: canManageDevices })

  useEffect(() => {
    const d = device.data
    if (!d) return
    setForm({
      name: d.name, ipAddress: d.ipAddress, macAddress: d.macAddress, type: d.type, manufacturer: d.manufacturer, model: d.model,
      operatingSystem: d.operatingSystem, siteId: d.site?.id, segmentId: d.segment?.id, description: d.description,
      credentialId: d.credential?.id, environment: d.environment, monitoringEnabled: d.monitoringEnabled, version: d.version,
    })
  }, [device.data])

  if (!canManageDevices) return <ErrorState error={new Error('You need the NETWORK_ADMIN role to add or edit devices.')} />
  if (editing && device.error) return <ErrorState error={device.error} onRetry={device.reload} />

  const set = <K extends keyof DeviceRequest>(k: K, v: DeviceRequest[K]) => { setForm((f) => ({ ...f, [k]: v })); setErrors((e) => ({ ...e, [k]: '' })) }
  const segmentOptions = segments.data?.filter((s) => !form.siteId || s.siteId === form.siteId) ?? []

  function validate(): boolean {
    const e: Record<string, string> = {}
    if (!form.name.trim()) e.name = 'Name is required'
    else if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$/.test(form.name.trim())) e.name = 'Letters, digits, dot, dash and underscore only'
    if (!isValidIpv4(form.ipAddress)) e.ipAddress = 'Enter a valid IPv4 address'
    if (form.macAddress && !isValidMac(form.macAddress)) e.macAddress = 'Format aa:bb:cc:dd:ee:ff'
    setErrors(e)
    return Object.keys(e).length === 0
  }

  async function onSubmit(ev: FormEvent) {
    ev.preventDefault()
    if (!validate()) return
    setSaving(true)
    try {
      const saved = editing ? await api.devices.update(id as string, form) : await api.devices.create(form)
      toast.success(editing ? 'Device updated' : 'Device added', { description: editing ? saved.name : `${saved.name} will be polled on the next monitoring cycle.` })
      navigate(`/devices/${saved.id}`)
    } catch (err) {
      if (err instanceof ApiError && err.problem.errors) setErrors(Object.fromEntries(err.problem.errors.map((x) => [x.field, x.message])))
      toast.error('Could not save the device', { description: errorMessage(err) })
    } finally {
      setSaving(false)
    }
  }

  const text = (k: 'name' | 'ipAddress' | 'macAddress' | 'manufacturer' | 'model' | 'operatingSystem', label: string, opts: { mono?: boolean; placeholder?: string; hint?: string; required?: boolean } = {}) => (
    <Field label={label + (opts.required ? ' *' : '')} error={errors[k]} hint={opts.hint} htmlFor={k}>
      <Input id={k} value={form[k] ?? ''} onChange={(e) => set(k, e.target.value)} placeholder={opts.placeholder} aria-invalid={!!errors[k]} className={opts.mono ? 'font-mono' : undefined} required={opts.required} />
    </Field>
  )

  return (
    <form onSubmit={onSubmit} noValidate>
      <PageHeader eyebrow={<Link to={editing ? `/devices/${id}` : '/devices'} className="inline-flex items-center gap-1 hover:text-foreground"><ArrowLeft className="size-3" />{editing ? 'Device details' : 'Network devices'}</Link>}
        title={editing ? `Edit ${device.data?.name ?? 'device'}` : 'Add a device'}
        description="Devices are monitored over ICMP; add an SNMP credential to collect system and interface metrics."
        actions={<>
          <Button type="button" variant="outline" onClick={() => navigate(-1)}>Cancel</Button>
          <Button type="submit" disabled={saving || (editing && device.loading)}><Save />{saving ? 'Saving…' : editing ? 'Save changes' : 'Add device'}</Button>
        </>} />

      {editing && device.loading ? <Skeleton className="h-96" /> : (
        <div className="grid gap-4 xl:grid-cols-3">
          <Card className="xl:col-span-2 animate-fade-up">
            <CardHeader><div><CardTitle>Identity</CardTitle><CardDescription>How the device is named and reached on the network.</CardDescription></div></CardHeader>
            <CardContent className="grid gap-4 sm:grid-cols-2">
              {text('name', 'Device name', { required: true, mono: true, placeholder: 'sw-core-03' })}
              {text('ipAddress', 'Management IP address', { required: true, mono: true, placeholder: '10.0.0.13' })}
              <Field label="Device type *" htmlFor="type">
                <NativeSelect id="type" value={form.type} onChange={(e) => set('type', e.target.value as DeviceRequest['type'])}>
                  {DEVICE_TYPES.map((t) => <option key={t} value={t}>{DEVICE_TYPE_LABEL[t]}</option>)}
                </NativeSelect>
              </Field>
              {text('macAddress', 'MAC address', { mono: true, placeholder: 'aa:bb:cc:dd:ee:ff' })}
              {text('manufacturer', 'Manufacturer', { placeholder: 'Cisco' })}
              {text('model', 'Model', { placeholder: 'Catalyst 9300-48P' })}
              <div className="sm:col-span-2">{text('operatingSystem', 'Operating system', { placeholder: 'IOS-XE 17.9.4' })}</div>
              <Field label="Description" className="sm:col-span-2" htmlFor="description">
                <Textarea id="description" value={form.description ?? ''} onChange={(e) => set('description', e.target.value)} placeholder="Role, rack position, owner…" />
              </Field>
            </CardContent>
          </Card>

          <div className="space-y-4">
            <Card className="animate-fade-up" style={{ animationDelay: '60ms' }}>
              <CardHeader><div><CardTitle>Location</CardTitle><CardDescription>Used for filtering and topology grouping.</CardDescription></div></CardHeader>
              <CardContent className="space-y-4">
                <Field label="Site" htmlFor="site">
                  <NativeSelect id="site" value={form.siteId ?? ''} onChange={(e) => { set('siteId', e.target.value || undefined); set('segmentId', undefined) }}>
                    <option value="">No site</option>
                    {sites.data?.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
                  </NativeSelect>
                </Field>
                <Field label="Network segment" htmlFor="segment">
                  <NativeSelect id="segment" value={form.segmentId ?? ''} onChange={(e) => set('segmentId', e.target.value || undefined)}>
                    <option value="">No segment</option>
                    {segmentOptions.map((s) => <option key={s.id} value={s.id}>{s.name} — {s.cidr}</option>)}
                  </NativeSelect>
                </Field>
                <Field label="Environment" htmlFor="environment" hint="LAB devices belong to the simulation environment.">
                  <NativeSelect id="environment" value={form.environment} onChange={(e) => set('environment', e.target.value as DeviceRequest['environment'])}>
                    <option value="PRODUCTION">Production</option>
                    <option value="LAB">Lab</option>
                  </NativeSelect>
                </Field>
              </CardContent>
            </Card>

            <Card className="animate-fade-up" style={{ animationDelay: '120ms' }}>
              <CardHeader><div><CardTitle>Monitoring</CardTitle><CardDescription>Secrets are stored encrypted and never displayed.</CardDescription></div></CardHeader>
              <CardContent className="space-y-4">
                <label className="flex cursor-pointer items-center justify-between gap-3 rounded-md border border-border p-3">
                  <span>
                    <span className="block text-[13px] font-medium">Enable monitoring</span>
                    <span className="block text-[11.5px] text-muted-foreground">ICMP checks every 60 s by default</span>
                  </span>
                  <Switch checked={form.monitoringEnabled} onCheckedChange={(v) => set('monitoringEnabled', v)} aria-label="Enable monitoring" />
                </label>
                <Field label="SNMP credential" htmlFor="credential" hint="Leave empty for ICMP-only monitoring.">
                  <NativeSelect id="credential" value={form.credentialId ?? ''} onChange={(e) => set('credentialId', e.target.value || undefined)}>
                    <option value="">None (ICMP only)</option>
                    {credentials.data?.map((c) => <option key={c.id} value={c.id}>{c.name} — SNMP {c.snmpVersion === 'V3' ? 'v3' : 'v2c'}</option>)}
                  </NativeSelect>
                </Field>
                <Link to="/settings?tab=credentials" className="inline-block text-xs text-primary hover:underline">Manage SNMP credentials</Link>
              </CardContent>
            </Card>
          </div>
        </div>
      )}
    </form>
  )
}
