import { useCallback, useEffect, useRef, useState } from 'react'

export interface QueryState<T> {
  data: T | undefined
  error: unknown
  loading: boolean      // first load (no data yet)
  refreshing: boolean   // background refresh with data already shown
  reload: () => Promise<void>
  setData: (updater: T | ((prev: T | undefined) => T)) => void
}

/**
 * Minimal data-fetching hook: re-runs when `deps` change, optional polling, ignores stale responses.
 * Deliberately tiny — the app has no need for a full cache library.
 */
export function useQuery<T>(fetcher: () => Promise<T>, deps: unknown[], options: { refreshMs?: number; enabled?: boolean } = {}): QueryState<T> {
  const { refreshMs, enabled = true } = options
  const [data, setDataState] = useState<T>()
  const [error, setError] = useState<unknown>()
  const [loading, setLoading] = useState(enabled)
  const [refreshing, setRefreshing] = useState(false)
  const seq = useRef(0)
  const fetcherRef = useRef(fetcher)
  fetcherRef.current = fetcher
  const hasData = useRef(false)

  const run = useCallback(async (background: boolean) => {
    const id = ++seq.current
    if (background) setRefreshing(true)
    else if (!hasData.current) setLoading(true)
    try {
      const result = await fetcherRef.current()
      if (id !== seq.current) return
      hasData.current = true
      setDataState(result)
      setError(undefined)
    } catch (e) {
      if (id !== seq.current) return
      setError(e)
    } finally {
      if (id === seq.current) { setLoading(false); setRefreshing(false) }
    }
  }, [])

  useEffect(() => {
    if (!enabled) { setLoading(false); return }
    void run(false)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [enabled, run, ...deps])

  useEffect(() => {
    if (!enabled || !refreshMs) return
    const t = setInterval(() => { if (document.visibilityState === 'visible') void run(true) }, refreshMs)
    return () => clearInterval(t)
  }, [enabled, refreshMs, run])

  const setData = useCallback((updater: T | ((prev: T | undefined) => T)) => {
    setDataState((prev) => (typeof updater === 'function' ? (updater as (p: T | undefined) => T)(prev) : updater))
  }, [])

  return { data, error, loading, refreshing, reload: () => run(true), setData }
}

export function useDebounced<T>(value: T, delay = 250): T {
  const [v, setV] = useState(value)
  useEffect(() => {
    const t = setTimeout(() => setV(value), delay)
    return () => clearTimeout(t)
  }, [value, delay])
  return v
}

/** Run an async action with a pending flag (buttons, forms). */
export function useAction<A extends unknown[], R>(fn: (...args: A) => Promise<R>) {
  const [pending, setPending] = useState(false)
  const run = useCallback(async (...args: A): Promise<R> => {
    setPending(true)
    try { return await fn(...args) } finally { setPending(false) }
  }, [fn])
  return [run, pending] as const
}
