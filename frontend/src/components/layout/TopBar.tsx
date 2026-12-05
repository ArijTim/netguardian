import { Bell, CalendarClock, Check, ChevronDown, Globe, LogOut, Menu, Monitor, Moon, Pause, Play, Search, Sun, User as UserIcon } from 'lucide-react'
import { useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuRadioGroup, DropdownMenuRadioItem, DropdownMenuSeparator, DropdownMenuTrigger } from '@/components/ui/overlays'
import { Popover, PopoverContent, PopoverTrigger, Tooltip } from '@/components/ui/primitives'
import { SeverityBadge } from '@/components/common/badges'
import { useAuth } from '@/contexts/AuthContext'
import { RANGE_OPTIONS, usePrefs, type Theme } from '@/contexts/PreferencesContext'
import { useQuery } from '@/hooks/useQuery'
import { formatRelative, titleCase } from '@/lib/format'
import { cn } from '@/lib/utils'
import { useLiveEvents } from '@/hooks/useLiveEvents'
import { api } from '@/services/api'
import type { StreamEvent } from '@/types/api'
import { CommandSearch } from './CommandSearch'

export function TopBar({ onOpenMobileNav }: { onOpenMobileNav: () => void }) {
  const [searchOpen, setSearchOpen] = useState(false)

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') { e.preventDefault(); setSearchOpen(true) }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  return (
    <header className="sticky top-0 z-30 flex h-14 shrink-0 items-center gap-2 border-b border-border bg-card/85 px-3 backdrop-blur-md sm:px-5">
      <Button variant="ghost" size="icon" className="lg:hidden" onClick={onOpenMobileNav} aria-label="Open navigation"><Menu /></Button>

      <button type="button" onClick={() => setSearchOpen(true)}
        aria-label="Search" className="flex h-9 min-w-0 shrink cursor-pointer items-center gap-2 rounded-md border border-border bg-background/60 px-2.5 text-left text-[13px] text-muted-foreground transition-colors hover:border-input sm:w-full sm:max-w-sm sm:px-3">
        <Search className="size-4 shrink-0" />
        <span className="hidden flex-1 truncate sm:block">Search devices, IPs, incidents…</span>
        <kbd className="hidden rounded border border-border bg-card px-1.5 font-mono text-[10px] sm:inline">Ctrl K</kbd>
      </button>
      <CommandSearch open={searchOpen} onOpenChange={setSearchOpen} />

      <div className="ml-auto flex shrink-0 items-center gap-1 sm:gap-1.5">
        <MonitoringStatus />
        <EnvironmentSelect />
        <TimeRangePicker />
        <Notifications />
        <ThemeToggle />
        <UserMenu />
      </div>
    </header>
  )
}

function MonitoringStatus() {
  const { live } = usePrefs()
  const health = useQuery(() => api.monitoring.health(), [], { refreshMs: 30_000 })
  const [lastEvent, setLastEvent] = useState<StreamEvent | null>(null)
  const [beat, setBeat] = useState(0)
  useLiveEvents((e) => { setLastEvent(e); setBeat((b) => b + 1) })
  const status = health.error ? 'down' : health.data?.status ?? 'ok'
  const color = status === 'ok' ? 'bg-up text-up' : status === 'degraded' ? 'bg-warn text-warn' : 'bg-crit text-crit'
  return (
    <Tooltip content={
      <div className="space-y-0.5">
        <div>Collectors: {status === 'ok' ? 'healthy' : status}{health.data?.mode === 'mock' ? ' (mock)' : ''}</div>
        <div>{health.data?.pollingDevices ?? '—'} devices polled · last poll {formatRelative(health.data?.lastPollAt)}</div>
        {lastEvent?.type === 'check.completed' && <div>Last event: check {lastEvent.success ? 'OK' : 'failed'} {formatRelative(lastEvent.at)}</div>}
        <div>Live refresh {live ? 'on' : 'paused'}</div>
      </div>
    }>
      <div className="hidden h-8 items-center gap-2 rounded-full border border-border px-2.5 text-[11.5px] font-medium md:flex" role="status">
        <span key={beat} className={cn('size-2 rounded-full animate-pulse-ring', color)} />
        <span className="text-muted-foreground">{status === 'ok' ? 'Monitoring' : status === 'degraded' ? 'Degraded' : 'Collectors down'}</span>
      </div>
    </Tooltip>
  )
}

