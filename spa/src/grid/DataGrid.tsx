import { useEffect, useState } from 'react'
import { EmptyState } from '../shell/EmptyState'
import type { GridColumn, GridResponse, GridRow } from '../api/client.ts'
import { ApiError, fetchGrid } from '../api/client.ts'
import { SortAsc, SortDesc, SortNone } from '../shell/icons.tsx'
import { renderCell } from './renderers.tsx'
import { DEFAULT_SORT } from './viewState.ts'
import { BulkUpdate } from './BulkUpdate.tsx'
import { useRowKeys } from './rowKeys.ts'
import './DataGrid.css'
import { recordNoun } from '../shell/nouns.ts'
import { ColumnResizer, SizedColumns } from './ColumnResizer.tsx'
import { useColumnWidths } from './columnWidths.ts'
import type { ColumnSizing } from './columnWidths.ts'

const PAGE_SIZE = 50

interface DataGridProps {
  /** "<domain>/<project>" */
  project: string
  collection: string
  /** Field -> literal value, ANDed. Unknown fields are rejected by the server with a 400. */
  filters?: Record<string, string>
  /** Currently selected row id, for the detail pane. */
  selectedId?: string | null
  /** `via: 'keys'` when the arrow keys moved the selection - browsing, which the caller need not record as a step. */
  onSelectRow?: (id: string, via?: 'keys') => void
  /**
   * Column names to render, in metadata order. Omitted = render every column, which is only
   * sensible for narrow entities — a requirement carries 76.
   */
  visibleColumns?: string[]
  /** Rendered into the grid toolbar; the picker lives here so it can see the loaded columns. */
  renderToolbar?: (columns: GridColumn[]) => React.ReactNode
  /**
   * Fired from an effect once this project's columns are known — never during render, which would
   * mean updating the parent's state mid-render (React 19 warns, and the update may be dropped).
   */
  onColumnsLoaded?: (columns: GridColumn[]) => void
  /** Shown in the empty state, so a filtered-to-nothing grid can offer the way out. */
  onClearFilters?: () => void
  /**
   * Bumped by the host to force a re-read — after a delete, where the grid's rows include one that
   * may no longer exist.
   *
   * A counter rather than a boolean because the same request can be made twice running (delete a
   * row, then delete another), and a boolean would make the second a no-op exactly when the list
   * is least trustworthy.
   */
  reloadToken?: number
  /**
   * The sort, when the host owns it — so it can be saved with the view and restored (#156). Given
   * `onSortChange`, the grid is controlled; without it, the grid keeps its own sort as before.
   */
  sort?: string
  desc?: boolean
  onSortChange?: (sort: string, desc: boolean) => void
  /**
   * Offer row checkboxes and "Update selected" (#106). Only takes effect on a project the server
   * reports writable — the same flag that gates the record editor.
   */
  bulkEditable?: boolean
}

type LoadStatus = 'loading' | 'ready' | 'error'

