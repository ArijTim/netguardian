import { Background, BackgroundVariant, Controls, MiniMap, ReactFlow, ReactFlowProvider, applyNodeChanges, useReactFlow, type Connection, type Edge, type Node, type NodeChange } from '@xyflow/react'
import { AlertTriangle, ArrowDownUp, ArrowLeftRight, ExternalLink, Filter, LayoutGrid, Link2, Trash2, X } from 'lucide-react'
import { useCallback, useEffect, useMemo, useState } from 'react'
import { Link } from 'react-router'
import { toast } from 'sonner'
import { DataSourceBadge, StatusBadge } from '@/components/common/badges'
import { useConfirm } from '@/components/common/ConfirmDialog'
import { KeyValue, PageHeader } from '@/components/common/PageHeader'
import { EmptyState, ErrorState } from '@/components/common/states'
import { DeviceTypeIcon } from '@/components/devices/DeviceTypeIcon'
import { buildGraph, type DeviceNodeData, type Direction, type Grouping } from '@/components/topology/layout'
import { nodeTypes } from '@/components/topology/nodes'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { NativeSelect } from '@/components/ui/input'
import { Checkbox, Popover, PopoverContent, PopoverTrigger, Skeleton, Switch } from '@/components/ui/primitives'
import { usePermissions } from '@/contexts/AuthContext'
import { usePrefs } from '@/contexts/PreferencesContext'
import { useQuery } from '@/hooks/useQuery'
import { DEVICE_TYPE_LABEL, formatPct, formatSpeed } from '@/lib/format'
import { cn } from '@/lib/utils'
import { api } from '@/services/api'
import { errorMessage } from '@/services/errors'
import { DEVICE_TYPES, type DeviceType, type TopologyLink } from '@/types/api'
import { useLiveRefresh } from '@/hooks/useLiveEvents'

export default function TopologyPage() {
  return <ReactFlowProvider><TopologyView /></ReactFlowProvider>
}

