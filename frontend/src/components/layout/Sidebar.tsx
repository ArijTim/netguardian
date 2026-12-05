import { Activity, BarChart3, BrainCircuit, Cable, ChevronsLeft, FileSpreadsheet, LayoutDashboard, Network, Radar, Server, Settings, Siren, Waypoints } from 'lucide-react'
import { NavLink } from 'react-router'
import { Tooltip } from '@/components/ui/primitives'
import { usePrefs } from '@/contexts/PreferencesContext'
import { cn } from '@/lib/utils'
import { Logo } from './Logo'

export interface NavItem { to: string; label: string; icon: typeof Network; end?: boolean }
export const NAV: { section: string; items: NavItem[] }[] = [
  { section: 'Observe', items: [
    { to: '/', label: 'Overview', icon: LayoutDashboard, end: true },
    { to: '/topology', label: 'Network Topology', icon: Waypoints },
    { to: '/monitoring', label: 'Monitoring', icon: Activity },
    { to: '/interfaces', label: 'Interfaces', icon: Cable },
    { to: '/anomalies', label: 'Anomaly Detection', icon: BrainCircuit },
  ] },
  { section: 'Manage', items: [
    { to: '/devices', label: 'Network Devices', icon: Server },
    { to: '/discovery', label: 'Discovery', icon: Radar },
    { to: '/incidents', label: 'Alerts & Incidents', icon: Siren },
  ] },
  { section: 'Insights', items: [
    { to: '/analytics', label: 'Analytics', icon: BarChart3 },
    { to: '/reports', label: 'Reports', icon: FileSpreadsheet },
  ] },
]

export function Sidebar({ mobile, onNavigate }: { mobile?: boolean; onNavigate?: () => void }) {
  const { sidebarCollapsed, setSidebarCollapsed } = usePrefs()
  const collapsed = !mobile && sidebarCollapsed

  const item = (to: string, label: string, Icon: typeof Network, end?: boolean) => {
    const link = (
      <NavLink key={to} to={to} end={end} onClick={onNavigate}
        className={({ isActive }) => cn(
          'group relative flex h-9 items-center gap-3 rounded-md px-2.5 text-[13px] font-medium text-sidebar-foreground/80 transition-colors hover:bg-sidebar-active hover:text-white',
          isActive && 'bg-sidebar-active text-white',
          collapsed && 'justify-center px-0',
        )}>
        {({ isActive }) => (
          <>
            <span aria-hidden className={cn('absolute left-0 top-1/2 h-5 w-[3px] -translate-y-1/2 rounded-r bg-primary transition-opacity', isActive ? 'opacity-100' : 'opacity-0', collapsed && '-left-2')} />
            <Icon className={cn('size-[17px] shrink-0', isActive ? 'text-primary' : 'text-sidebar-muted group-hover:text-sidebar-foreground')} strokeWidth={1.9} />
            {!collapsed && <span className="truncate">{label}</span>}
          </>
        )}
      </NavLink>
    )
    return collapsed ? <Tooltip key={to} content={label} side="right">{link}</Tooltip> : link
  }

  return (
    <aside className={cn('flex h-full flex-col bg-sidebar text-sidebar-foreground transition-[width] duration-200', mobile ? 'w-64' : collapsed ? 'w-[64px]' : 'w-60')} aria-label="Primary navigation">
      <div className={cn('flex h-14 shrink-0 items-center border-b border-sidebar-border', collapsed ? 'justify-center' : 'px-4')}>
        <Logo compact={collapsed} />
      </div>
      <nav className="flex-1 space-y-5 overflow-y-auto scrollbar-thin px-2.5 py-4">
        {NAV.map((group) => (
          <div key={group.section} className="space-y-0.5">
            {!collapsed ? <div className="px-2.5 pb-1.5 text-[10px] font-semibold uppercase tracking-[0.14em] text-sidebar-muted">{group.section}</div> : <div className="mx-3 mb-2 h-px bg-sidebar-border" />}
            {group.items.map((i) => item(i.to, i.label, i.icon, i.end))}
          </div>
        ))}
      </nav>
      <div className="space-y-0.5 border-t border-sidebar-border px-2.5 py-3">
        {item('/settings', 'Settings', Settings)}
        {!mobile && (
          <button type="button" onClick={() => setSidebarCollapsed(!collapsed)} aria-label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
            className={cn('flex h-9 w-full cursor-pointer items-center gap-3 rounded-md px-2.5 text-[12px] text-sidebar-muted hover:bg-sidebar-active hover:text-sidebar-foreground', collapsed && 'justify-center px-0')}>
            <ChevronsLeft className={cn('size-4 transition-transform', collapsed && 'rotate-180')} />
            {!collapsed && 'Collapse'}
          </button>
        )}
      </div>
    </aside>
  )
}
