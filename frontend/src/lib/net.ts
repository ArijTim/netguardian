// IPv4 helpers shared by forms and the mock API (server-side rules are re-checked by device-service).

export function parseIpv4(ip: string): number | null {
  const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(ip.trim())
  if (!m) return null
  const parts = m.slice(1).map(Number)
  if (parts.some((p) => p > 255)) return null
  return parts.reduce((acc, p) => acc * 256 + p, 0)
}

export function formatIpv4(n: number): string {
  return [24, 16, 8, 0].map((s) => Math.floor(n / 2 ** s) % 256).join('.')
}

export interface Cidr { network: number; prefix: number; size: number }
export function parseCidr(cidr: string): Cidr | null {
  const [ip, len] = cidr.trim().split('/')
  const base = parseIpv4(ip ?? '')
  const prefix = Number(len)
  if (base === null || !Number.isInteger(prefix) || prefix < 0 || prefix > 32) return null
  const size = 2 ** (32 - prefix)
  return { network: Math.floor(base / size) * size, prefix, size }
}

export function cidrContains(outer: Cidr, inner: Cidr): boolean {
  return inner.prefix >= outer.prefix && inner.network >= outer.network && inner.network + inner.size <= outer.network + outer.size
}

const PRIVATE = ['10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16'].map((c) => parseCidr(c) as Cidr)
export function isPrivateCidr(c: Cidr): boolean {
  return PRIVATE.some((p) => cidrContains(p, c))
}

export const isValidIpv4 = (ip: string) => parseIpv4(ip) !== null
export const isValidMac = (mac: string) => /^([0-9a-f]{2}[:-]){5}[0-9a-f]{2}$/i.test(mac.trim())

/** Usable host count of a range (/31 and /32 have no network/broadcast addresses). */
export function hostCount(c: Cidr): number {
  return c.prefix >= 31 ? c.size : c.size - 2
}
