import type { ReactNode } from 'react'
import { useId, useMemo } from 'react'
import { Area, AreaChart, Bar, BarChart, CartesianGrid, Cell, Line, LineChart, Pie, PieChart, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { DataSourceBadge } from '@/components/common/badges'
import { ChartSkeleton, EmptyState, ErrorState } from '@/components/common/states'
import { formatAxisTime, formatDateTime } from '@/lib/format'
import { cn } from '@/lib/utils'
import type { DataSource, Series } from '@/types/api'

export const PALETTE = ['var(--chart-1)', 'var(--chart-2)', 'var(--chart-3)', 'var(--chart-4)', 'var(--chart-5)', '#64748b', '#0891b2', '#7c3aed']

// ------------------------------------------------------------------ card wrapper
interface ChartCardProps {
  title: string
  description?: ReactNode
  actions?: ReactNode
  loading?: boolean
  error?: unknown
  onRetry?: () => void
  empty?: boolean
  emptyText?: string
  source?: DataSource
  height?: number
  className?: string
  children: ReactNode
  index?: number
}
export function ChartCard({ title, description, actions, loading, error, onRetry, empty, emptyText = 'No samples in this time range.', source, height = 220, className, children, index = 0 }: ChartCardProps) {
  return (
    <Card className={cn('flex flex-col animate-fade-up', className)} style={{ animationDelay: `${120 + index * 50}ms` }}>
      <CardHeader>
        <div className="min-w-0">
          <CardTitle>{title}</CardTitle>
          {description && <CardDescription className="mt-0.5">{description}</CardDescription>}
        </div>
        <div className="flex shrink-0 items-center gap-2">
          {source && <DataSourceBadge source={source} />}
          {actions}
        </div>
      </CardHeader>
      <CardContent className="flex-1">
        {loading ? <ChartSkeleton height={height} /> : error ? <ErrorState error={error} onRetry={onRetry} /> : empty ? (
          <div style={{ height }} className="grid place-items-center"><EmptyState title="No data" description={emptyText} className="py-0" /></div>
        ) : <div style={{ height }}>{children}</div>}
      </CardContent>
    </Card>
  )
}

// ------------------------------------------------------------------ tooltip
interface TipPayload { name?: string; value?: number | string | null; color?: string; dataKey?: string | number }
function ChartTooltip({ active, payload, label, format, labelFormat }: { active?: boolean; payload?: TipPayload[]; label?: string | number; format: (v: number) => string; labelFormat?: (l: string) => string }) {
  if (!active || !payload?.length) return null
  return (
    <div className="min-w-40 rounded-md border border-border bg-card/95 px-3 py-2 text-xs shadow-lg backdrop-blur">
      <div className="mb-1.5 font-mono text-[11px] text-muted-foreground">{labelFormat ? labelFormat(String(label)) : String(label)}</div>
      <div className="space-y-1">
        {payload.map((p) => (
          <div key={String(p.dataKey)} className="flex items-center justify-between gap-4">
            <span className="flex items-center gap-1.5 truncate"><span className="size-2 rounded-sm" style={{ background: p.color }} />{p.name}</span>
            <span className="num font-medium">{p.value === null || p.value === undefined ? '—' : format(Number(p.value))}</span>
          </div>
        ))}
      </div>
    </div>
  )
}

// ------------------------------------------------------------------ time series
/** Merge several series into recharts rows keyed by timestamp. */
export function mergeSeries(series: Series[], labels?: string[]) {
  const rows = new Map<string, Record<string, number | string | null>>()
  series.forEach((s, i) => {
    const key = labels?.[i] ?? s.label ?? s.metricKey
    for (const p of s.points) {
      const row = rows.get(p.ts) ?? { ts: p.ts }
      row[key] = p.value
      rows.set(p.ts, row)
    }
  })
  return [...rows.values()].sort((a, b) => String(a.ts).localeCompare(String(b.ts)))
}

interface TimeSeriesProps {
  series: Series[]
  labels?: string[]
  format: (v: number) => string
  axisFormat?: (v: number) => string
  kind?: 'area' | 'line'
  stacked?: boolean
  thresholds?: { value: number; label: string; color?: string }[]
  yDomain?: [number | 'auto' | 'dataMin' | 'dataMax', number | 'auto' | 'dataMin' | 'dataMax']
  colors?: string[]
  height?: number | `${number}%`
  showLegend?: boolean
}
export function TimeSeriesChart({ series, labels, format, axisFormat, kind = 'area', stacked, thresholds, yDomain, colors = PALETTE, height = '100%', showLegend = true }: TimeSeriesProps) {
  const gid = useId().replace(/:/g, '')
  const data = useMemo(() => mergeSeries(series, labels), [series, labels])
  const keys = series.map((s, i) => labels?.[i] ?? s.label ?? s.metricKey)
  const span = data.length > 1 ? Date.parse(String(data[data.length - 1]?.ts)) - Date.parse(String(data[0]?.ts)) : 0
  const xTick = (v: string) => formatAxisTime(v, span)
  const common = {
    data, margin: { top: 6, right: 8, left: 0, bottom: 0 },
  }
  const axes = (
    <>
      <CartesianGrid vertical={false} strokeDasharray="3 3" />
      <XAxis dataKey="ts" tickFormatter={xTick} tickLine={false} axisLine={false} minTickGap={40} dy={6} />
      <YAxis tickFormatter={axisFormat ?? format} tickLine={false} axisLine={false} width={64} domain={yDomain} />
      <Tooltip cursor={{ stroke: 'var(--input)', strokeDasharray: '3 3' }} content={<ChartTooltip format={format} labelFormat={(l) => formatDateTime(l, true)} />} />
      {thresholds?.map((t) => (
        <ReferenceLine key={t.label} y={t.value} stroke={t.color ?? 'var(--status-warning)'} strokeDasharray="4 4" ifOverflow="extendDomain"
          label={{ value: t.label, position: 'insideTopRight', fontSize: 10, fill: t.color ?? 'var(--status-warning)' }} />
      ))}
    </>
  )
  return (
    <div className="flex h-full flex-col">
      <div className="min-h-0 flex-1">
        <ResponsiveContainer width="100%" height={height}>
          {kind === 'line' ? (
            <LineChart {...common}>
              {axes}
              {keys.map((k, i) => <Line key={k} type="monotone" dataKey={k} name={k} stroke={colors[i % colors.length]} strokeWidth={1.75} dot={false} connectNulls={false} isAnimationActive={false} />)}
            </LineChart>
          ) : (
            <AreaChart {...common}>
              <defs>
                {keys.map((k, i) => (
                  <linearGradient key={k} id={`${gid}-${i}`} x1="0" y1="0" x2="0" y2="1">
                    <stop offset="0%" stopColor={colors[i % colors.length]} stopOpacity={0.28} />
                    <stop offset="100%" stopColor={colors[i % colors.length]} stopOpacity={0.02} />
                  </linearGradient>
                ))}
              </defs>
              {axes}
              {keys.map((k, i) => (
                <Area key={k} type="monotone" dataKey={k} name={k} stackId={stacked ? 'a' : undefined} stroke={colors[i % colors.length]} strokeWidth={1.75}
                  fill={`url(#${gid}-${i})`} dot={false} connectNulls={false} isAnimationActive={false} />
              ))}
            </AreaChart>
          )}
        </ResponsiveContainer>
      </div>
      {showLegend && keys.length > 1 && <Legend items={keys.map((k, i) => ({ label: k, color: colors[i % colors.length] as string }))} />}
    </div>
  )
}

export function Legend({ items, className }: { items: { label: string; color: string; value?: ReactNode }[]; className?: string }) {
  return (
    <div className={cn('flex flex-wrap gap-x-4 gap-y-1 pt-2 text-[11.5px] text-muted-foreground', className)}>
      {items.map((i) => (
        <span key={i.label} className="inline-flex items-center gap-1.5">
          <span className="size-2 rounded-sm" style={{ background: i.color }} />{i.label}
          {i.value !== undefined && <span className="num font-medium text-foreground">{i.value}</span>}
        </span>
      ))}
    </div>
  )
}

// ------------------------------------------------------------------ donut
export function DonutChart({ data, centerLabel, centerValue, format = String }: { data: { name: string; value: number; color: string }[]; centerLabel: string; centerValue: ReactNode; format?: (v: number) => string }) {
  const total = data.reduce((s, d) => s + d.value, 0)
  return (
    <div className="flex h-full items-center gap-4">
      <div className="relative h-full min-h-40 flex-1">
        <ResponsiveContainer width="100%" height="100%">
          <PieChart>
            <Pie data={total ? data : [{ name: 'none', value: 1, color: 'var(--muted)' }]} dataKey="value" nameKey="name" innerRadius="68%" outerRadius="92%" paddingAngle={total ? 2 : 0} stroke="none" isAnimationActive={false}>
              {(total ? data : [{ name: 'none', value: 1, color: 'var(--muted)' }]).map((d) => <Cell key={d.name} fill={d.color} />)}
            </Pie>
            {total > 0 && <Tooltip content={<ChartTooltip format={format} />} />}
          </PieChart>
        </ResponsiveContainer>
        <div className="pointer-events-none absolute inset-0 grid place-items-center text-center">
          <div>
            <div className="num text-2xl font-semibold leading-none">{centerValue}</div>
            <div className="mt-1 text-[11px] text-muted-foreground">{centerLabel}</div>
          </div>
        </div>
      </div>
      <ul className="w-36 shrink-0 space-y-2 text-xs">
        {data.map((d) => (
          <li key={d.name} className="flex items-center justify-between gap-2">
            <span className="flex items-center gap-2 text-muted-foreground"><span className="size-2.5 rounded-sm" style={{ background: d.color }} />{d.name}</span>
            <span className="num font-medium">{format(d.value)}</span>
          </li>
        ))}
      </ul>
    </div>
  )
}

// ------------------------------------------------------------------ bars
export function BarsChart({ data, xKey, bars, format, layout = 'horizontal', stacked }: {
  data: Record<string, unknown>[]; xKey: string; bars: { key: string; label: string; color: string }[]; format: (v: number) => string; layout?: 'horizontal' | 'vertical'; stacked?: boolean
}) {
  const vertical = layout === 'vertical'
  return (
    <ResponsiveContainer width="100%" height="100%">
      <BarChart data={data} layout={vertical ? 'vertical' : 'horizontal'} margin={{ top: 4, right: 8, left: 0, bottom: 0 }} barCategoryGap="25%">
        <CartesianGrid horizontal={!vertical} vertical={vertical} strokeDasharray="3 3" />
        {vertical ? (
          <>
            <XAxis type="number" tickFormatter={format} tickLine={false} axisLine={false} />
            <YAxis type="category" dataKey={xKey} tickLine={false} axisLine={false} width={110} />
          </>
        ) : (
          <>
            <XAxis dataKey={xKey} tickLine={false} axisLine={false} minTickGap={8} dy={6} />
            <YAxis tickFormatter={format} tickLine={false} axisLine={false} width={48} allowDecimals={false} />
          </>
        )}
        <Tooltip cursor={{ fill: 'var(--muted)', opacity: 0.6 }} content={<ChartTooltip format={format} />} />
        {bars.map((b) => <Bar key={b.key} dataKey={b.key} name={b.label} fill={b.color} stackId={stacked ? 's' : undefined} radius={stacked ? 0 : vertical ? [0, 3, 3, 0] : [3, 3, 0, 0]} isAnimationActive={false} maxBarSize={28} />)}
      </BarChart>
    </ResponsiveContainer>
  )
}

/** Tiny inline trend used in tables. */
export function Sparkline({ values, color = 'var(--chart-1)', width = 96, height = 24 }: { values: (number | null)[]; color?: string; width?: number; height?: number }) {
  const v = values.filter((x): x is number => x !== null)
  if (v.length < 2) return <span className="text-muted-foreground">—</span>
  const min = Math.min(...v)
  const max = Math.max(...v)
  const pts = values.map((x, i) => (x === null ? null : `${(i / (values.length - 1)) * width},${height - 2 - ((x - min) / (max - min || 1)) * (height - 4)}`)).filter(Boolean).join(' ')
  return <svg width={width} height={height} className="overflow-visible" aria-hidden><polyline points={pts} fill="none" stroke={color} strokeWidth={1.5} strokeLinejoin="round" /></svg>
}
