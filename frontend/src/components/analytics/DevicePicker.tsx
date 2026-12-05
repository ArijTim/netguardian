import { ChevronDown, Server } from 'lucide-react'
import { useState } from 'react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Checkbox, Popover, PopoverContent, PopoverTrigger } from '@/components/ui/primitives'
import { useQuery } from '@/hooks/useQuery'
import { api } from '@/services/api'
import { DeviceTypeIcon } from '@/components/devices/DeviceTypeIcon'

/** Multi-select of devices; empty selection = automatic choice by the API. */
export function DevicePicker({ value, onChange, max = 8 }: { value: string[]; onChange: (ids: string[]) => void; max?: number }) {
  const devices = useQuery(() => api.devices.list({ size: 200, sort: 'name,asc' }), [])
  const [filter, setFilter] = useState('')
  const list = (devices.data?.content ?? []).filter((d) => d.name.includes(filter.toLowerCase()) || d.ipAddress.startsWith(filter))
  const toggle = (id: string, on: boolean) => onChange(on ? [...value, id].slice(-max) : value.filter((v) => v !== id))
  return (
    <Popover>
      <PopoverTrigger asChild>
        <Button variant="outline" size="sm"><Server />{value.length ? `${value.length} device${value.length > 1 ? 's' : ''}` : 'Auto-selected devices'}<ChevronDown className="size-3.5 text-muted-foreground" /></Button>
      </PopoverTrigger>
      <PopoverContent align="start" className="w-72 p-2">
        <Input value={filter} onChange={(e) => setFilter(e.target.value)} placeholder="Filter devices" className="mb-2 h-8 text-xs" aria-label="Filter devices" />
        <div className="max-h-72 space-y-0.5 overflow-y-auto scrollbar-thin">
          {list.map((d) => (
            <label key={d.id} className="flex cursor-pointer items-center gap-2 rounded px-1.5 py-1 text-[12.5px] hover:bg-muted">
              <Checkbox checked={value.includes(d.id)} onCheckedChange={(v) => toggle(d.id, v === true)} />
              <DeviceTypeIcon type={d.type} className="size-3.5" /><span className="font-mono">{d.name}</span>
            </label>
          ))}
        </div>
        <div className="mt-2 flex items-center justify-between border-t border-border pt-2 text-[11px] text-muted-foreground">
          <span>Max {max}</span>
          <Button variant="ghost" size="sm" onClick={() => onChange([])}>Clear</Button>
        </div>
      </PopoverContent>
    </Popover>
  )
}

export async function downloadCsv(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = name
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
