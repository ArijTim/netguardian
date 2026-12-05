import { httpApi } from './httpApi'
import type { NetGuardianApi } from './types'

/** VITE_USE_MOCKS=true → in-browser simulated API (UI development); otherwise the real gateway. */
export const USE_MOCKS = import.meta.env.VITE_USE_MOCKS === 'true'

/**
 * Live binding: the real client by default. In mock mode `initApi()` swaps in the simulated API, loaded on
 * demand so that the mock generator and its seed data are not part of the production bundle's main chunk.
 */
export let api: NetGuardianApi = httpApi

export async function initApi(): Promise<void> {
  if (USE_MOCKS) api = (await import('./mock/mockApi')).mockApi
}
