import { CheckCircle2, Loader2, XCircle } from 'lucide-react'
import { useEffect, useState } from 'react'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogFooter } from '@/components/ui/overlays'
import { DataSourceBadge } from '@/components/common/badges'
import { KeyValue } from '@/components/common/PageHeader'
import { formatMs, formatPct } from '@/lib/format'
import { api } from '@/services/api'
import { errorMessage } from '@/services/errors'
import type { ConnectivityTestResult, Device } from '@/types/api'

/** One-off ICMP (+ SNMP sysName when a credential is set). Not stored as monitoring history. */
export function ConnectivityTestDialog({ device, open, onOpenChange }: { device: Pick<Device, 'id' | 'name' | 'ipAddress' | 'credential'> | null; open: boolean; onOpenChange: (o: boolean) => void }) {
  const [result, setResult] = useState<ConnectivityTestResult | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [running, setRunning] = useState(false)

  const run = async () => {
    if (!device) return
    setRunning(true); setResult(null); setError(null)
    try { setResult(await api.devices.testConnectivity(device.id)) } catch (e) { setError(errorMessage(e)) } finally { setRunning(false) }
  }
  useEffect(() => { if (open) void run() /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [open, device?.id])

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={`Connectivity test — ${device?.name ?? ''}`} description={<span className="font-mono">{device?.ipAddress} · 4 ICMP echo requests{device?.credential ? ' + SNMP sysName' : ''}</span>}>
        {running && (
          <div className="flex items-center gap-3 rounded-lg border border-border bg-muted/40 p-4 text-[13px]">
            <Loader2 className="size-4 animate-spin text-primary" /> Probing {device?.ipAddress}…
          </div>
        )}
        {error && <p role="alert" className="rounded-md border border-crit/25 bg-crit/5 px-3 py-2 text-xs text-crit">{error}</p>}
        {result && (
          <div className="space-y-4 animate-fade-up">
            <div className={`flex items-center gap-3 rounded-lg border p-4 ${result.reachable ? 'border-up/30 bg-up/5' : 'border-crit/30 bg-crit/5'}`}>
              {result.reachable ? <CheckCircle2 className="size-6 text-up" /> : <XCircle className="size-6 text-crit" />}
              <div className="flex-1">
                <div className="font-medium">{result.reachable ? 'Host is reachable' : 'Host is unreachable'}</div>
                <div className="text-xs text-muted-foreground">{result.error ?? `${result.packetsReceived}/${result.packetsSent} replies received`}</div>
              </div>
              <DataSourceBadge source={result.source} />
            </div>
            <KeyValue items={[
              ['Packet loss', <span className="num">{formatPct(result.packetLossPct, 0)}</span>],
              ['RTT min / avg / max', <span className="num">{formatMs(result.rttMinMs)} / {formatMs(result.rttAvgMs)} / {formatMs(result.rttMaxMs)}</span>],
              ['SNMP', result.snmpOk === undefined ? 'No credential configured' : result.snmpOk ? <span className="font-mono">OK — sysName {result.sysName}</span> : 'No response'],
            ]} />
          </div>
        )}
        <DialogFooter>
          <Button variant="outline" onClick={() => onOpenChange(false)}>Close</Button>
          <Button onClick={run} disabled={running}>{running ? 'Testing…' : 'Run again'}</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