export function EnvironmentSelect({ inline }: { inline?: boolean } = {}) {
  const { environment, setEnvironment } = usePrefs()
  const label = environment === 'ALL' ? 'All environments' : titleCase(environment)
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button variant="outline" size="sm" className={inline ? 'w-full justify-start' : 'hidden sm:inline-flex'} aria-label="Environment">
          <Globe className="text-muted-foreground" /><span className="max-xl:hidden">{label}</span><span className="xl:hidden">{environment === 'ALL' ? 'All' : titleCase(environment)}</span><ChevronDown className="size-3.5 text-muted-foreground" />
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end">
        <DropdownMenuLabel>Environment</DropdownMenuLabel>
        <DropdownMenuRadioGroup value={environment} onValueChange={(v) => setEnvironment(v as typeof environment)}>
          <DropdownMenuRadioItem value="ALL">All environments</DropdownMenuRadioItem>
          <DropdownMenuRadioItem value="PRODUCTION">Production</DropdownMenuRadioItem>
          <DropdownMenuRadioItem value="LAB">Lab (simulation)</DropdownMenuRadioItem>
        </DropdownMenuRadioGroup>
      </DropdownMenuContent>
    </DropdownMenu>
  )
}

function toLocalInput(iso: string) {
  const d = new Date(iso)
  return new Date(d.getTime() - d.getTimezoneOffset() * 60_000).toISOString().slice(0, 16)
}

export function TimeRangePicker() {
  const { rangeKey, setRange, range, live, setLive } = usePrefs()
  const [open, setOpen] = useState(false)
  const [from, setFrom] = useState(toLocalInput(range.from))
  const [to, setTo] = useState(toLocalInput(range.to))
  const label = rangeKey === 'custom' ? 'Custom range' : RANGE_OPTIONS.find((r) => r.key === rangeKey)?.label
  const customValid = from && to && new Date(from) < new Date(to)
  return (
    <div className="flex items-center">
      <Popover open={open} onOpenChange={(o) => { setOpen(o); if (o) { setFrom(toLocalInput(range.from)); setTo(toLocalInput(range.to)) } }}>
        <PopoverTrigger asChild>
          <Button variant="outline" size="sm" className="rounded-r-none" aria-label="Time range">
            <CalendarClock className="text-muted-foreground" /><span className="max-md:hidden">{label}</span><span className="num md:hidden">{rangeKey}</span><ChevronDown className="size-3.5 text-muted-foreground" />
          </Button>
        </PopoverTrigger>
        <PopoverContent className="w-72 p-2">
          <div className="grid gap-0.5">
            {RANGE_OPTIONS.map((r) => (
              <button key={r.key} type="button" onClick={() => { setRange(r.key); setOpen(false) }}
                className={cn('flex cursor-pointer items-center justify-between rounded-md px-2 py-1.5 text-left text-[13px] hover:bg-muted', rangeKey === r.key && 'bg-accent text-accent-foreground')}>
                {r.label}{rangeKey === r.key && <Check className="size-3.5" />}
              </button>
            ))}
          </div>
          <div className="mt-2 space-y-2 border-t border-border px-1 pt-3">
            <div className="eyebrow">Custom range</div>
            <Input type="datetime-local" aria-label="From" value={from} onChange={(e) => setFrom(e.target.value)} className="h-8 text-xs" />
            <Input type="datetime-local" aria-label="To" value={to} onChange={(e) => setTo(e.target.value)} className="h-8 text-xs" />
            <Button size="sm" className="w-full" disabled={!customValid} onClick={() => { setRange('custom', { from: new Date(from).toISOString(), to: new Date(to).toISOString() }); setOpen(false) }}>Apply</Button>
          </div>
        </PopoverContent>
      </Popover>
      <Tooltip content={live ? 'Pause live refresh' : 'Resume live refresh (30 s)'}>
        <Button variant="outline" size="icon-sm" className="-ml-px rounded-l-none" onClick={() => setLive(!live)} aria-label={live ? 'Pause live refresh' : 'Resume live refresh'} aria-pressed={live}>
          {live ? <Pause /> : <Play />}
        </Button>
      </Tooltip>
    </div>
  )
}

