import { useCallback, useRef, useState } from 'react'
import type { CSSProperties, RefObject } from 'react'
import { clearKey, readNumberMap, writeNumberMap } from '../shell/prefs.ts'

/**
 * Resizable columns for the grid and the tree (user, 2026-12-08: "can't re-size column width").
 *
 * Until the first drag a table keeps its automatic layout - columns fit their content, as before. The first drag
 * measures every column as it is drawn and freezes those widths, so nothing else jumps when one column moves; from then
 * on the table is fixed-layout, sized from the saved widths. Double-clicking a handle drops them all and returns to fit.
 * Widths are a person's preference, per project, module and view - in this browser, never in ALM or the address.
 */

export const MIN_WIDTH = 48
export const MAX_WIDTH = 1200
/** A column added after the widths were frozen. */
const DEFAULT_WIDTH = 160
/** One arrow-key press on a handle. */
export const STEP = 16

function clamp(width: number): number {
  return Math.min(MAX_WIDTH, Math.max(MIN_WIDTH, Math.round(width)))
}

export interface ColumnSizing {
  tableRef: RefObject<HTMLTableElement | null>
  /** True once widths are saved: the table is then fixed-layout (see `tableProps`). */
  sized: boolean
  widthOf: (name: string) => number
  /**
   * The table's class and width; `names` are the sized columns in order, and `reserve` is room kept for a trailing
   * column with no width of its own (it takes the slack, but gets nothing when the sized columns overflow the pane).
   */
  tableProps: (names: string[], reserve?: number) => { className?: string; style?: CSSProperties }
  /** The widths in force, measuring and freezing the drawn ones first if there are none yet. */
  freeze: () => Record<string, number>
  setWidth: (name: string, width: number, persist: boolean) => void
  reset: () => void
}

/** `key` names the saved widths; a change of key (another module or project) reads that one's. */
export function useColumnWidths(key: string): ColumnSizing {
  const storageKey = `colwidths.${key}`
  const tableRef = useRef<HTMLTableElement | null>(null)
  const [widths, setWidths] = useState<Record<string, number> | null>(() => readNumberMap(storageKey))
  const [widthsFor, setWidthsFor] = useState(storageKey)
  if (widthsFor !== storageKey) {
    setWidthsFor(storageKey)
    setWidths(readNumberMap(storageKey))
  }
  const latest = useRef(widths)
  latest.current = widths

  const freeze = useCallback(() => {
    if (latest.current) return latest.current
    const measured: Record<string, number> = {}
    tableRef.current?.querySelectorAll<HTMLTableCellElement>('thead th[data-col]').forEach((th) => {
      // As drawn, not clamped: a checkbox column is narrower than any column a person would drag to.
      measured[th.dataset.col as string] = Math.max(1, Math.round(th.getBoundingClientRect().width))
    })
    latest.current = measured
    setWidths(measured)
    return measured
  }, [])

  const setWidth = useCallback(
    (name: string, width: number, persist: boolean) => {
      const next = { ...(latest.current ?? {}), [name]: clamp(width) }
      latest.current = next
      setWidths(next)
      if (persist) writeNumberMap(storageKey, next)
    },
    [storageKey],
  )

  const reset = useCallback(() => {
    latest.current = null
    setWidths(null)
    clearKey(storageKey)
  }, [storageKey])

  const widthOf = useCallback((name: string) => widths?.[name] ?? DEFAULT_WIDTH, [widths])

  const tableProps = useCallback(
    (names: string[], reserve = 0) => {
      if (!widths) return {}
      const total = names.reduce((sum, name) => sum + (widths[name] ?? DEFAULT_WIDTH), reserve)
      return { className: 'is-sized', style: { width: total } }
    },
    [widths],
  )

  return { tableRef, sized: widths !== null, widthOf, tableProps, freeze, setWidth, reset }
}
