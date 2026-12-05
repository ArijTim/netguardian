import { Handle, Position, type NodeProps, type Node } from '@xyflow/react'
import { memo } from 'react'
import { StatusDot } from '@/components/common/badges'
import { DEVICE_ICON } from '@/components/devices/DeviceTypeIcon'
import { DEVICE_TYPE_LABEL } from '@/lib/format'
import { cn } from '@/lib/utils'
import type { DeviceNodeData, GroupNodeData } from './layout'

const RING = { UP: 'border-border', WARNING: 'border-warn/70', DOWN: 'border-crit shadow-[0_0_0_4px_rgb(239_68_68/0.15)]', UNKNOWN: 'border-dashed border-unknown' }

export const DeviceNode = memo(function DeviceNode({ data }: NodeProps<Node<DeviceNodeData>>) {
  const d = data.device
  const Icon = DEVICE_ICON[d.type]
  return (
    <div className={cn('group relative h-[74px] w-[210px] rounded-lg border-[1.5px] bg-card px-3 py-2 text-left shadow-sm transition-[opacity,box-shadow] duration-200', RING[d.status],
      data.selected && 'ring-2 ring-primary ring-offset-2 ring-offset-background', data.dimmed && 'opacity-30')}>
      <Handle type="target" position={Position.Top} className="!size-2 !border-0 !bg-input" />
      <div className="flex items-start gap-2.5">
        <span className={cn('grid size-8 shrink-0 place-items-center rounded-md', d.status === 'DOWN' ? 'bg-crit/10 text-crit' : d.status === 'WARNING' ? 'bg-warn/10 text-warn' : 'bg-muted text-muted-foreground')}>
          <Icon className="size-4" strokeWidth={1.8} />
        </span>
        <div className="min-w-0 flex-1">
          <div className="flex items-center gap-1.5">
            <StatusDot status={d.status} pulse={d.status === 'DOWN'} />
            <span className="truncate font-mono text-[12px] font-semibold">{d.name}</span>
          </div>
          <div className="num truncate text-[10.5px] text-muted-foreground">{d.ipAddress} · {DEVICE_TYPE_LABEL[d.type]}</div>
          <div className="mt-1 flex gap-2.5 text-[10px] text-muted-foreground">
            <span>CPU <b className="num font-medium text-foreground">{d.cpuUtilPct !== undefined ? `${Math.round(d.cpuUtilPct)}%` : '—'}</b></span>
            <span>Avail. <b className={cn('num font-medium', (d.availabilityPct24h ?? 100) < 99 ? 'text-crit' : 'text-foreground')}>{d.availabilityPct24h !== undefined ? `${d.availabilityPct24h.toFixed(1)}%` : '—'}</b></span>
          </div>
        </div>
      </div>
      <Handle type="source" position={Position.Bottom} className="!size-2 !border-0 !bg-input" />
    </div>
  )
})

export const GroupNode = memo(function GroupNode({ data }: NodeProps<Node<GroupNodeData>>) {
  return (
    <div className="h-full w-full rounded-xl border border-dashed border-input bg-muted/25">
      <div className="flex items-center justify-between px-3 pt-2 text-[11px]">
        <span className="font-semibold uppercase tracking-[0.1em] text-muted-foreground">{data.label}</span>
        <span className="num text-muted-foreground">{data.count} devices{data.down ? <span className="text-crit"> · {data.down} down</span> : null}</span>
      </div>
    </div>
  )
})

export const nodeTypes = { device: DeviceNode, group: GroupNode }
