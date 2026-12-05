# NetGuardian — UI Design System

Enterprise NMS look: dense but calm, data first, status colour used only for status.

## Tokens (Tailwind 4 `@theme` + CSS variables, light / dark)

| Token | Light | Dark | Use |
|---|---|---|---|
| `--background` | `#F8FAFC` | `#0B1120` | app canvas |
| `--card` | `#FFFFFF` | `#111827` | cards, tables, panels |
| `--sidebar` | `#111827` (navy) | `#0B1120` | navigation |
| `--foreground` | `#0F172A` | `#E2E8F0` | primary text |
| `--muted-foreground` | `#64748B` (slate) | `#94A3B8` | secondary text, axes |
| `--border` | `#E2E8F0` | `#1E293B` | dividers |
| `--primary` | `#3B82F6` (electric blue) | `#3B82F6` | actions, focus ring, selected nav, primary series |
| `--status-up` | `#10B981` | `#10B981` | UP, success, healthy |
| `--status-warning` | `#F59E0B` | `#F59E0B` | WARNING |
| `--status-critical` | `#EF4444` | `#EF4444` | DOWN, CRITICAL |
| `--status-unknown` | `#94A3B8` | `#64748B` | UNKNOWN |
| severity | INFO `#3B82F6` · WARNING `#F59E0B` · HIGH `#F97316` · CRITICAL `#EF4444` | | |

Status is never conveyed by colour alone: badges pair a dot/icon with the label.
Chart series use a blue-first categorical palette distinct from status colours; a status colour
appears in a chart only when the series *is* a status (e.g. device status distribution).

## Typography & spacing

- IBM Plex Sans (UI) and IBM Plex Mono (IPs, MACs, OIDs, counters, KPI values), self-hosted via `@fontsource` (no CDN) — `tabular-nums` for all metrics.
- Backdrop: a faint 24 px engineering grid on the canvas; status colours never used decoratively.
- Scale: 12 (meta) · 13 (table) · 14 (body) · 16 (section title) · 20 (page title) · 28 (KPI value).
- 4 px grid; card padding 16–20; page gutter 24; radius 8 (cards) / 6 (controls).

## Layout

- Collapsible navy sidebar (240 px ↔ 64 px icons-only, persisted), drawer on < 1024 px.
- Top bar: global search (⌘K, devices/IPs/incidents), monitoring status pill (collectors healthy /
  degraded, live SSE indicator), environment selector (All / Production / Lab), time range picker
  (15m, 1h, 6h, 24h, 7d, 30d, custom), notifications (firing alerts), theme toggle, user menu.
- Pages: title row (title, subtitle, primary action) → filters row → content grid.

## Components (shadcn/ui based, in `src/components/ui`)

Button, Input, Select, Dialog, AlertDialog (confirmations), Sheet (detail panels), DropdownMenu,
Tabs, Tooltip, Badge, Skeleton, Toast (sonner), Command (search), Table primitives.
Domain components: `StatusBadge`, `SeverityBadge`, `DataSourceBadge` ("Simulated"/"Lab"),
`KpiCard` (value, delta vs previous period, status, icon), `DataTable` (sorting, paging,
column filters, empty state), `TimeSeriesChart`, `ChartCard` (loading / empty / error states),
`EmptyState`, `ErrorBoundary`, `PageHeader`.

## Motion

150–200 ms ease-out for hover, panels and toasts; live values update without layout shift;
respect `prefers-reduced-motion`.
