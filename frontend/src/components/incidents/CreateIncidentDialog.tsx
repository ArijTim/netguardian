import { useEffect, useState, type FormEvent } from 'react'
import { toast } from 'sonner'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogFooter } from '@/components/ui/overlays'
import { Field, Input, NativeSelect, Textarea } from '@/components/ui/input'
import { useQuery } from '@/hooks/useQuery'
import { titleCase } from '@/lib/format'
import { api } from '@/services/api'
import { ApiError, errorMessage } from '@/services/errors'
import { SEVERITIES, type CreateIncidentRequest, type Incident } from '@/types/api'

export function CreateIncidentDialog({ open, onOpenChange, onCreated, defaultDeviceId }: { open: boolean; onOpenChange: (o: boolean) => void; onCreated: (i: Incident) => void; defaultDeviceId?: string }) {
  const devices = useQuery(() => api.devices.list({ size: 200, sort: 'name,asc' }), [], { enabled: open })
  const users = useQuery(() => api.users.assignable(), [], { enabled: open })
  const [form, setForm] = useState<CreateIncidentRequest>({ title: '', severity: 'WARNING', deviceId: defaultDeviceId })
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [saving, setSaving] = useState(false)
  useEffect(() => { if (open) { setForm({ title: '', severity: 'WARNING', deviceId: defaultDeviceId }); setErrors({}) } }, [open, defaultDeviceId])

  async function submit(e: FormEvent) {
    e.preventDefault()
    if (!form.title.trim()) { setErrors({ title: 'Title is required' }); return }
    setSaving(true)
    try {
      const inc = await api.incidents.create(form)
      toast.success('Incident created')
      onCreated(inc)
      onOpenChange(false)
    } catch (err) {
      if (err instanceof ApiError && err.problem.errors) setErrors(Object.fromEntries(err.problem.errors.map((x) => [x.field, x.message])))
      toast.error('Could not create incident', { description: errorMessage(err) })
    } finally { setSaving(false) }
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title="New incident" description="Manually open an incident; it starts in OPEN state.">
        <form onSubmit={submit} className="space-y-4" noValidate>
          <Field label="Title *" error={errors.title} htmlFor="inc-title">
            <Input id="inc-title" autoFocus maxLength={200} value={form.title} onChange={(e) => setForm({ ...form, title: e.target.value })} aria-invalid={!!errors.title} placeholder="Core switch reboot loop" />
          </Field>
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label="Severity" htmlFor="inc-sev">
              <NativeSelect id="inc-sev" value={form.severity} onChange={(e) => setForm({ ...form, severity: e.target.value as CreateIncidentRequest['severity'] })}>
                {SEVERITIES.map((s) => <option key={s} value={s}>{titleCase(s)}</option>)}
              </NativeSelect>
            </Field>
            <Field label="Device" htmlFor="inc-dev">
              <NativeSelect id="inc-dev" value={form.deviceId ?? ''} onChange={(e) => setForm({ ...form, deviceId: e.target.value || undefined })}>
                <option value="">None</option>
                {devices.data?.content.map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}
              </NativeSelect>
            </Field>
          </div>
          <Field label="Assignee" htmlFor="inc-assignee">
            <NativeSelect id="inc-assignee" value={form.assigneeId ?? ''} onChange={(e) => setForm({ ...form, assigneeId: e.target.value || undefined })}>
              <option value="">Unassigned</option>
              {users.data?.map((u) => <option key={u.id} value={u.id}>{u.fullName} ({u.username})</option>)}
            </NativeSelect>
          </Field>
          <Field label="Description" htmlFor="inc-desc">
            <Textarea id="inc-desc" value={form.description ?? ''} onChange={(e) => setForm({ ...form, description: e.target.value })} placeholder="Symptoms, impact, first observations…" />
          </Field>
          <DialogFooter>
            <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>Cancel</Button>
            <Button type="submit" disabled={saving}>{saving ? 'Creating…' : 'Create incident'}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}
