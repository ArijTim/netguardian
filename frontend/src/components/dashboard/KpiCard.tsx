import { ArrowDownRight, ArrowUpRight, Minus, type LucideIcon } from 'lucide-react'
import { Card } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/primitives'
import { cn } from '@/lib/utils'
import type { Kpi, KpiStatus } from '@/types/api'

const STATUS_STYLE: Record<KpiStatus, { bar: string; icon: string; label: string }> = {
  good: { bar: 'bg-up', icon: 'text-up bg-up/10', label: 'Healthy' },
  warning: { bar: 'bg-warn', icon: 'text-warn bg-warn/10', label: 'Attention' },
  critical: { bar: 'bg-crit', icon: 'text-crit bg-crit/10', label: 'Critical' },
  neutral: { bar: 'bg-primary', icon: 'text-primary bg-primary/10', label: 'Info' },
}

interface Props {
  label: string
  kpi?: Kpi
  icon: LucideIcon
  format?: (v: number) => string
  /** true when a higher value is bad (offline devices, incidents) — drives delta colour. */
  invert?: boolean
  loading?: boolean
  index?: number
  onClick?: () => void
}

export function KpiCard({ label, kpi, icon: Icon, format = (v) => String(v), invert, loading, index = 0, onClick }: Props) {
  const s = STATUS_STYLE[kpi?.status ?? 'neutral']
  const delta = kpi && kpi.previous !== null ? kpi.value - kpi.previous : null
  const better = delta === null || delta === 0 ? null : invert ? delta < 0 : delta > 0
  const DeltaIcon = delta === null || delta === 0 ? Minus : delta > 0 ? ArrowUpRight : ArrowDownRight
  const Comp = onClick ? 'button' : 'div'

  return (
    <Card className="group relative overflow-hidden animate-fade-up" style={{ animationDelay: `${index * 45}ms` }}>
      <span aria-hidden className={cn('absolute inset-y-0 left-0 w-[3px]', s.bar)} />
      <Comp onClick={onClick} className={cn('flex w-full flex-col gap-3 p-4 pl-5 text-left', onClick && 'cursor-pointer hover:bg-muted/30 transition-colors')}>
        <div className="flex items-center justify-between gap-2">
          <span className="text-[12px] font-medium text-muted-foreground">{label}</span>
          <span className={cn('grid size-7 place-items-center rounded-md', s.icon)}><Icon className="size-4" /></span>
        </div>
        {loading || !kpi ? (
          <div className="space-y-2"><Skeleton className="h-7 w-20" /><Skeleton className="h-3 w-28" /></div>
        ) : (
          <div>
            <div className="num text-[28px] font-semibold leading-none tracking-tight">{format(kpi.value)}</div>
            <div className="mt-2 flex items-center gap-1.5 text-[11.5px] text-muted-foreground">
              <span className={cn('inline-flex items-center gap-0.5 font-medium num', better === true && 'text-up', better === false && 'text-crit')}>
                <DeltaIcon className="size-3.5" />
                {delta === null ? 'n/a' : delta === 0 ? 'no change' : `${delta > 0 ? '+' : ''}${format(Number(delta.toFixed(2)))}`}
              </span>
              <span>vs previous period</span>
              <span className="sr-only">Status: {s.label}</span>
            </div>
          </div>
        )}
      </Comp>
    </Card>
  )
}
