import { CornerDownLeft, Search, Server, Siren } from 'lucide-react'
import { Dialog as DialogPrimitive } from 'radix-ui'
import { useEffect, useMemo, useState } from 'react'
import { useNavigate } from 'react-router'
import { StatusDot } from '@/components/common/badges'
import { useDebounced, useQuery } from '@/hooks/useQuery'
import { DEVICE_TYPE_LABEL, incidentRef } from '@/lib/format'
import { cn } from '@/lib/utils'
import { api } from '@/services/api'
import { NAV } from './Sidebar'

interface Result { id: string; group: string; label: string; hint: string; to: string; icon: React.ReactNode }

export function CommandSearch({ open, onOpenChange }: { open: boolean; onOpenChange: (o: boolean) => void }) {
  const navigate = useNavigate()
  const [q, setQ] = useState('')
  const [active, setActive] = useState(0)
  const dq = useDebounced(q.trim(), 180)

  const devices = useQuery(() => api.devices.list({ q: dq, size: 6 }), [dq], { enabled: open && dq.length > 0 })
  const incidents = useQuery(() => api.incidents.list({ q: dq, size: 5 }), [dq], { enabled: open && dq.length > 1 })

  useEffect(() => { if (!open) { setQ(''); setActive(0) } }, [open])

  const results = useMemo<Result[]>(() => {
    const s = dq.toLowerCase()
    const pages = NAV.flatMap((g) => g.items).filter((i) => !s || i.label.toLowerCase().includes(s)).slice(0, s ? 4 : 10)
      .map((i) => ({ id: `p:${i.to}`, group: 'Pages', label: i.label, hint: 'Go to page', to: i.to, icon: <i.icon className="size-4 text-muted-foreground" /> }))
    if (!s) return pages
    const devs = (devices.data?.content ?? []).map((d) => ({ id: `d:${d.id}`, group: 'Devices', label: d.name, hint: `${d.ipAddress} · ${DEVICE_TYPE_LABEL[d.type]}`, to: `/devices/${d.id}`, icon: <span className="relative"><Server className="size-4 text-muted-foreground" /><StatusDot status={d.status} className="absolute -right-0.5 -bottom-0.5 size-1.5" /></span> }))
    const incs = dq.length > 1 ? (incidents.data?.content ?? []).map((i) => ({ id: `i:${i.id}`, group: 'Incidents', label: i.title, hint: `${incidentRef(i.number)} · ${i.status}`, to: `/incidents/${i.id}`, icon: <Siren className="size-4 text-muted-foreground" /> })) : []
    return [...devs, ...incs, ...pages]
  }, [dq, devices.data, incidents.data])

  useEffect(() => setActive(0), [dq])
  const go = (r?: Result) => { if (r) { navigate(r.to); onOpenChange(false) } }

  let lastGroup = ''
  return (
    <DialogPrimitive.Root open={open} onOpenChange={onOpenChange}>
      <DialogPrimitive.Portal>
        <DialogPrimitive.Overlay className="fixed inset-0 z-50 bg-slate-950/45 backdrop-blur-[2px]" />
        <DialogPrimitive.Content className="fixed left-1/2 top-[12vh] z-50 w-[calc(100%-2rem)] max-w-xl -translate-x-1/2 overflow-hidden rounded-xl border border-border bg-card shadow-2xl focus:outline-none animate-fade-up">
          <DialogPrimitive.Title className="sr-only">Global search</DialogPrimitive.Title>
          <DialogPrimitive.Description className="sr-only">Search devices by name or IP, incidents and pages</DialogPrimitive.Description>
          <div className="flex items-center gap-2 border-b border-border px-4">
            <Search className="size-4 text-muted-foreground" />
            <input autoFocus value={q} onChange={(e) => setQ(e.target.value)} placeholder="Device name, IP address, incident…"
              className="h-12 flex-1 bg-transparent text-sm outline-none placeholder:text-muted-foreground"
              aria-label="Search" role="combobox" aria-expanded="true" aria-controls="ng-search-results"
              onKeyDown={(e) => {
                if (e.key === 'ArrowDown') { e.preventDefault(); setActive((a) => Math.min(a + 1, results.length - 1)) }
                if (e.key === 'ArrowUp') { e.preventDefault(); setActive((a) => Math.max(a - 1, 0)) }
                if (e.key === 'Enter') { e.preventDefault(); go(results[active]) }
              }} />
            {(devices.refreshing || devices.loading) && dq && <span className="size-3 animate-spin rounded-full border-2 border-primary border-t-transparent" />}
          </div>
          <ul id="ng-search-results" role="listbox" className="max-h-[50vh] overflow-y-auto scrollbar-thin p-2">
            {results.length === 0 && <li className="px-3 py-8 text-center text-xs text-muted-foreground">No match for “{q}”.</li>}
            {results.map((r, i) => {
              const header = r.group !== lastGroup ? r.group : null
              lastGroup = r.group
              return (
                <li key={r.id} role="option" aria-selected={i === active}>
                  {header && <div className="px-2 pb-1 pt-2 text-[10.5px] font-semibold uppercase tracking-[0.1em] text-muted-foreground">{header}</div>}
                  <button type="button" onMouseEnter={() => setActive(i)} onClick={() => go(r)}
                    className={cn('flex w-full cursor-pointer items-center gap-3 rounded-md px-2 py-2 text-left', i === active && 'bg-muted')}>
                    {r.icon}
                    <span className="min-w-0 flex-1">
                      <span className="block truncate text-[13px] font-medium">{r.label}</span>
                      <span className="block truncate font-mono text-[11px] text-muted-foreground">{r.hint}</span>
                    </span>
                    {i === active && <CornerDownLeft className="size-3.5 text-muted-foreground" />}
                  </button>
                </li>
              )
            })}
          </ul>
        </DialogPrimitive.Content>
      </DialogPrimitive.Portal>
    </DialogPrimitive.Root>
  )
}
