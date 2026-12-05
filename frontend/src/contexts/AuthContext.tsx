import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react'
import { api } from '@/services/api'
import { session } from '@/services/session'
import type { LoginRequest, RegisterRequest, Role, User } from '@/types/api'

interface AuthState {
  user: User | null
  initializing: boolean
  login(req: LoginRequest): Promise<void>
  register(req: RegisterRequest): Promise<void>
  logout(): void
  refreshUser(): Promise<void>
  hasRole(...roles: Role[]): boolean
}

const AuthContext = createContext<AuthState | null>(null)

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<User | null>(null)
  const [initializing, setInitializing] = useState(true)

  useEffect(() => {
    if (!session.token) { setInitializing(false); return }
    api.auth.me().then(setUser).catch(() => session.clear()).finally(() => setInitializing(false))
  }, [])

  useEffect(() => session.onExpired(() => setUser(null)), [])

  const login = useCallback(async (req: LoginRequest) => {
    const res = await api.auth.login(req)
    session.set(res.accessToken)
    setUser(res.user)
  }, [])
  const register = useCallback(async (req: RegisterRequest) => {
    const res = await api.auth.register(req)
    session.set(res.accessToken)
    setUser(res.user)
  }, [])
  const logout = useCallback(() => { session.clear(); setUser(null) }, [])
  const refreshUser = useCallback(async () => setUser(await api.auth.me()), [])
  const hasRole = useCallback((...roles: Role[]) => !!user && user.roles.some((r) => r === 'ADMIN' || roles.includes(r)), [user])

  const value = useMemo(() => ({ user, initializing, login, register, logout, refreshUser, hasRole }), [user, initializing, login, register, logout, refreshUser, hasRole])
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

export function useAuth(): AuthState {
  const ctx = useContext(AuthContext)
  if (!ctx) throw new Error('useAuth must be used inside AuthProvider')
  return ctx
}

/** Capability helpers matching the authorization matrix in docs/ARCHITECTURE.md. */
export function usePermissions() {
  const { hasRole } = useAuth()
  return {
    canManageDevices: hasRole('NETWORK_ADMIN'),
    canOperate: hasRole('NETWORK_ADMIN', 'NETWORK_OPERATOR'),
    isAdmin: hasRole(),
  }
}
