import { Activity, Cable, Download, FileSpreadsheet, Gauge, Loader2, Siren, Timer } from 'lucide-react'
import { useState } from 'react'
import { toast } from 'sonner'
import { DevicePicker, downloadCsv } from '@/components/analytics/DevicePicker'
import { PageHeader } from '@/components/common/PageHeader'
import { EmptyState, ErrorState } from '@/components/common/states'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/primitives'
import { useRangeQuery } from '@/contexts/PreferencesContext'
import { useQuery } from '@/hooks/useQuery'
import { formatDateTime } from '@/lib/format'
import { cn } from '@/lib/utils'
import { api } from '@/services/api'
import { errorMessage } from '@/services/errors'
import type { ReportType } from '@/types/api'

const REPORTS: { type: ReportType; title: string; description: string; icon: typeof Gauge }[] = [
  { type: 'availability', title: 'Device availability', description: 'Availability %, downtime, outages, average RTT and loss per device.', icon: Gauge },
  { type: 'latency', title: 'Latency', description: 'ICMP round-trip time series per device.', icon: Timer },
  { type: 'packet-loss', title: 'Packet loss', description: 'ICMP loss percentage series per device.', icon: Activity },
  { type: 'bandwidth', title: 'Bandwidth consumption', description: 'Inbound/outbound throughput series per device.', icon: FileSpreadsheet },
  { type: 'interfaces', title: 'Interface utilization', description: 'Average, p95 and max utilization per interface.', icon: Cable },
  { type: 'incidents', title: 'Incidents', description: 'Incidents opened in the period with timestamps and duration (MTTR input).', icon: Siren },
]

/** Minimal CSV reader for our own exports (quoted fields with doubled quotes). */
function parseCsv(text: string): string[][] {
  const rows: string[][] = []
  for (const line of text.split('\n')) {
    if (!line || line.startsWith('#')) continue
    const out: string[] = []
    let cur = ''
    let quoted = false
    for (let i = 0; i < line.length; i++) {
      const ch = line[i] as string
      if (quoted) { if (ch === '"' && line[i + 1] === '"') { cur += '"'; i++ } else if (ch === '"') quoted = false; else cur += ch }
      else if (ch === '"') quoted = true
      else if (ch === ',') { out.push(cur); cur = '' }
      else cur += ch
    }
    out.push(cur)
    rows.push(out)
  }
  return rows
}

export default function ReportsPage() {
  const range = useRangeQuery()
  const [type, setType] = useState<ReportType>('availability')
  const [deviceIds, setDeviceIds] = useState<string[]>([])
  const [downloading, setDownloading] = useState(false)
  const q = { ...range, deviceIds: deviceIds.length ? deviceIds : undefined }
  const preview = useQuery(async () => parseCsv(await (await api.analytics.reportCsv(type, q)).text()), [type, range.from, range.to, range.environment, deviceIds.join()])
  const header = preview.data?.[0] ?? []
  const body = preview.data?.slice(1) ?? []
  const meta = REPORTS.find((r) => r.type === type)

  async function download() {
    setDownloading(true)
    try { await downloadCsv(await api.analytics.reportCsv(type, q), `netguardian-${type}-${range.from.slice(0, 10)}_${range.to.slice(0, 10)}.csv`); toast.success('Report downloaded') }
    catch (e) { toast.error('Export failed', { description: errorMessage(e) }) } finally { setDownloading(false) }
  }

  return (
    <>
      <PageHeader title="Reports" description={<>CSV exports for {formatDateTime(range.from)} → {formatDateTime(range.to)}. The period follows the global time range selector.</>}
        actions={<DevicePicker value={deviceIds} onChange={setDeviceIds} />} />
      <div className="grid gap-4 xl:grid-cols-[320px_1fr]">
        <div className="grid gap-2 self-start sm:grid-cols-2 xl:grid-cols-1">
          {REPORTS.map((r, i) => (
            <button key={r.type} type="button" onClick={() => setType(r.type)} style={{ animationDelay: `${i * 35}ms` }}
              className={cn('flex cursor-pointer items-start gap-3 rounded-lg border bg-card p-3 text-left transition-colors animate-fade-up', type === r.type ? 'border-primary ring-2 ring-primary/15' : 'border-border hover:border-primary/40')}>
              <span className={cn('grid size-8 shrink-0 place-items-center rounded-md', type === r.type ? 'bg-primary text-white' : 'bg-muted text-muted-foreground')}><r.icon className="size-4" /></span>
              <span><span className="block text-[13px] font-medium">{r.title}</span><span className="block text-[11.5px] text-muted-foreground">{r.description}</span></span>
            </button>
          ))}
        </div>
        <Card className="min-w-0 animate-fade-up">
          <CardHeader>
            <div><CardTitle>{meta?.title} — preview</CardTitle><CardDescription>{preview.data ? `${body.length} rows · ${header.length} columns` : 'Generating…'}</CardDescription></div>
            <Button onClick={download} disabled={downloading || !body.length}>{downloading ? <Loader2 className="animate-spin" /> : <Download />}Download CSV</Button>
          </CardHeader>
          <CardContent className="px-0 pb-0">
            {preview.loading ? <div className="space-y-2 p-4">{Array.from({ length: 8 }, (_, i) => <Skeleton key={i} className="h-6" />)}</div> : preview.error ? <ErrorState error={preview.error} onRetry={preview.reload} /> : body.length === 0 ? <EmptyState title="No data for this period" /> : (
              <div className="max-h-[560px] overflow-auto scrollbar-thin border-t border-border">
                <table className="w-full text-[12px]">
                  <thead className="sticky top-0 bg-muted"><tr>{header.map((h) => <th key={h} className="whitespace-nowrap px-3 py-2 text-left font-mono text-[11px] font-semibold text-muted-foreground">{h}</th>)}</tr></thead>
                  <tbody className="divide-y divide-border">
                    {body.slice(0, 100).map((row, i) => <tr key={i} className="hover:bg-muted/40">{row.map((c, j) => <td key={j} className="whitespace-nowrap px-3 py-1.5 font-mono">{c}</td>)}</tr>)}
                  </tbody>
                </table>
                {body.length > 100 && <p className="border-t border-border px-4 py-2 text-xs text-muted-foreground">Showing 100 of {body.length} rows — download for the full report.</p>}
              </div>
            )}
          </CardContent>
        </Card>
      </div>
    </>
  )
}
