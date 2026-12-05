import { lazy } from 'react'
import { BrowserRouter, Navigate, Route, Routes } from 'react-router'
import { Toaster } from 'sonner'
import { ConfirmProvider } from '@/components/common/ConfirmDialog'
import { ErrorBoundary } from '@/components/common/states'
import { ProtectedLayout } from '@/components/layout/AppLayout'
import { TooltipProvider } from '@/components/ui/primitives'
import { AuthProvider } from '@/contexts/AuthContext'
import { PreferencesProvider, usePrefs } from '@/contexts/PreferencesContext'
import { LoginPage } from '@/pages/LoginPage'

const OverviewPage = lazy(() => import('@/pages/OverviewPage'))
const DevicesPage = lazy(() => import('@/pages/DevicesPage'))
const DeviceFormPage = lazy(() => import('@/pages/DeviceFormPage'))
const DeviceDetailPage = lazy(() => import('@/pages/DeviceDetailPage'))
const DiscoveryPage = lazy(() => import('@/pages/DiscoveryPage'))
const TopologyPage = lazy(() => import('@/pages/TopologyPage'))
const MonitoringPage = lazy(() => import('@/pages/MonitoringPage'))
const InterfacesPage = lazy(() => import('@/pages/InterfacesPage'))
const IncidentsPage = lazy(() => import('@/pages/IncidentsPage'))
const IncidentDetailPage = lazy(() => import('@/pages/IncidentDetailPage'))
const AnomaliesPage = lazy(() => import('@/pages/AnomaliesPage'))
const AnalyticsPage = lazy(() => import('@/pages/AnalyticsPage'))
const ReportsPage = lazy(() => import('@/pages/ReportsPage'))
const SettingsPage = lazy(() => import('@/pages/SettingsPage'))
const NotFoundPage = lazy(() => import('@/pages/NotFoundPage'))

function ThemedToaster() {
  const { resolvedTheme } = usePrefs()
  return <Toaster theme={resolvedTheme} position="bottom-right" richColors closeButton toastOptions={{ className: 'font-sans text-[13px]' }} />
}

export function App() {
  return (
    <ErrorBoundary>
      <PreferencesProvider>
        <TooltipProvider delayDuration={250}>
          <AuthProvider>
            <ConfirmProvider>
              <BrowserRouter>
                <Routes>
                  <Route path="/login" element={<LoginPage />} />
                  <Route path="/register" element={<LoginPage mode="register" />} />
                  <Route element={<ProtectedLayout />}>
                    <Route index element={<OverviewPage />} />
                    <Route path="devices" element={<DevicesPage />} />
                    <Route path="devices/new" element={<DeviceFormPage />} />
                    <Route path="devices/:id" element={<DeviceDetailPage />} />
                    <Route path="devices/:id/edit" element={<DeviceFormPage />} />
                    <Route path="discovery" element={<DiscoveryPage />} />
                    <Route path="topology" element={<TopologyPage />} />
                    <Route path="monitoring" element={<MonitoringPage />} />
                    <Route path="interfaces" element={<InterfacesPage />} />
                    <Route path="incidents" element={<IncidentsPage />} />
                    <Route path="incidents/:id" element={<IncidentDetailPage />} />
                    <Route path="anomalies" element={<AnomaliesPage />} />
                    <Route path="analytics" element={<AnalyticsPage />} />
                    <Route path="reports" element={<ReportsPage />} />
                    <Route path="settings" element={<SettingsPage />} />
                    <Route path="overview" element={<Navigate to="/" replace />} />
                    <Route path="*" element={<NotFoundPage />} />
                  </Route>
                </Routes>
              </BrowserRouter>
              <ThemedToaster />
            </ConfirmProvider>
          </AuthProvider>
        </TooltipProvider>
      </PreferencesProvider>
    </ErrorBoundary>
  )
}