function Notifications() {
  const navigate = useNavigate()
  const alerts = useQuery(() => api.incidents.alerts({ status: 'FIRING', size: 8, sort: 'severity,asc' }), [], { refreshMs: 30_000 })
  const firing = alerts.data?.totalElements ?? 0
  return (
    <Popover>
      <PopoverTrigger asChild>
        <Button variant="ghost" size="icon" className="relative" aria-label={`Notifications, ${firing} firing alerts`}>
          <Bell />
          {firing > 0 && <span className="absolute right-1 top-1 grid h-4 min-w-4 place-items-center rounded-full bg-crit px-1 font-mono text-[9.5px] font-semibold text-white">{firing}</span>}
        </Button>
      </PopoverTrigger>
      <PopoverContent className="w-96 p-0">
        <div className="flex items-center justify-between border-b border-border px-4 py-2.5">
          <span className="text-[13px] font-semibold">Firing alerts</span>
          <Link to="/incidents?tab=alerts" className="text-xs text-primary hover:underline">View all</Link>
        </div>
        <ul className="max-h-96 divide-y divide-border overflow-y-auto scrollbar-thin">
          {alerts.data?.content.length === 0 && <li className="px-4 py-6 text-center text-xs text-muted-foreground">No firing alerts. All quiet.</li>}
          {alerts.data?.content.map((a) => (
            <li key={a.id}>
              <button type="button" onClick={() => navigate(a.incidentId ? `/incidents/${a.incidentId}` : '/incidents?tab=alerts')} className="flex w-full cursor-pointer flex-col gap-1 px-4 py-2.5 text-left hover:bg-muted/60">
                <div className="flex items-center justify-between gap-2"><SeverityBadge severity={a.severity} /><span className="text-[11px] text-muted-foreground">{formatRelative(a.lastSeenAt)}</span></div>
                <span className="text-[13px] font-medium">{a.title}</span>
                <span className="font-mono text-[11px] text-muted-foreground">{a.deviceName} · {a.occurrenceCount}×</span>
              </button>
            </li>
          ))}
        </ul>
      </PopoverContent>
    </Popover>
  )
}

function ThemeToggle() {
  const { theme, setTheme, resolvedTheme } = usePrefs()
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button variant="ghost" size="icon" aria-label="Theme" className="max-sm:hidden">{resolvedTheme === 'dark' ? <Moon /> : <Sun />}</Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="min-w-36">
        <DropdownMenuRadioGroup value={theme} onValueChange={(v) => setTheme(v as Theme)}>
          <DropdownMenuRadioItem value="light"><Sun className="mr-2 size-3.5" />Light</DropdownMenuRadioItem>
          <DropdownMenuRadioItem value="dark"><Moon className="mr-2 size-3.5" />Dark</DropdownMenuRadioItem>
          <DropdownMenuRadioItem value="system"><Monitor className="mr-2 size-3.5" />System</DropdownMenuRadioItem>
        </DropdownMenuRadioGroup>
      </DropdownMenuContent>
    </DropdownMenu>
  )
}

function UserMenu() {
  const { user, logout } = useAuth()
  const navigate = useNavigate()
  if (!user) return null
  const initials = user.fullName.split(' ').map((p) => p[0]).slice(0, 2).join('').toUpperCase()
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button type="button" className="ml-1 flex cursor-pointer items-center gap-2 rounded-full p-0.5 pr-2 hover:bg-muted" aria-label="User menu">
          <span className="grid size-8 place-items-center rounded-full bg-[#1e293b] font-mono text-[11px] font-semibold text-white ring-2 ring-primary/30">{initials}</span>
          <span className="hidden text-left leading-tight xl:block">
            <span className="block text-[12.5px] font-medium">{user.fullName}</span>
            <span className="block font-mono text-[10px] text-muted-foreground">{user.roles.join(', ')}</span>
          </span>
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="w-56">
        <DropdownMenuLabel>
          <div className="font-medium text-foreground">{user.fullName}</div>
          <div className="truncate">{user.email}</div>
        </DropdownMenuLabel>
        <DropdownMenuSeparator />
        <DropdownMenuItem onSelect={() => navigate('/settings?tab=profile')}><UserIcon />Profile & preferences</DropdownMenuItem>
        <DropdownMenuSeparator />
        <DropdownMenuItem onSelect={() => { logout(); navigate('/login') }}><LogOut />Sign out</DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  )
}