export function DataGrid({
  project,
  collection,
  filters,
  selectedId,
  onSelectRow,
  visibleColumns,
  renderToolbar,
  onColumnsLoaded,
  onClearFilters,
  reloadToken = 0,
  sort: sortProp,
  desc: descProp,
  onSortChange,
  bulkEditable = false,
}: DataGridProps) {
  const [start, setStart] = useState(1)
  const [ownSort, setOwnSort] = useState(DEFAULT_SORT)
  const [ownDesc, setOwnDesc] = useState(false)
  const controlled = onSortChange !== undefined
  const sort = controlled ? (sortProp ?? DEFAULT_SORT) : ownSort
  const desc = controlled ? (descProp ?? false) : ownDesc
  const [data, setData] = useState<GridResponse | null>(null)
  const [status, setStatus] = useState<LoadStatus>('loading')
  const [error, setError] = useState<ApiError | null>(null)
  const [retryToken, setRetryToken] = useState(0)
  /** Rows ticked for a bulk update — on this page only; any new result set clears them. */
  const [checked, setChecked] = useState<Set<string>>(() => new Set())
  /** The rows a bulk update is working on, captured when it opened so a refresh cannot swap them. */
  const [bulkRows, setBulkRows] = useState<GridRow[] | null>(null)
  // Per project and module; the tree view keeps its own (its first column is the hierarchy).
  const sizing = useColumnWidths(`${project}.${collection}.grid`)
  const rowKeys = useRowKeys((index) => {
    const id = data?.rows[index]?.id
    if (id) onSelectRow?.(id, 'keys')
  })

  // Switching project or collection starts a fresh view: back to page 1, and — unless the host owns
  // the sort and has restored a saved one — the default sort.
  useEffect(() => {
    setStart(1)
    setOwnSort(DEFAULT_SORT)
    setOwnDesc(false)
    setData(null)
    setBulkRows(null)
  }, [project, collection])

  // A filter change is a new result set, so page 1 again — otherwise you land on page 4 of a
  // 2-row result and see an empty grid that looks like a failure.
  const filterKey = JSON.stringify(filters ?? {})
  useEffect(() => {
    setStart(1)
  }, [filterKey])

  // A selection means "these rows I am looking at"; a different page, filter, sort or re-read is
  // different rows, so ticks must not carry over onto records the user never saw ticked.
  useEffect(() => {
    setChecked(new Set())
  }, [project, collection, start, sort, desc, filterKey, reloadToken, retryToken])

  useEffect(() => {
    let cancelled = false
    setStatus('loading')
    setError(null)

    fetchGrid({ collection, project, pageSize: PAGE_SIZE, start, sort, desc, filters })
      .then((response) => {
        if (cancelled) return
        setData(response)
        setStatus('ready')
      })
      .catch((err: unknown) => {
        if (cancelled) return
        setError(
          err instanceof ApiError
            ? err
            : new ApiError({
                kind: 'unknown',
                message: 'Something went wrong loading this grid.',
                retryable: false,
                status: null,
              }),
        )
        setStatus('error')
      })

    return () => {
      cancelled = true
    }
    // `filters` is listed for correctness; callers must memoize it (App does) or every render
    // would refetch. filterKey is kept so a value change re-runs even if identity is stable.
  }, [project, collection, start, sort, desc, retryToken, reloadToken, filterKey, filters])

  const loadedColumns = data?.columns
  useEffect(() => {
    if (loadedColumns && loadedColumns.length > 0) onColumnsLoaded?.(loadedColumns)
  }, [loadedColumns, onColumnsLoaded])

  const handleSort = (columnName: string) => {
    setStart(1)
    const nextDesc = sort === columnName ? !desc : false
    if (controlled) {
      onSortChange(columnName, nextDesc)
    } else {
      setOwnSort(columnName)
      setOwnDesc(nextDesc)
    }
  }

  const handleRetry = () => setRetryToken((t) => t + 1)
  const handlePrevious = () => setStart((s) => Math.max(1, s - PAGE_SIZE))
  const handleNext = () => setStart((s) => s + PAGE_SIZE)

  if (status === 'loading' && !data) {
    return (
      <div className="data-grid">
        <div className="grid-skeleton" role="status" aria-label={`Loading ${recordNoun(collection, true)}`}>
          {Array.from({ length: 14 }, (_, i) => (
            <div key={i} className="grid-skeleton-row" />
          ))}
        </div>
      </div>
    )
  }

  if (status === 'error' && !data) {
    return (
      <div className="data-grid">
        <div className="grid-status grid-status-error" role="alert">
          <p className="grid-status-title">Could not load {collection}</p>
          <p>{error?.message}</p>
          {error?.retryable && (
            <button type="button" className="btn" onClick={handleRetry}>
              Try again
            </button>
          )}
        </div>
      </div>
    )
  }

  if (!data) {
    return null
  }

  const hasFilters = filters !== undefined && Object.keys(filters).length > 0

  if (data.rows.length === 0 && status === 'ready') {
    return (
      <div className="data-grid">
        {renderToolbar && <div className="grid-toolbar">{renderToolbar(data.columns)}</div>}
        <EmptyState
          role="status"
          title={
            hasFilters
              ? `No ${recordNoun(collection, true)} match this filter`
              : `No ${recordNoun(collection, true)} in this project`
          }
        >
          <p>
            {hasFilters
              ? 'Widen the filter or clear the folder scope to see more.'
              : 'Nothing has been created here yet.'}
          </p>
          {hasFilters && onClearFilters && (
            <button type="button" className="btn" onClick={onClearFilters}>
              Clear filters
            </button>
          )}
        </EmptyState>
      </div>
    )
  }

  const rangeEnd = start + data.page.rowsReturned - 1
  const bulk = bulkEditable && data.writable

  // Rendered in the CHOSEN order, so the grid matches ALM's own column sequence rather than
  // whatever order the metadata happens to list fields in.
  const byName = new Map(data.columns.map((c) => [c.name, c]))
  const shownColumns =
    visibleColumns && visibleColumns.length > 0
      ? visibleColumns.map((n) => byName.get(n)).filter((c): c is GridColumn => c !== undefined)
      : data.columns
  // The one row in the Tab order: the selected one when it is on this page, else the first.
  const tabStop = data.rows.some((r) => r.id === selectedId) ? selectedId : data.rows[0]?.id
  const sizedNames = [...(bulk ? [CHECK_COL] : []), ...shownColumns.map((c) => c.name)]

  return (
    <div className="data-grid">
      {renderToolbar && <div className="grid-toolbar">{renderToolbar(data.columns)}</div>}

      {status === 'loading' && (
        <div className="grid-refresh-banner" role="status" aria-live="polite">
          Refreshing…
        </div>
      )}

      {status === 'error' && (
        <div className="grid-inline-error" role="alert">
          <span>{error?.message}</span>
          {error?.retryable && (
            <button type="button" className="btn" onClick={handleRetry}>
              Try again
            </button>
          )}
        </div>
      )}

      {bulk && bulkRows === null && checked.size > 0 && (
        <div className="grid-bulk-bar" role="region" aria-label="Selection">
          <span>
            {checked.size} selected
          </span>
          <button
            type="button"
            className="btn"
            onClick={() => setBulkRows(data.rows.filter((r) => checked.has(r.id)))}
          >
            Update selected…
          </button>
          <button type="button" className="btn" onClick={() => setChecked(new Set())}>
            Clear selection
          </button>
        </div>
      )}

      {bulk && bulkRows !== null && (
        <BulkUpdate
          project={project}
          collection={collection}
          columns={data.columns}
          rows={bulkRows}
          onFinished={() => setRetryToken((t) => t + 1)}
          onClose={() => setBulkRows(null)}
        />
      )}

      <div className="data-grid-scroll">
        <table ref={sizing.tableRef} {...sizing.tableProps(sizedNames, STATUS_COL_WIDTH)}>
          <SizedColumns sizing={sizing} names={sizedNames} trailing />
          <caption className="sr-only">
            {collection} — page starting at row {start}
          </caption>
          <thead>
            <tr>
              {bulk && (
                <th scope="col" className="cell-check" data-col={CHECK_COL}>
                  <input
                    type="checkbox"
                    aria-label="Select every record on this page"
                    checked={data.rows.length > 0 && checked.size === data.rows.length}
                    ref={(el) => {
                      if (el) el.indeterminate = checked.size > 0 && checked.size < data.rows.length
                    }}
                    onChange={(e) =>
                      setChecked(e.target.checked ? new Set(data.rows.map((r) => r.id)) : new Set())
                    }
                  />
                </th>
              )}
              {shownColumns.map((column) => (
                <GridHeaderCell
                  key={column.name}
                  column={column}
                  sort={sort}
                  desc={desc}
                  onSort={handleSort}
                  sizing={sizing}
                />
              ))}
              <th scope="col">
                <span className="sr-only">Row status</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {data.rows.map((row, index) => (
              <tr
                key={row.id}
                data-nav-index={onSelectRow ? index : undefined}
                className={
                  [row.error ? 'row-degraded' : '', selectedId === row.id ? 'row-selected' : '']
                    .filter(Boolean)
                    .join(' ') || undefined
                }
                aria-selected={onSelectRow ? selectedId === row.id : undefined}
                // A roving tab stop: Tab enters the table once, the arrows move inside it (rowKeys.ts).
                tabIndex={onSelectRow ? (row.id === tabStop ? 0 : -1) : undefined}
                onClick={onSelectRow ? () => onSelectRow(row.id) : undefined}
                onKeyDown={
                  onSelectRow
                    ? (e) => {
                        if (rowKeys(e)) return
                        if (e.key === 'Enter' || e.key === ' ') {
                          e.preventDefault()
                          onSelectRow(row.id)
                        }
                      }
                    : undefined
                }
              >
                {bulk && (
                  // The click must not also select the row for the detail pane: ticking ten rows
                  // would otherwise open ten records in turn.
                  <td className="cell-check" onClick={(e) => e.stopPropagation()}>
                    <input
                      type="checkbox"
                      aria-label={`Select ${row.values.name?.[0] ?? `record ${row.id}`}`}
                      checked={checked.has(row.id)}
                      onKeyDown={(e) => e.stopPropagation()}
                      onChange={(e) =>
                        setChecked((prev) => {
                          const next = new Set(prev)
                          if (e.target.checked) next.add(row.id)
                          else next.delete(row.id)
                          return next
                        })
                      }
                    />
                  </td>
                )}
                {shownColumns.map((column) => (
                  <td key={column.name} title={(row.values[column.name] ?? []).join(', ')}>
                    {renderCell(column, row.values[column.name] ?? [])}
                  </td>
                ))}
                <td className="cell-row-status">
                  {row.error ? (
                    <span className="badge badge-error" title={row.error}>
                      Error
                    </span>
                  ) : (
                    <span className="sr-only">OK</span>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <div className="grid-footer">
        <span>
          Rows {start}–{rangeEnd}
          {data.page.mayHaveMore && <span className="badge badge-more">more may exist</span>}
        </span>
        <div className="grid-pager">
          <button type="button" className="btn" onClick={handlePrevious} disabled={start <= 1}>
            Previous
          </button>
          <button
            type="button"
            className="btn"
            onClick={handleNext}
            disabled={!data.page.mayHaveMore}
          >
            Next
          </button>
        </div>
      </div>
    </div>
  )
}

interface GridHeaderCellProps {
  column: GridColumn
  sort: string
  desc: boolean
  onSort: (name: string) => void
  sizing: ColumnSizing
}

/** The bulk-selection column's key among the sized columns - not a field name (fields never start with "__"). */
const CHECK_COL = '__check'
/** Room for the row-status column (its "Error" badge) once the widths are sized. */
const STATUS_COL_WIDTH = 56

function GridHeaderCell({ column, sort, desc, onSort, sizing }: GridHeaderCellProps) {
  const isSorted = sort === column.name
  const ariaSort: 'ascending' | 'descending' | 'none' = isSorted
    ? desc
      ? 'descending'
      : 'ascending'
    : 'none'

  return (
    <th scope="col" aria-sort={ariaSort} data-col={column.name}>
      <button type="button" className="sort-button" onClick={() => onSort(column.name)}>
        {column.label}
        {isSorted ? (
          <span className="sort-indicator">{desc ? <SortDesc /> : <SortAsc />}</span>
        ) : (
          <span className="sort-indicator sort-indicator-idle">
            <SortNone />
          </span>
        )}
      </button>
      <ColumnResizer sizing={sizing} name={column.name} label={column.label || column.name} />
    </th>
  )
}
