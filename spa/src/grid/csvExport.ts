import type { GridColumn, GridRow } from '../api/client.ts'
import { memoToPlainText } from '../detail/richText.ts'

/**
 * CSV for a grid (user, 2026-12-04 - ALM's "Export tests", for every module). Headers are the column LABELS the grid
 * shows; memo fields are flattened to their text (never the HTML); a multi-value field joins its values with "; ".
 * Values are ALM's stored values - a reference field is the id it holds.
 */
export function toCsv(columns: GridColumn[], rows: GridRow[]): string {
  const line = (cells: string[]) => cells.map(cell).join(',')
  const out = [line(columns.map((c) => c.label || c.name))]
  for (const r of rows) {
    out.push(
      line(
        columns.map((c) => {
          const values = r.values[c.name] ?? []
          return (c.type === 'MEMO' ? values.map((v) => memoToPlainText(v)) : values).join('; ')
        }),
      ),
    )
  }
  // CRLF, per RFC 4180 - and what Excel writes itself.
  return out.join('\r\n') + '\r\n'
}

/**
 * One CSV cell: quoted when it holds a separator, quote or line break. A leading = + - @ (or tab/CR) is prefixed with
 * an apostrophe, so a spreadsheet opening the file reads it as text, not a formula - a record's name is someone
 * else's typing (CSV injection).
 */
function cell(value: string): string {
  let v = value ?? ''
  if (/^[=+\-@\t\r]/.test(v)) v = `'${v}`
  return /[",\r\n]/.test(v) ? `"${v.replace(/"/g, '""')}"` : v
}

/** The file name: module and timestamp, no project name (a file travels further than the screen it came from). */
export function csvFileName(collection: string, now: Date = new Date()): string {
  return `alt-alm-${collection}-${now.toISOString().slice(0, 19).replace(/[:T]/g, '-')}.csv`
}
