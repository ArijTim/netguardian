import { ArrowDown, ArrowUp, ArrowUpDown, ChevronLeft, ChevronRight } from 'lucide-react'
import type { ReactNode } from 'react'
import { Button } from '@/components/ui/button'
import { NativeSelect } from '@/components/ui/input'
import { cn } from '@/lib/utils'
import { EmptyState, ErrorState, TableSkeleton } from './states'

export interface Column<T> {
  key: string
  header: ReactNode
  cell: (row: T) => ReactNode
  /** Field name sent as `sort=field,dir`. Omit for non-sortable columns. */
  sortKey?: string
  className?: string
  headerClassName?: string
  /** Hide below a breakpoint to keep tables readable on small screens. */
  hideBelow?: 'sm' | 'md' | 'lg' | 'xl'
}

interface Props<T> {
  columns: Column<T>[]
  rows: T[] | undefined
  rowKey: (row: T) => string
  loading?: boolean
  error?: unknown
  onRetry?: () => void
  empty?: ReactNode
  onRowClick?: (row: T) => void
  rowClassName?: (row: T) => string | undefined
  sort?: string
  onSortChange?: (sort: string) => void
  page?: number
  size?: number
  total?: number
  onPageChange?: (page: number) => void
  onSizeChange?: (size: number) => void
  dense?: boolean
  className?: string
}

const HIDE = { sm: 'max-sm:hidden', md: 'max-md:hidden', lg: 'max-lg:hidden', xl: 'max-xl:hidden' }

export function DataTable<T>({ columns, rows, rowKey, loading, error, onRetry, empty, onRowClick, rowClassName, sort, onSortChange, page = 0, size = 20, total, onPageChange, onSizeChange, dense, className }: Props<T>) {
  const [sortField, sortDir] = (sort ?? '').split(',')
  const toggleSort = (key: string) => onSortChange?.(sortField === key && sortDir === 'asc' ? `${key},desc` : `${key},asc`)
  const pageCount = total !== undefined ? Math.max(1, Math.ceil(total / size)) : 1

  return (
    <div className={cn('overflow-hidden', className)}>
      <div className="overflow-x-auto scrollbar-thin">
        <table className="w-full border-collapse text-[13px]">
          <thead>
            <tr className="border-b border-border bg-muted/40">
              {columns.map((c) => {
                const active = sortField === c.sortKey
                const SortIcon = !active ? ArrowUpDown : sortDir === 'desc' ? ArrowDown : ArrowUp
                return (
                  <th key={c.key} scope="col" aria-sort={active ? (sortDir === 'desc' ? 'descending' : 'ascending') : undefined}
                    className={cn('h-9 whitespace-nowrap px-3 text-left text-[11px] font-semibold uppercase tracking-[0.06em] text-muted-foreground first:pl-4 last:pr-4', c.hideBelow && HIDE[c.hideBelow], c.headerClassName)}>
                    {c.sortKey && onSortChange ? (
                      <button type="button" onClick={() => toggleSort(c.sortKey as string)} className={cn('inline-flex cursor-pointer items-center gap-1 uppercase hover:text-foreground', active && 'text-foreground')}>
                        {c.header}<SortIcon className={cn('size-3', !active && 'opacity-40')} />
                      </button>
                    ) : c.header}
                  </th>
                )
              })}
            </tr>
          </thead>
          {!loading && !error && rows && rows.length > 0 && (
            <tbody className="divide-y divide-border">
              {rows.map((row, i) => (
                <tr key={rowKey(row)} onClick={onRowClick ? () => onRowClick(row) : undefined}
                  style={{ animationDelay: `${Math.min(i, 12) * 18}ms` }}
                  className={cn('animate-fade-up transition-colors', onRowClick && 'cursor-pointer hover:bg-muted/50', rowClassName?.(row))}>
                  {columns.map((c) => (
                    <td key={c.key} className={cn('px-3 align-middle first:pl-4 last:pr-4', dense ? 'py-1.5' : 'py-2.5', c.hideBelow && HIDE[c.hideBelow], c.className)}>{c.cell(row)}</td>
                  ))}
                </tr>
              ))}
            </tbody>
          )}
        </table>
      </div>
      {loading && <TableSkeleton cols={Math.min(columns.length, 7)} />}
      {!loading && !!error && <ErrorState error={error} onRetry={onRetry} />}
      {!loading && !error && rows && rows.length === 0 && (empty ?? <EmptyState title="No results" description="Try adjusting the filters." />)}

      {total !== undefined && onPageChange && !error && (
        <div className="flex flex-wrap items-center justify-between gap-2 border-t border-border px-4 py-2.5 text-xs text-muted-foreground">
          <span className="num">
            {total === 0 ? '0 results' : `${page * size + 1}–${Math.min(total, (page + 1) * size)} of ${total}`}
          </span>
          <div className="flex items-center gap-2">
            {onSizeChange && (
              <NativeSelect aria-label="Rows per page" value={size} onChange={(e) => onSizeChange(Number(e.target.value))} className="h-8 w-[84px] text-xs">
                {[10, 20, 50, 100].map((n) => <option key={n} value={n}>{n} / page</option>)}
              </NativeSelect>
            )}
            <Button variant="outline" size="icon-sm" aria-label="Previous page" disabled={page <= 0} onClick={() => onPageChange(page - 1)}><ChevronLeft /></Button>
            <span className="num min-w-14 text-center">{page + 1} / {pageCount}</span>
            <Button variant="outline" size="icon-sm" aria-label="Next page" disabled={page + 1 >= pageCount} onClick={() => onPageChange(page + 1)}><ChevronRight /></Button>
          </div>
        </div>
      )}
    </div>
  )
}

/** Client-side sorting + paging for small lists already in memory. */
export function sortRows<T>(rows: T[], sort: string | undefined, get: (row: T, key: string) => unknown): T[] {
  if (!sort) return rows
  const [key, dir] = sort.split(',') as [string, string?]
  return [...rows].sort((a, b) => {
    const va = get(a, key)
    const vb = get(b, key)
    const c = va === vb ? 0 : va === undefined || va === null ? 1 : vb === undefined || vb === null ? -1 : (va as number) < (vb as number) ? -1 : 1
    return dir === 'desc' ? -c : c
  })
}
