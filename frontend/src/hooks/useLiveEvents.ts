import { useEffect, useRef } from 'react'
import { usePrefs } from '@/contexts/PreferencesContext'
import { api } from '@/services/api'
import type { StreamEvent } from '@/types/api'

/**
 * One shared connection to /monitoring/stream for the whole SPA: components register listeners, the stream is
 * opened with the first listener and closed with the last one (e.g. on logout, when the layout unmounts).
 */
type Listener = (e: StreamEvent) => void
const listeners = new Set<Listener>()
let unsubscribe: (() => void) | null = null

function add(l: Listener): () => void {
  listeners.add(l)
  if (!unsubscribe) unsubscribe = api.monitoring.subscribe((e) => listeners.forEach((x) => x(e)))
  return () => {
    listeners.delete(l)
    if (listeners.size === 0 && unsubscribe) { unsubscribe(); unsubscribe = null }
  }
}

/** Receives every live event while mounted. The latest callback is always used (no re-subscription). */
export function useLiveEvents(listener: Listener): void {
  const ref = useRef(listener)
  ref.current = listener
  useEffect(() => add((e) => ref.current(e)), [])
}

/**
 * Re-runs `reload` shortly after an event of the given types (debounced: a burst of status changes triggers one
 * refresh). Paused when the user turned live refresh off.
 */
export function useLiveRefresh(types: StreamEvent['type'][], reload: () => unknown, opts: { debounceMs?: number; deviceId?: string } = {}): void {
  const { live } = usePrefs()
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined)
  const key = types.join()
  useEffect(() => () => clearTimeout(timer.current), [])
  useLiveEvents((e) => {
    if (!live || !key.split(',').includes(e.type)) return
    if (opts.deviceId && deviceOf(e) !== opts.deviceId) return
    clearTimeout(timer.current)
    timer.current = setTimeout(() => void reload(), opts.debounceMs ?? 1500)
  })
}

export const deviceOf = (e: StreamEvent): string | undefined => (e.type === 'anomaly.detected' ? e.anomaly.deviceId : e.deviceId)
