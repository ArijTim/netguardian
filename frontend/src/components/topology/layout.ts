import dagre from '@dagrejs/dagre'
import type { Edge, Node } from '@xyflow/react'
import type { TopologyLink, TopologyNode } from '@/types/api'

export const NODE_W = 210
export const NODE_H = 74
const GROUP_PAD = 28
const GROUP_HEADER = 30
const GROUP_GAP = 70

export type Direction = 'TB' | 'LR'
export type Grouping = 'none' | 'site' | 'segment'

export interface DeviceNodeData extends Record<string, unknown> { device: TopologyNode; dimmed: boolean; selected: boolean }
export interface GroupNodeData extends Record<string, unknown> { label: string; count: number; down: number }

/** Lay out one set of devices with dagre; returns positions relative to the set's origin. */
function dagreLayout(nodes: TopologyNode[], links: TopologyLink[], dir: Direction) {
  const g = new dagre.graphlib.Graph()
  g.setGraph({ rankdir: dir, nodesep: dir === 'TB' ? 18 : 16, ranksep: dir === 'TB' ? 56 : 80, marginx: 0, marginy: 0 })
  g.setDefaultEdgeLabel(() => ({}))
  const ids = new Set(nodes.map((n) => n.deviceId))
  nodes.forEach((n) => g.setNode(n.deviceId, { width: NODE_W, height: NODE_H }))
  links.forEach((l) => { if (ids.has(l.sourceDeviceId) && ids.has(l.targetDeviceId)) g.setEdge(l.sourceDeviceId, l.targetDeviceId) })
  dagre.layout(g)
  const pos = new Map<string, { x: number; y: number }>()
  let maxX = 0
  let maxY = 0
  nodes.forEach((n) => {
    const p = g.node(n.deviceId)
    const x = p.x - NODE_W / 2
    const y = p.y - NODE_H / 2
    pos.set(n.deviceId, { x, y })
    maxX = Math.max(maxX, x + NODE_W)
    maxY = Math.max(maxY, y + NODE_H)
  })
  return { pos, width: maxX, height: maxY }
}

/**
 * Greedy shelf packing of group boxes: tries every row-width limit and keeps the arrangement
 * whose bounding box best fits a viewport of the given aspect ratio (largest zoom on fit).
 */
function packShelves(boxes: { w: number; h: number }[], aspect: number): { x: number; y: number }[] {
  const widths = [...new Set(boxes.map((_, i) => boxes.slice(0, i + 1).reduce((s, b) => s + b.w + GROUP_GAP, -GROUP_GAP)))]
  const maxW = Math.max(...boxes.map((b) => b.w))
  let best: { score: number; pos: { x: number; y: number }[] } | null = null
  for (const limit of widths.filter((w) => w >= maxW).concat(maxW)) {
    const pos: { x: number; y: number }[] = []
    let x = 0, y = 0, rowH = 0, bboxW = 0
    for (const b of boxes) {
      if (x > 0 && x + b.w > limit + 1) { x = 0; y += rowH + GROUP_GAP; rowH = 0 }
      pos.push({ x, y })
      x += b.w + GROUP_GAP
      rowH = Math.max(rowH, b.h)
      bboxW = Math.max(bboxW, x - GROUP_GAP)
    }
    const score = Math.max(bboxW / aspect, y + rowH) // smaller = bigger zoom
    if (!best || score < best.score) best = { score, pos }
  }
  return best?.pos ?? boxes.map(() => ({ x: 0, y: 0 }))
}

export function buildGraph(all: TopologyNode[], links: TopologyLink[], opts: { dir: Direction; grouping: Grouping; selectedId: string | null; problemsOnly: boolean; aspect?: number }) {
  const { dir, grouping, selectedId, problemsOnly } = opts
  const nodes: Node[] = []
  const deviceNode = (d: TopologyNode, position: { x: number; y: number }, parentId?: string): Node<DeviceNodeData> => ({
    id: d.deviceId, type: 'device', position, parentId, extent: parentId ? 'parent' : undefined,
    data: { device: d, selected: d.deviceId === selectedId, dimmed: problemsOnly && d.status === 'UP' },
    width: NODE_W, height: NODE_H,
  })

  if (grouping === 'none') {
    const { pos } = dagreLayout(all, links, dir)
    all.forEach((d) => nodes.push(deviceNode(d, pos.get(d.deviceId) ?? { x: 0, y: 0 })))
  } else {
    const key = (d: TopologyNode) => (grouping === 'site' ? d.siteName : d.segmentName) ?? 'Unassigned'
    const groups = new Map<string, TopologyNode[]>()
    all.forEach((d) => groups.set(key(d), [...(groups.get(key(d)) ?? []), d]))
    const laid = [...groups.entries()].sort((a, b) => b[1].length - a[1].length).map(([label, members]) => {
      const { pos, width, height } = dagreLayout(members, links, dir)
      return { label, members, pos, w: width + GROUP_PAD * 2, h: height + GROUP_PAD * 2 + GROUP_HEADER }
    })
    const placed = packShelves(laid.map((g) => ({ w: g.w, h: g.h })), opts.aspect ?? 1.9)
    laid.forEach((g, i) => {
      const gid = `group:${g.label}`
      nodes.push({
        id: gid, type: 'group', position: placed[i] ?? { x: 0, y: 0 },
        data: { label: g.label, count: g.members.length, down: g.members.filter((m) => m.status === 'DOWN').length } satisfies GroupNodeData,
        style: { width: g.w, height: g.h }, width: g.w, height: g.h, selectable: false, draggable: true,
      })
      g.members.forEach((d) => {
        const p = g.pos.get(d.deviceId) ?? { x: 0, y: 0 }
        nodes.push(deviceNode(d, { x: p.x + GROUP_PAD, y: p.y + GROUP_PAD + GROUP_HEADER }, gid))
      })
    })
  }

  const visible = new Set(all.map((n) => n.deviceId))
  const edges: Edge[] = links.filter((l) => visible.has(l.sourceDeviceId) && visible.has(l.targetDeviceId)).map((l) => {
    const color = l.status === 'DOWN' ? 'var(--status-critical)' : l.status === 'DEGRADED' ? 'var(--status-warning)' : l.status === 'UNKNOWN' ? 'var(--status-unknown)' : 'var(--input)'
    const bw = l.bandwidthBps ? (l.bandwidthBps >= 1e9 ? `${l.bandwidthBps / 1e9}G` : `${l.bandwidthBps / 1e6}M`) : ''
    const focus = selectedId && (l.sourceDeviceId === selectedId || l.targetDeviceId === selectedId)
    return {
      id: l.id, source: l.sourceDeviceId, target: l.targetDeviceId, type: 'smoothstep',
      animated: l.status === 'DOWN',
      label: bw ? `${bw}${l.linkType === 'VPN' ? ' VPN' : l.linkType === 'WIRELESS' ? ' Wi-Fi' : ''}` : undefined,
      labelStyle: { fontFamily: 'var(--font-mono)', fontSize: 10, fill: 'var(--muted-foreground)' },
      labelBgStyle: { fill: 'var(--card)' },
      labelBgPadding: [4, 2] as [number, number],
      style: { stroke: focus ? 'var(--primary)' : color, strokeWidth: focus ? 2.4 : l.bandwidthBps && l.bandwidthBps >= 1e10 ? 2.2 : 1.4, strokeDasharray: l.linkType === 'VPN' || l.linkType === 'VIRTUAL' ? '6 4' : undefined, opacity: problemsOnly && l.status === 'UP' ? 0.25 : 1 },
      data: { link: l },
    }
  })
  return { nodes, edges }
}
