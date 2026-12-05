// Access-token storage. The token is a short-lived JWT (8 h) — kept in sessionStorage so it does
// not outlive the browser session.
const KEY = 'ng.token'
type Listener = () => void
const listeners = new Set<Listener>()

export const session = {
  get token(): string | null {
    return sessionStorage.getItem(KEY)
  },
  set(token: string) {
    sessionStorage.setItem(KEY, token)
  },
  clear() {
    sessionStorage.removeItem(KEY)
    listeners.forEach((l) => l())
  },
  /** Called when the API answers 401 so the app can redirect to login. */
  onExpired(listener: Listener) {
    listeners.add(listener)
    return () => { listeners.delete(listener) }
  },
}
