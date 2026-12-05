import { AlertCircle, Inbox, RotateCw } from 'lucide-react'
import { Component, type ErrorInfo, type ReactNode } from 'react'
import { Button } from '@/components/ui/button'
import { Skeleton } from '@/components/ui/primitives'
import { errorMessage } from '@/services/errors'
import { cn } from '@/lib/utils'

export function EmptyState({ icon: Icon = Inbox, title, description, action, className }: { icon?: typeof Inbox; title: string; description?: ReactNode; action?: ReactNode; className?: string }) {
  return (
    <div className={cn('flex flex-col items-center justify-center gap-2 px-6 py-10 text-center', className)}>
      <div className="grid size-10 place-items-center rounded-full border border-dashed border-input text-muted-foreground"><Icon className="size-5" /></div>
      <p className="text-sm font-medium">{title}</p>
      {description && <p className="max-w-sm text-xs text-muted-foreground">{description}</p>}
      {action && <div className="mt-2">{action}</div>}
    </div>
  )
}

export function ErrorState({ error, onRetry, className }: { error: unknown; onRetry?: () => void; className?: string }) {
  return (
    <div role="alert" className={cn('flex flex-col items-center justify-center gap-2 px-6 py-10 text-center', className)}>
      <div className="grid size-10 place-items-center rounded-full bg-crit/10 text-crit"><AlertCircle className="size-5" /></div>
      <p className="text-sm font-medium">Couldn’t load this data</p>
      <p className="max-w-sm text-xs text-muted-foreground">{errorMessage(error)}</p>
      {onRetry && <Button variant="outline" size="sm" onClick={onRetry} className="mt-1"><RotateCw /> Retry</Button>}
    </div>
  )
}

export function ChartSkeleton({ height = 220 }: { height?: number }) {
  return (
    <div className="flex items-end gap-1.5 px-1" style={{ height }} aria-busy="true" aria-label="Loading chart">
      {Array.from({ length: 24 }, (_, i) => (
        <Skeleton key={i} className="flex-1 rounded-sm" style={{ height: `${30 + ((i * 37) % 60)}%` }} />
      ))}
    </div>
  )
}

export function TableSkeleton({ rows = 8, cols = 6 }: { rows?: number; cols?: number }) {
  return (
    <div className="divide-y divide-border" aria-busy="true" aria-label="Loading table">
      {Array.from({ length: rows }, (_, r) => (
        <div key={r} className="flex items-center gap-4 px-4 py-3">
          {Array.from({ length: cols }, (_, c) => <Skeleton key={c} className="h-3.5" style={{ width: `${c === 0 ? 18 : 8 + ((r + c * 3) % 5) * 3}%` }} />)}
        </div>
      ))}
    </div>
  )
}

export class ErrorBoundary extends Component<{ children: ReactNode; fallback?: ReactNode }, { error: Error | null }> {
  state = { error: null as Error | null }
  static getDerivedStateFromError(error: Error) { return { error } }
  componentDidCatch(error: Error, info: ErrorInfo) { console.error('UI error', error, info.componentStack) }
  render() {
    if (this.state.error) {
      return this.props.fallback ?? (
        <div className="m-6 rounded-lg border border-crit/30 bg-crit/5 p-6">
          <p className="font-medium">Something went wrong while rendering this page.</p>
          <p className="mt-1 font-mono text-xs text-muted-foreground">{this.state.error.message}</p>
          <Button variant="outline" size="sm" className="mt-4" onClick={() => this.setState({ error: null })}><RotateCw /> Try again</Button>
        </div>
      )
    }
    return this.props.children
  }
}
