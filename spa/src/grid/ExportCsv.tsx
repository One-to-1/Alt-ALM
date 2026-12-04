import { useState } from 'react'
import type { GridColumn, GridRow } from '../api/client.ts'
import { ApiError, fetchGrid } from '../api/client.ts'
import { csvFileName, toCsv } from './csvExport.ts'

/** Rows one export reads, 500 a request. More is refused with a message, never silently cut short. */
export const MAX_EXPORT_ROWS = 10_000
const PAGE = 500

/**
 * Export CSV: every row the grid's current filters match (not just the page on screen), in the grid's sort, with the
 * columns the grid shows, in their order.
 */
export function ExportCsv({
  project,
  collection,
  columns,
  filters,
  sort,
  desc,
}: {
  project: string
  collection: string
  columns: GridColumn[]
  filters: Record<string, string>
  sort?: string
  desc?: boolean
}) {
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  const run = async () => {
    setError(null)
    setBusy('Reading…')
    try {
      const rows: GridRow[] = []
      for (let start = 1; ; start += PAGE) {
        const g = await fetchGrid({ collection, project, pageSize: PAGE, start, sort, desc, filters })
        rows.push(...g.rows)
        setBusy(`Reading… ${rows.length.toLocaleString()}`)
        if (!g.page.mayHaveMore || g.rows.length === 0) break
        if (rows.length >= MAX_EXPORT_ROWS) {
          throw new Error(
            `More than ${MAX_EXPORT_ROWS.toLocaleString()} rows match. Narrow the filter or pick a folder, then export again.`,
          )
        }
      }
      // BOM: Excel otherwise reads UTF-8 as the local code page and mangles every non-ASCII character.
      const blob = new Blob(['﻿', toCsv(columns, rows)], { type: 'text/csv;charset=utf-8' })
      const url = URL.createObjectURL(blob)
      const a = document.createElement('a')
      a.href = url
      a.download = csvFileName(collection)
      a.click()
      URL.revokeObjectURL(url)
    } catch (err) {
      setError(err instanceof ApiError ? err.message : err instanceof Error ? err.message : 'The export failed.')
    } finally {
      setBusy(null)
    }
  }

  return (
    <>
      <button
        type="button"
        className="btn btn-quiet"
        onClick={() => void run()}
        disabled={busy !== null || columns.length === 0}
        title="Download every row these filters match, with the columns shown, as CSV"
      >
        {busy ?? 'Export CSV'}
      </button>
      {error && (
        <span className="grid-export-error" role="alert">
          {error}
        </span>
      )}
    </>
  )
}
