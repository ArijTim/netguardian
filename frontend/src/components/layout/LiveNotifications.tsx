import { useNavigate } from 'react-router'
import { toast } from 'sonner'
import { useLiveEvents } from '@/hooks/useLiveEvents'

/** Toasts for the live events an operator must not miss: outages, recoveries, degradations and anomalies. */
export function LiveNotifications() {
  const navigate = useNavigate()
  useLiveEvents((e) => {
    if (e.type === 'device.status') {
      const open = { label: 'Open', onClick: () => navigate(`/devices/${e.deviceId}`) }
      if (e.to === 'DOWN') toast.error(`${e.deviceName} is down`, { description: `Was ${e.from.toLowerCase()} — ICMP checks failing.`, action: open, duration: 10_000 })
      else if (e.to === 'WARNING') toast.warning(`${e.deviceName} is degraded`, { description: 'Latency or packet loss above its threshold.', action: open })
      else if (e.to === 'UP' && (e.from === 'DOWN' || e.from === 'WARNING')) toast.success(`${e.deviceName} recovered`, { description: `Back up after ${e.from.toLowerCase()}.`, action: open })
    } else if (e.type === 'anomaly.detected') {
      toast.warning(`Anomaly on ${e.anomaly.metricKey}`, {
        description: e.anomaly.explanation,
        action: { label: 'Review', onClick: () => navigate('/anomalies') },
      })
    }
  })
  return null
}
