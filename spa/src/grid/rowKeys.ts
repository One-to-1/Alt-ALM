import { useCallback, useEffect, useRef } from 'react'
import type { KeyboardEvent } from 'react'

/**
 * Arrow-key movement through a table's record rows, for the grid and the tree (critique 2026-12-04: no keyboard model;
 * the desktop client's users browse with the arrows).
 *
 * Focus moves at once; the SELECTION follows a beat later, so holding ArrowDown through forty rows opens one record at
 * the end, not forty in turn (each selection is a detail fetch against ALM).
 *
 * Rows take part by carrying `data-nav-index` (their index in the caller's own row list); the hook hands that index
 * back. Rows are a roving tab stop: one row is in the Tab order (the selected one, else the first), the rest are reached
 * with the arrows - Tab through a 100-row page was 100 presses.
 */
const SELECT_DELAY_MS = 120
const PAGE = 10

/** @returns a keydown handler for a row; it returns true when it consumed the key. */
export function useRowKeys(pick: (index: number) => void): (e: KeyboardEvent<HTMLTableRowElement>) => boolean {
  const timer = useRef<number | undefined>(undefined)
  const pickRef = useRef(pick)
  useEffect(() => {
    pickRef.current = pick
  })
  useEffect(() => () => window.clearTimeout(timer.current), [])

  return useCallback((e: KeyboardEvent<HTMLTableRowElement>) => {
    if (e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return false
    const body = e.currentTarget.parentElement
    if (!body) return false
    const rows = Array.from(body.children).filter(
      (el): el is HTMLTableRowElement => el instanceof HTMLTableRowElement && el.dataset.navIndex !== undefined,
    )
    const i = rows.indexOf(e.currentTarget)
    if (i < 0) return false
    let j: number
    switch (e.key) {
      case 'ArrowDown':
        j = i + 1
        break
      case 'ArrowUp':
        j = i - 1
        break
      case 'PageDown':
        j = i + PAGE
        break
      case 'PageUp':
        j = i - PAGE
        break
      case 'Home':
        j = 0
        break
      case 'End':
        j = rows.length - 1
        break
      default:
        return false
    }
    e.preventDefault()
    j = Math.max(0, Math.min(rows.length - 1, j))
    if (j === i) return true
    const target = rows[j]
    target.focus()
    window.clearTimeout(timer.current)
    const index = Number(target.dataset.navIndex)
    timer.current = window.setTimeout(() => pickRef.current(index), SELECT_DELAY_MS)
    return true
  }, [])
}
