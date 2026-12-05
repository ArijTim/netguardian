import { useEffect, useRef } from 'react'

/** On layouts where a detail panel stacks below its list (< 2xl), bring it into view when `key` changes. */
export function useScrollIntoViewOnChange<T extends HTMLElement>(key: unknown, enabled = true) {
  const ref = useRef<T>(null)
  const prev = useRef(key)
  useEffect(() => {
    // compare with the previous key (not a "first run" flag) so StrictMode's double effect run is a no-op
    if (prev.current === key) return
    prev.current = key
    if (!enabled || window.innerWidth >= 1536) return
    ref.current?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }, [key, enabled])
  return ref
}
