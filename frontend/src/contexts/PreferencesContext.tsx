import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react'
import type { Environment } from '@/types/api'

export type Theme = 'light' | 'dark' | 'system'
export type RangeKey = '15m' | '1h' | '6h' | '24h' | '7d' | '30d' | 'custom'

export const RANGE_OPTIONS: { key: Exclude<RangeKey, 'custom'>; label: string; ms: number }[] = [
  { key: '15m', label: 'Last 15 minutes', ms: 15 * 60_000 },
  { key: '1h', label: 'Last hour', ms: 3_600_000 },
  { key: '6h', label: 'Last 6 hours', ms: 6 * 3_600_000 },
  { key: '24h', label: 'Last 24 hours', ms: 86_400_000 },
  { key: '7d', label: 'Last 7 days', ms: 7 * 86_400_000 },
  { key: '30d', label: 'Last 30 days', ms: 30 * 86_400_000 },
]

interface Prefs {
  theme: Theme
  resolvedTheme: 'light' | 'dark'
  setTheme(t: Theme): void
  environment: Environment | 'ALL'
  setEnvironment(e: Environment | 'ALL'): void
  rangeKey: RangeKey
  customRange: { from: string; to: string } | null
  setRange(key: RangeKey, custom?: { from: string; to: string }): void
  /** Resolved range — recomputed on each tick so relative ranges slide with time. */
  range: { from: string; to: string }
  tick: number
  live: boolean
  setLive(v: boolean): void
  sidebarCollapsed: boolean
  setSidebarCollapsed(v: boolean): void
}

const Ctx = createContext<Prefs | null>(null)
const read = <T,>(key: string, fallback: T): T => {
  try { const v = localStorage.getItem(key); return v ? (JSON.parse(v) as T) : fallback } catch { return fallback }
}
const write = (key: string, v: unknown) => { try { localStorage.setItem(key, JSON.stringify(v)) } catch { /* private mode */ } }

export function PreferencesProvider({ children }: { children: ReactNode }) {
  const [theme, setThemeState] = useState<Theme>(() => (localStorage.getItem('ng.theme') as Theme | null) ?? 'system')
  const [systemDark, setSystemDark] = useState(() => matchMedia('(prefers-color-scheme: dark)').matches)
  const [environment, setEnvState] = useState<Environment | 'ALL'>(() => read('ng.env', 'ALL'))
  const [rangeKey, setRangeKey] = useState<RangeKey>(() => read('ng.range', '24h'))
  const [customRange, setCustomRange] = useState<{ from: string; to: string } | null>(() => read('ng.customRange', null))
  const [live, setLiveState] = useState(() => read('ng.live', true))
  const [sidebarCollapsed, setCollapsed] = useState(() => read('ng.sidebar', false))
  const [tick, setTick] = useState(() => Date.now())

  useEffect(() => {
    const mq = matchMedia('(prefers-color-scheme: dark)')
    const on = (e: MediaQueryListEvent) => setSystemDark(e.matches)
    mq.addEventListener('change', on)
    return () => mq.removeEventListener('change', on)
  }, [])
  const resolvedTheme = theme === 'system' ? (systemDark ? 'dark' : 'light') : theme
  useEffect(() => { document.documentElement.classList.toggle('dark', resolvedTheme === 'dark') }, [resolvedTheme])

  // Live mode: slide relative ranges every 30 s; pages re-fetch when `range` changes.
  useEffect(() => {
    if (!live || rangeKey === 'custom') return
    const t = setInterval(() => setTick(Date.now()), 30_000)
    return () => clearInterval(t)
  }, [live, rangeKey])

  const setTheme = useCallback((t: Theme) => { setThemeState(t); localStorage.setItem('ng.theme', t) }, [])
  const setEnvironment = useCallback((e: Environment | 'ALL') => { setEnvState(e); write('ng.env', e) }, [])
  const setRange = useCallback((key: RangeKey, custom?: { from: string; to: string }) => {
    setRangeKey(key); write('ng.range', key)
    if (custom) { setCustomRange(custom); write('ng.customRange', custom) }
    setTick(Date.now())
  }, [])
  const setLive = useCallback((v: boolean) => { setLiveState(v); write('ng.live', v); setTick(Date.now()) }, [])
  const setSidebarCollapsed = useCallback((v: boolean) => { setCollapsed(v); write('ng.sidebar', v) }, [])

  const range = useMemo(() => {
    if (rangeKey === 'custom' && customRange) return customRange
    const ms = RANGE_OPTIONS.find((r) => r.key === rangeKey)?.ms ?? 86_400_000
    const to = Math.floor(tick / 30_000) * 30_000
    return { from: new Date(to - ms).toISOString(), to: new Date(to).toISOString() }
  }, [rangeKey, customRange, tick])

  const value = useMemo<Prefs>(() => ({
    theme, resolvedTheme, setTheme, environment, setEnvironment, rangeKey, customRange, setRange, range, tick, live, setLive, sidebarCollapsed, setSidebarCollapsed,
  }), [theme, resolvedTheme, setTheme, environment, setEnvironment, rangeKey, customRange, setRange, range, tick, live, setLive, sidebarCollapsed, setSidebarCollapsed])
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>
}

export function usePrefs(): Prefs {
  const ctx = useContext(Ctx)
  if (!ctx) throw new Error('usePrefs must be used inside PreferencesProvider')
  return ctx
}

/** Range + environment in the shape every API range query expects. */
export function useRangeQuery() {
  const { range, environment } = usePrefs()
  return useMemo(() => ({ from: range.from, to: range.to, environment: environment === 'ALL' ? undefined : environment }), [range, environment])
}
