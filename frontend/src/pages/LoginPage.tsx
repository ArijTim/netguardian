import { ArrowRight, Eye, EyeOff, FlaskConical, Lock, ShieldCheck } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { Link, Navigate, useLocation, useNavigate } from 'react-router'
import { toast } from 'sonner'
import { Button } from '@/components/ui/button'
import { Field, Input } from '@/components/ui/input'
import { LogoMark } from '@/components/layout/Logo'
import { FullPageLoader } from '@/components/layout/AppLayout'
import { useAuth } from '@/contexts/AuthContext'
import { ApiError, errorMessage } from '@/services/errors'
import { USE_MOCKS } from '@/services/api'

const DEMO_USERS = [
  ['admin', 'ADMIN'],
  ['n.martin', 'NETWORK_ADMIN'],
  ['k.benali', 'NETWORK_OPERATOR'],
  ['auditor', 'VIEWER'],
] as const

export function LoginPage({ mode = 'login' }: { mode?: 'login' | 'register' }) {
  const { user, initializing, login, register } = useAuth()
  const navigate = useNavigate()
  const location = useLocation()
  const from = (location.state as { from?: string } | null)?.from ?? '/'
  const [form, setForm] = useState({ username: '', password: '', email: '', fullName: '' })
  const [showPw, setShowPw] = useState(false)
  const [pending, setPending] = useState(false)
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [formError, setFormError] = useState<string | null>(null)

  if (initializing) return <FullPageLoader />
  if (user) return <Navigate to={from} replace />

  const set = (k: keyof typeof form) => (e: React.ChangeEvent<HTMLInputElement>) => setForm((f) => ({ ...f, [k]: e.target.value }))

  async function onSubmit(e: FormEvent) {
    e.preventDefault()
    setErrors({}); setFormError(null)
    if (!form.username.trim() || !form.password) { setFormError('Enter your username and password.'); return }
    setPending(true)
    try {
      if (mode === 'login') await login({ username: form.username, password: form.password })
      else await register({ username: form.username, password: form.password, email: form.email, fullName: form.fullName })
      if (mode === 'register') toast.success('Account created', { description: 'New accounts start with read-only (VIEWER) access.' })
      navigate(from, { replace: true })
    } catch (err) {
      if (err instanceof ApiError && err.problem.errors) setErrors(Object.fromEntries(err.problem.errors.map((x) => [x.field, x.message])))
      setFormError(errorMessage(err))
    } finally {
      setPending(false)
    }
  }

  return (
    <div className="grid min-h-dvh lg:grid-cols-[1.1fr_1fr]">
      {/* ------------------------------------------------ brand panel */}
      <div className="relative hidden overflow-hidden bg-[#0b1120] text-slate-300 lg:flex lg:flex-col lg:justify-between lg:p-12">
        <div className="pointer-events-none absolute inset-0 opacity-[0.35]" style={{ backgroundImage: 'linear-gradient(rgb(148 163 184 / 0.08) 1px, transparent 1px), linear-gradient(90deg, rgb(148 163 184 / 0.08) 1px, transparent 1px)', backgroundSize: '32px 32px' }} />
        <div className="relative flex items-center gap-3">
          <LogoMark className="size-9" />
          <div className="text-lg font-semibold tracking-tight text-white">Net<span className="text-primary">Guardian</span></div>
        </div>
        <TopologyArt />
        <div className="relative max-w-md space-y-4">
          <h2 className="text-[28px] font-semibold leading-tight tracking-tight text-white">See every link, every hop,<br />before your users do.</h2>
          <p className="text-sm leading-relaxed text-slate-400">ICMP and SNMP monitoring, documented topology, anomaly detection and incident workflows in one console — limited to the networks you authorize.</p>
          <div className="flex gap-6 pt-2 font-mono text-[11px] uppercase tracking-[0.14em] text-slate-500">
            <span>SNMP v2c / v3</span><span>ICMP</span><span>Isolation Forest</span>
          </div>
        </div>
      </div>

      {/* ------------------------------------------------ form */}
      <div className="flex items-center justify-center bg-card/60 px-6 py-12">
        <div className="w-full max-w-sm animate-fade-up">
          <div className="mb-8 lg:hidden"><LogoMark className="size-10" /></div>
          <div className="eyebrow mb-2 flex items-center gap-1.5"><Lock className="size-3" />{mode === 'login' ? 'Secure sign-in' : 'Create account'}</div>
          <h1 className="text-2xl font-semibold tracking-tight">{mode === 'login' ? 'Sign in to the console' : 'Request read-only access'}</h1>
          <p className="mt-1 text-[13px] text-muted-foreground">{mode === 'login' ? 'Use your NetGuardian account.' : 'An administrator can grant operator rights later.'}</p>

          <form onSubmit={onSubmit} className="mt-7 space-y-4" noValidate>
            {mode === 'register' && (
              <>
                <Field label="Full name" error={errors.fullName} htmlFor="fullName"><Input id="fullName" value={form.fullName} onChange={set('fullName')} autoComplete="name" aria-invalid={!!errors.fullName} /></Field>
                <Field label="Email" error={errors.email} htmlFor="email"><Input id="email" type="email" value={form.email} onChange={set('email')} autoComplete="email" aria-invalid={!!errors.email} /></Field>
              </>
            )}
            <Field label="Username" error={errors.username} htmlFor="username">
              <Input id="username" value={form.username} onChange={set('username')} autoComplete="username" autoFocus aria-invalid={!!errors.username} className="font-mono" />
            </Field>
            <Field label="Password" error={errors.password} hint={mode === 'register' ? 'At least 12 characters, with a letter and a digit.' : undefined} htmlFor="password">
              <div className="relative">
                <Input id="password" type={showPw ? 'text' : 'password'} value={form.password} onChange={set('password')} autoComplete={mode === 'login' ? 'current-password' : 'new-password'} aria-invalid={!!errors.password} className="pr-10" />
                <button type="button" onClick={() => setShowPw((v) => !v)} className="absolute right-2 top-1/2 -translate-y-1/2 cursor-pointer rounded p-1 text-muted-foreground hover:text-foreground" aria-label={showPw ? 'Hide password' : 'Show password'}>
                  {showPw ? <EyeOff className="size-4" /> : <Eye className="size-4" />}
                </button>
              </div>
            </Field>
            {formError && <p role="alert" className="rounded-md border border-crit/25 bg-crit/5 px-3 py-2 text-xs text-crit">{formError}</p>}
            <Button type="submit" className="w-full" size="lg" disabled={pending}>
              {pending ? <span className="size-4 animate-spin rounded-full border-2 border-white border-t-transparent" /> : <ShieldCheck />}
              {mode === 'login' ? 'Sign in' : 'Create account'}
            </Button>
          </form>

          <p className="mt-5 text-center text-xs text-muted-foreground">
            {mode === 'login' ? <>No account? <Link to="/register" className="font-medium text-primary hover:underline">Register</Link></> : <>Already registered? <Link to="/login" className="font-medium text-primary hover:underline">Sign in</Link></>}
          </p>

          {USE_MOCKS && mode === 'login' && (
            <div className="mt-8 rounded-lg border border-dashed border-[#a855f7]/40 bg-[#a855f7]/[0.05] p-3.5">
              <div className="mb-2 flex items-center gap-1.5 text-xs font-semibold text-[#7e22ce] dark:text-[#d8b4fe]"><FlaskConical className="size-3.5" />Mock mode — demo accounts</div>
              <p className="mb-2.5 text-[11.5px] text-muted-foreground">Any password of 4+ characters works. Pick a role to see its permissions:</p>
              <div className="grid grid-cols-2 gap-1.5">
                {DEMO_USERS.map(([u, role]) => (
                  <button key={u} type="button" onClick={() => setForm((f) => ({ ...f, username: u, password: 'demo-password' }))}
                    className="flex cursor-pointer items-center justify-between gap-1 rounded-md border border-border bg-card px-2 py-1.5 text-left hover:border-primary/50">
                    <span className="font-mono text-[11.5px]">{u}</span><ArrowRight className="size-3 text-muted-foreground" />
                    <span className="sr-only">{role}</span>
                  </button>
                ))}
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  )
}

/** Decorative animated topology — pure SVG, respects reduced motion via global CSS. */
function TopologyArt() {
  const nodes: [number, number, string][] = [[250, 60, '#3b82f6'], [120, 150, '#3b82f6'], [380, 150, '#3b82f6'], [60, 250, '#10b981'], [180, 250, '#10b981'], [320, 250, '#f59e0b'], [440, 250, '#10b981'], [250, 330, '#10b981']]
  const edges: [number, number][] = [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5], [2, 6], [4, 7], [5, 7], [1, 2]]
  return (
    <svg viewBox="0 0 500 380" className="relative mx-auto w-full max-w-lg" aria-hidden>
      <defs>
        <radialGradient id="glow"><stop offset="0%" stopColor="#3b82f6" stopOpacity="0.35" /><stop offset="100%" stopColor="#3b82f6" stopOpacity="0" /></radialGradient>
      </defs>
      <circle cx="250" cy="190" r="190" fill="url(#glow)" />
      {edges.map(([a, b], i) => {
        const [x1, y1] = nodes[a] as [number, number, string]
        const [x2, y2] = nodes[b] as [number, number, string]
        return (
          <g key={i}>
            <line x1={x1} y1={y1} x2={x2} y2={y2} stroke="#334155" strokeWidth="1.2" />
            <circle r="2.4" fill="#93c5fd">
              <animateMotion dur={`${2.4 + (i % 4) * 0.7}s`} repeatCount="indefinite" path={`M${x1},${y1} L${x2},${y2}`} />
            </circle>
          </g>
        )
      })}
      {nodes.map(([x, y, c], i) => (
        <g key={i}>
          <circle cx={x} cy={y} r="15" fill="#0f172a" stroke={c} strokeWidth="1.6" />
          <circle cx={x} cy={y} r="4" fill={c}>
            {c === '#f59e0b' && <animate attributeName="opacity" values="1;0.3;1" dur="1.6s" repeatCount="indefinite" />}
          </circle>
        </g>
      ))}
    </svg>
  )
}
