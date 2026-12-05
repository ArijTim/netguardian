import { Save } from 'lucide-react'
import { useEffect, useState } from 'react'
import { toast } from 'sonner'
import { Button } from '@/components/ui/button'
import { Field, Input } from '@/components/ui/input'
import { Skeleton, Switch } from '@/components/ui/primitives'
import { ErrorState } from '@/components/common/states'
import { useQuery } from '@/hooks/useQuery'
import { api } from '@/services/api'
import { ApiError, errorMessage } from '@/services/errors'
import type { MonitoringConfig, UUID } from '@/types/api'

type NumKey = { [K in keyof MonitoringConfig]: MonitoringConfig[K] extends number ? K : never }[keyof MonitoringConfig]

export function MonitoringConfigForm({ deviceId, readOnly, hasCredential }: { deviceId: UUID; readOnly: boolean; hasCredential: boolean }) {
  const cfg = useQuery(() => api.monitoring.config(deviceId), [deviceId])
  const [form, setForm] = useState<MonitoringConfig | null>(null)
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [saving, setSaving] = useState(false)
  useEffect(() => { if (cfg.data) setForm(cfg.data) }, [cfg.data])

  if (cfg.error) return <ErrorState error={cfg.error} onRetry={cfg.reload} />
  if (!form) return <Skeleton className="h-72" />

  const num = (k: NumKey, label: string, unit: string, hint?: string) => (
    <Field label={`${label} (${unit})`} error={errors[k]} hint={hint} htmlFor={k}>
      <Input id={k} type="number" inputMode="numeric" value={form[k]} disabled={readOnly} aria-invalid={!!errors[k]} className="num"
        onChange={(e) => setForm({ ...form, [k]: Number(e.target.value) })} />
    </Field>
  )

  async function save() {
    if (!form) return
    setSaving(true); setErrors({})
    try {
      const saved = await api.monitoring.updateConfig(deviceId, form)
      cfg.setData(saved); setForm(saved)
      toast.success('Monitoring configuration saved', { description: 'New intervals apply from the next polling cycle.' })
    } catch (e) {
      if (e instanceof ApiError && e.problem.errors) setErrors(Object.fromEntries(e.problem.errors.map((x) => [x.field, x.message])))
      toast.error('Could not save', { description: errorMessage(e) })
    } finally { setSaving(false) }
  }

  return (
    <div className="space-y-6">
      <div className="grid gap-6 lg:grid-cols-2">
        <fieldset className="space-y-4 rounded-lg border border-border p-4">
          <legend className="flex items-center gap-3 px-1 text-[13px] font-semibold">
            ICMP connectivity
            <Switch checked={form.icmpEnabled} disabled={readOnly} onCheckedChange={(v) => setForm({ ...form, icmpEnabled: v })} aria-label="Enable ICMP" />
          </legend>
          <div className="grid gap-4 sm:grid-cols-3">
            {num('icmpIntervalS', 'Interval', 's', '10–3600')}
            {num('icmpTimeoutMs', 'Timeout', 'ms')}
            {num('icmpPacketCount', 'Packets', 'per check')}
          </div>
        </fieldset>
        <fieldset className="space-y-4 rounded-lg border border-border p-4">
          <legend className="flex items-center gap-3 px-1 text-[13px] font-semibold">
            SNMP polling
            <Switch checked={form.snmpEnabled} disabled={readOnly || !hasCredential} onCheckedChange={(v) => setForm({ ...form, snmpEnabled: v })} aria-label="Enable SNMP" />
          </legend>
          {!hasCredential && <p className="text-xs text-muted-foreground">Assign an SNMP credential to the device to enable polling.</p>}
          <div className="grid gap-4 sm:grid-cols-3">
            {num('snmpIntervalS', 'Interval', 's', '30–3600')}
            {num('snmpTimeoutMs', 'Timeout', 'ms')}
            {num('snmpRetries', 'Retries', 'count')}
          </div>
        </fieldset>
      </div>
      <fieldset className="space-y-4 rounded-lg border border-border p-4">
        <legend className="px-1 text-[13px] font-semibold">Status classification</legend>
        <p className="text-xs text-muted-foreground">A device is marked <strong>DOWN</strong> only after the failure threshold of consecutive failed checks, and back <strong>UP</strong> after the recovery threshold of successful ones. <strong>WARNING</strong> = reachable but above latency or loss thresholds.</p>
        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          {num('failureThreshold', 'Failure threshold', 'checks')}
          {num('recoveryThreshold', 'Recovery threshold', 'checks')}
          {num('latencyWarningMs', 'Latency warning', 'ms')}
          {num('lossWarningPct', 'Loss warning', '%')}
        </div>
      </fieldset>
      {!readOnly && (
        <div className="flex justify-end gap-2">
          <Button variant="outline" onClick={() => { setForm(cfg.data ?? null); setErrors({}) }} disabled={saving}>Reset</Button>
          <Button onClick={save} disabled={saving}><Save />{saving ? 'Saving…' : 'Save configuration'}</Button>
        </div>
      )}
    </div>
  )
}
