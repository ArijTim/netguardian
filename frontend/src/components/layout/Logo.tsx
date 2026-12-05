import { cn } from '@/lib/utils'

export function LogoMark({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 32 32" className={cn('size-7', className)} aria-hidden>
      <rect width="32" height="32" rx="7" fill="#1e293b" />
      <path d="M16 5l9 4v6.5c0 5.6-3.8 9.9-9 11.5-5.2-1.6-9-5.9-9-11.5V9z" fill="none" stroke="#3B82F6" strokeWidth="2.2" strokeLinejoin="round" />
      <path d="M10.5 16.5h3l1.6-3.5 2.4 6 1.5-2.5h2.5" fill="none" stroke="#10B981" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  )
}

export function Logo({ compact, className }: { compact?: boolean; className?: string }) {
  return (
    <div className={cn('flex items-center gap-2.5', className)}>
      <LogoMark />
      {!compact && (
        <div className="leading-none">
          <div className="text-[15px] font-semibold tracking-tight text-white">Net<span className="text-primary">Guardian</span></div>
          <div className="mt-1 font-mono text-[9.5px] uppercase tracking-[0.18em] text-sidebar-muted">NMS console</div>
        </div>
      )}
    </div>
  )
}
