import { FlaskConical, X } from 'lucide-react'
import { Dialog as DialogPrimitive } from 'radix-ui'
import { Suspense, useEffect, useState } from 'react'
import { Navigate, Outlet, useLocation } from 'react-router'
import { ErrorBoundary } from '@/components/common/states'
import { Skeleton } from '@/components/ui/primitives'
import { useAuth } from '@/contexts/AuthContext'
import { USE_MOCKS } from '@/services/api'
import { LiveNotifications } from './LiveNotifications'
import { Sidebar } from './Sidebar'
import { EnvironmentSelect, TopBar } from './TopBar'

export function ProtectedLayout() {
  const { user, initializing } = useAuth()
  const location = useLocation()
  const [mobileNav, setMobileNav] = useState(false)
  useEffect(() => setMobileNav(false), [location.pathname])

  if (initializing) return <FullPageLoader />
  if (!user) return <Navigate to="/login" replace state={{ from: location.pathname + location.search }} />

  return (
    <div className="flex h-dvh overflow-hidden">
      <LiveNotifications />
      <div className="hidden lg:block"><Sidebar /></div>
      <DialogPrimitive.Root open={mobileNav} onOpenChange={setMobileNav}>
        <DialogPrimitive.Portal>
          <DialogPrimitive.Overlay className="fixed inset-0 z-50 bg-slate-950/50 lg:hidden" />
          <DialogPrimitive.Content className="fixed inset-y-0 left-0 z-50 lg:hidden focus:outline-none">
            <DialogPrimitive.Title className="sr-only">Navigation</DialogPrimitive.Title>
            <DialogPrimitive.Description className="sr-only">Application sections</DialogPrimitive.Description>
            <div className="flex h-full flex-col bg-sidebar">
              <div className="min-h-0 flex-1"><Sidebar mobile onNavigate={() => setMobileNav(false)} /></div>
              <div className="border-t border-sidebar-border p-3 [&_button]:border-sidebar-border [&_button]:bg-sidebar-active [&_button]:text-sidebar-foreground">
                <div className="mb-1.5 text-[10px] font-semibold uppercase tracking-[0.14em] text-sidebar-muted">Environment</div>
                <EnvironmentSelect inline />
              </div>
            </div>
            <DialogPrimitive.Close className="absolute right-3 top-4 cursor-pointer rounded p-1 text-sidebar-muted hover:text-white" aria-label="Close navigation"><X className="size-4" /></DialogPrimitive.Close>
          </DialogPrimitive.Content>
        </DialogPrimitive.Portal>
      </DialogPrimitive.Root>

      <div className="flex min-w-0 flex-1 flex-col">
        <TopBar onOpenMobileNav={() => setMobileNav(true)} />
        {USE_MOCKS && <MockBanner />}
        <main className="flex-1 overflow-y-auto scrollbar-thin" id="main">
          <div className="mx-auto w-full max-w-[1600px] px-3 py-5 sm:px-6 sm:py-6">
            <ErrorBoundary key={location.pathname}>
              <Suspense fallback={<PageLoader />}><Outlet /></Suspense>
            </ErrorBoundary>
          </div>
        </main>
      </div>
    </div>
  )
}

function MockBanner() {
  return (
    <div className="flex items-center gap-2 border-b border-dashed border-[#a855f7]/40 bg-[#a855f7]/[0.06] px-5 py-1.5 text-[11.5px] text-[#7e22ce] dark:text-[#d8b4fe]">
      <FlaskConical className="size-3.5 shrink-0" />
      <span><strong className="font-semibold">Mock mode</strong> — the API runs in your browser and every value is simulated. No network was probed.</span>
    </div>
  )
}

export function PageLoader() {
  return (
    <div className="space-y-5" aria-busy="true">
      <Skeleton className="h-7 w-56" />
      <div className="grid grid-cols-2 gap-3 lg:grid-cols-6">{Array.from({ length: 6 }, (_, i) => <Skeleton key={i} className="h-28" />)}</div>
      <Skeleton className="h-72" />
    </div>
  )
}

export function FullPageLoader() {
  return (
    <div className="grid h-dvh place-items-center">
      <div className="flex items-center gap-3 text-sm text-muted-foreground">
        <span className="size-4 animate-spin rounded-full border-2 border-primary border-t-transparent" />Connecting to NetGuardian…
      </div>
    </div>
  )
}