function TopologyView() {
  const { environment, live, resolvedTheme } = usePrefs()
  const { canManageDevices } = usePermissions()
  const confirm = useConfirm()
  const { fitView } = useReactFlow()
  const topo = useQuery(() => api.topology.get(), [], { refreshMs: live ? 30_000 : undefined })
  useLiveRefresh(['device.status'], () => topo.reload())

  const [dir, setDir] = useState<Direction>('TB')
  const [grouping, setGrouping] = useState<Grouping>('site')
  const [types, setTypes] = useState<Set<DeviceType>>(new Set(DEVICE_TYPES))
  const [problemsOnly, setProblemsOnly] = useState(false)
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [selectedEdge, setSelectedEdge] = useState<TopologyLink | null>(null)
  const [nodes, setNodes] = useState<Node[]>([])
  const [layoutKey, setLayoutKey] = useState(0)

  const visibleNodes = useMemo(() => (topo.data?.nodes ?? []).filter((n) => types.has(n.type) && (environment === 'ALL' || n.environment === environment)), [topo.data, types, environment])
  const graph = useMemo(() => buildGraph(visibleNodes, topo.data?.links ?? [], { dir, grouping, selectedId, problemsOnly }), [visibleNodes, topo.data?.links, dir, grouping, selectedId, problemsOnly])

  // Re-layout when structure/options change; keep user-dragged positions on live refreshes.
  const structureKey = `${visibleNodes.map((n) => n.deviceId).join()}|${dir}|${grouping}|${layoutKey}`
  useEffect(() => {
    setNodes(graph.nodes)
    // wait for React Flow to measure the new nodes before framing them
    const t = setTimeout(() => void fitView({ padding: 0.08, duration: 400 }), 120)
    return () => clearTimeout(t)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [structureKey])
  useEffect(() => {
    setNodes((prev) => {
      const byId = new Map(graph.nodes.map((n) => [n.id, n]))
      return prev.map((p) => { const n = byId.get(p.id); return n ? { ...p, data: n.data } : p })
    })
  }, [graph.nodes])

  const onNodesChange = useCallback((changes: NodeChange[]) => setNodes((ns) => applyNodeChanges(changes, ns)), [])
  const selected = visibleNodes.find((n) => n.deviceId === selectedId)
  const neighbours = useMemo(() => (topo.data?.links ?? []).filter((l) => l.sourceDeviceId === selectedId || l.targetDeviceId === selectedId), [topo.data, selectedId])
  const nameOf = (id: string) => topo.data?.nodes.find((n) => n.deviceId === id)?.name ?? id
  const counts = useMemo(() => ({ down: visibleNodes.filter((n) => n.status === 'DOWN').length, warn: visibleNodes.filter((n) => n.status === 'WARNING').length }), [visibleNodes])

  async function onConnect(c: Connection) {
    if (!canManageDevices || !c.source || !c.target) return
    const ok = await confirm({ title: 'Document a new link?', description: <>Add an Ethernet link between <b className="font-mono">{nameOf(c.source)}</b> and <b className="font-mono">{nameOf(c.target)}</b>. Only document connections that physically or logically exist.</>, confirmLabel: 'Add link' })
    if (!ok) return
    try { await api.topology.createLink({ sourceDeviceId: c.source, targetDeviceId: c.target, linkType: 'ETHERNET' }); toast.success('Link documented'); void topo.reload() } catch (e) { toast.error('Could not add link', { description: errorMessage(e) }) }
  }
  async function removeLink(l: TopologyLink) {
    const ok = await confirm({ title: 'Remove this documented link?', description: `${nameOf(l.sourceDeviceId)} ↔ ${nameOf(l.targetDeviceId)}`, confirmLabel: 'Remove link', destructive: true })
    if (!ok) return
    try { await api.topology.removeLink(l.id); setSelectedEdge(null); toast.success('Link removed'); void topo.reload() } catch (e) { toast.error('Could not remove link', { description: errorMessage(e) }) }
  }

  return (
    <>
      <PageHeader title="Network topology" description="Documented connections between devices — links are stored relationships, never inferred from IP addresses."
        actions={<div className="flex items-center gap-2 text-xs">
          {counts.down > 0 && <span className="inline-flex items-center gap-1 rounded-md bg-crit/10 px-2 py-1 font-medium text-crit"><AlertTriangle className="size-3.5" />{counts.down} down</span>}
          {counts.warn > 0 && <span className="inline-flex items-center gap-1 rounded-md bg-warn/10 px-2 py-1 font-medium text-[#b45309] dark:text-warn">{counts.warn} warning</span>}
        </div>} />

      <Card className="relative h-[calc(100dvh-215px)] min-h-[520px] overflow-hidden animate-fade-up">
        {/* toolbar */}
        <div className="absolute left-3 top-3 z-10 flex flex-wrap items-center gap-2 rounded-lg border border-border bg-card/95 p-1.5 shadow-sm backdrop-blur">
          <NativeSelect value={grouping} onChange={(e) => setGrouping(e.target.value as Grouping)} className="h-8 w-auto text-xs" aria-label="Group devices by">
            <option value="site">Group by location</option>
            <option value="segment">Group by segment</option>
            <option value="none">No grouping</option>
          </NativeSelect>
          <Popover>
            <PopoverTrigger asChild><Button variant="outline" size="sm"><Filter />Types{types.size < DEVICE_TYPES.length && <span className="num text-primary">{types.size}</span>}</Button></PopoverTrigger>
            <PopoverContent align="start" className="w-56 space-y-2">
              {DEVICE_TYPES.map((t) => (
                <label key={t} className="flex cursor-pointer items-center gap-2 text-[13px]">
                  <Checkbox checked={types.has(t)} onCheckedChange={(v) => setTypes((s) => { const n = new Set(s); if (v) n.add(t); else n.delete(t); return n })} />
                  <DeviceTypeIcon type={t} className="size-3.5" />{DEVICE_TYPE_LABEL[t]}
                </label>
              ))}
              <div className="flex gap-2 border-t border-border pt-2">
                <Button variant="ghost" size="sm" onClick={() => setTypes(new Set(DEVICE_TYPES))}>All</Button>
                <Button variant="ghost" size="sm" onClick={() => setTypes(new Set(['ROUTER', 'SWITCH', 'FIREWALL']))}>Network only</Button>
              </div>
            </PopoverContent>
          </Popover>
          <Button variant="outline" size="sm" onClick={() => setDir((d) => (d === 'TB' ? 'LR' : 'TB'))} aria-label="Toggle layout direction">{dir === 'TB' ? <ArrowDownUp /> : <ArrowLeftRight />}{dir === 'TB' ? 'Top-down' : 'Left-right'}</Button>
          <Button variant="outline" size="sm" onClick={() => setLayoutKey((k) => k + 1)}><LayoutGrid />Auto layout</Button>
          <label className="flex cursor-pointer items-center gap-2 px-1.5 text-xs font-medium"><Switch checked={problemsOnly} onCheckedChange={setProblemsOnly} />Highlight problems</label>
        </div>

        {topo.loading ? <div className="grid h-full place-items-center"><Skeleton className="h-3/4 w-3/4" /></div> : topo.error ? <ErrorState error={topo.error} onRetry={topo.reload} className="h-full" /> : visibleNodes.length === 0 ? (
          <EmptyState title="No device to display" description="Adjust the type filter or the environment selector." className="h-full" />
        ) : (
          <ReactFlow nodes={nodes} edges={graph.edges} nodeTypes={nodeTypes} onNodesChange={onNodesChange}
            onNodeClick={(_, n) => { if (n.type === 'device') { setSelectedId(n.id); setSelectedEdge(null) } }}
            onEdgeClick={(_, e: Edge) => { setSelectedEdge((e.data as { link: TopologyLink }).link); setSelectedId(null) }}
            onPaneClick={() => { setSelectedId(null); setSelectedEdge(null) }}
            onConnect={onConnect} nodesConnectable={canManageDevices}
            colorMode={resolvedTheme} minZoom={0.15} maxZoom={2} fitView proOptions={{ hideAttribution: true }}>
            <Background variant={BackgroundVariant.Dots} gap={18} size={1} color="var(--input)" />
            <Controls showInteractive={false} position="bottom-left" />
            <MiniMap pannable zoomable position="bottom-right" className="!hidden md:!block" nodeStrokeWidth={2}
              nodeColor={(n) => { const s = (n.data as DeviceNodeData | undefined)?.device?.status; return s === 'DOWN' ? '#ef4444' : s === 'WARNING' ? '#f59e0b' : n.type === 'group' ? 'transparent' : '#64748b' }} />
          </ReactFlow>
        )}

        {/* legend */}
        <div className="pointer-events-none absolute bottom-3 left-14 z-10 hidden gap-3 rounded-md border border-border bg-card/90 px-2.5 py-1.5 text-[10.5px] text-muted-foreground backdrop-blur lg:flex">
          <span className="flex items-center gap-1.5"><span className="h-0.5 w-5 bg-input" />Link up</span>
          <span className="flex items-center gap-1.5"><span className="h-0.5 w-5 bg-warn" />Degraded</span>
          <span className="flex items-center gap-1.5"><span className="h-0.5 w-5 bg-crit" />Down</span>
          <span className="flex items-center gap-1.5"><span className="h-0 w-5 border-t border-dashed border-muted-foreground" />VPN / virtual</span>
          {canManageDevices && <span className="flex items-center gap-1.5"><Link2 className="size-3" />Drag handle → handle to document a link</span>}
        </div>

        {/* detail panel */}
        {(selected || selectedEdge) && (
          <aside className="absolute inset-y-3 right-3 z-20 flex w-[320px] max-w-[calc(100%-1.5rem)] flex-col overflow-hidden rounded-lg border border-border bg-card shadow-xl ng-sheet" data-state="open">
            <div className="flex items-center justify-between border-b border-border px-4 py-3">
              <span className="text-[13px] font-semibold">{selected ? 'Device' : 'Documented link'}</span>
              <Button variant="ghost" size="icon-sm" onClick={() => { setSelectedId(null); setSelectedEdge(null) }} aria-label="Close panel"><X /></Button>
            </div>
            <div className="flex-1 space-y-4 overflow-y-auto scrollbar-thin p-4">
              {selected && (
                <>
                  <div className="flex items-center gap-3">
                    <span className="grid size-10 place-items-center rounded-lg border border-border bg-muted/50"><DeviceTypeIcon type={selected.type} className="size-5" /></span>
                    <div className="min-w-0">
                      <div className="truncate font-mono font-semibold">{selected.name}</div>
                      <div className="flex items-center gap-1.5"><StatusBadge status={selected.status} />{selected.environment === 'LAB' && <DataSourceBadge environment="LAB" />}</div>
                    </div>
                  </div>
                  <KeyValue items={[
                    ['IP address', <span className="num">{selected.ipAddress}</span>],
                    ['Type', DEVICE_TYPE_LABEL[selected.type]],
                    ['Location', selected.siteName],
                    ['Segment', selected.segmentName],
                    ['CPU', selected.cpuUtilPct !== undefined ? <span className="num">{formatPct(selected.cpuUtilPct, 0)}</span> : 'n/a (no SNMP)'],
                    ['Availability 24 h', <span className="num">{formatPct(selected.availabilityPct24h, 2)}</span>],
                  ]} />
                  <div>
                    <div className="eyebrow mb-2">Connections ({neighbours.length})</div>
                    <ul className="space-y-1.5">
                      {neighbours.map((l) => {
                        const other = l.sourceDeviceId === selected.deviceId ? l.targetDeviceId : l.sourceDeviceId
                        const localIf = l.sourceDeviceId === selected.deviceId ? l.sourceInterface : l.targetInterface
                        return (
                          <li key={l.id}>
                            <button type="button" onClick={() => setSelectedId(other)} className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-md border border-border px-2.5 py-1.5 text-left hover:border-primary/50">
                              <span className="min-w-0"><span className="block truncate font-mono text-[12px]">{nameOf(other)}</span><span className="text-[10.5px] text-muted-foreground">{localIf ?? 'port n/a'} · {l.linkType.toLowerCase()} {formatSpeed(l.bandwidthBps)}</span></span>
                              <span className={cn('size-2 shrink-0 rounded-full', l.status === 'UP' ? 'bg-up' : l.status === 'DOWN' ? 'bg-crit' : l.status === 'DEGRADED' ? 'bg-warn' : 'bg-unknown')} title={`Link ${l.status}`} />
                            </button>
                          </li>
                        )
                      })}
                    </ul>
                  </div>
                  <Button asChild className="w-full"><Link to={`/devices/${selected.deviceId}`}><ExternalLink />Open device details</Link></Button>
                </>
              )}
              {selectedEdge && (
                <>
                  <KeyValue items={[
                    ['From', <span className="font-mono">{nameOf(selectedEdge.sourceDeviceId)} {selectedEdge.sourceInterface && <span className="text-muted-foreground">({selectedEdge.sourceInterface})</span>}</span>],
                    ['To', <span className="font-mono">{nameOf(selectedEdge.targetDeviceId)} {selectedEdge.targetInterface && <span className="text-muted-foreground">({selectedEdge.targetInterface})</span>}</span>],
                    ['Type', selectedEdge.linkType.toLowerCase()],
                    ['Bandwidth', <span className="num">{formatSpeed(selectedEdge.bandwidthBps)}</span>],
                    ['Status', <span className="font-mono">{selectedEdge.status}</span>],
                  ]} />
                  <p className="text-[11.5px] text-muted-foreground">Link status is derived from both endpoints' reachability and interface operational state.</p>
                  {canManageDevices && <Button variant="outline" className="w-full text-crit" onClick={() => removeLink(selectedEdge)}><Trash2 />Remove documented link</Button>}
                </>
              )}
            </div>
          </aside>
        )}
      </Card>
    </>
  )
}
