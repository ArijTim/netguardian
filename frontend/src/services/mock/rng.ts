// Deterministic pseudo-random helpers so mock data is stable across reloads.

export function hashString(s: string): number {
  let h = 2166136261 >>> 0
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i)
    h = Math.imul(h, 16777619) >>> 0
  }
  return h >>> 0
}

export function mulberry32(seed: number): () => number {
  let a = seed >>> 0
  return () => {
    a = (a + 0x6d2b79f5) >>> 0
    let t = a
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

/** Uniform [0,1) noise for a (key, bucket) pair — same input, same output. */
export function noise(key: string, bucket: number): number {
  return mulberry32(hashString(key) ^ Math.imul(bucket, 2654435761))()
}

/** Approx. standard normal noise for a (key, bucket) pair. */
export function gaussian(key: string, bucket: number): number {
  const r = mulberry32(hashString(key) ^ Math.imul(bucket, 2246822519))
  return (r() + r() + r() + r() - 2) * 1.732
}

export function seededUuid(key: string): string {
  const r = mulberry32(hashString(key))
  const hex = Array.from({ length: 32 }, () => Math.floor(r() * 16).toString(16)).join('')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-4${hex.slice(13, 16)}-a${hex.slice(17, 20)}-${hex.slice(20, 32)}`
}

export function pick<T>(r: () => number, items: readonly T[]): T {
  return items[Math.floor(r() * items.length)] as T
}
