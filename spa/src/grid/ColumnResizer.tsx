import { useRef, useState } from 'react'
import type { KeyboardEvent, PointerEvent } from 'react'
import { MAX_WIDTH, MIN_WIDTH, STEP } from './columnWidths.ts'
import type { ColumnSizing } from './columnWidths.ts'
import './columnWidths.css'

/** The `<colgroup>` of a sized table; a trailing column without a width takes up any slack. */
export function SizedColumns({ sizing, names, trailing = false }: { sizing: ColumnSizing; names: string[]; trailing?: boolean }) {
  if (!sizing.sized) return null
  return (
    <colgroup>
      {names.map((name) => (
        <col key={name} style={{ width: sizing.widthOf(name) }} />
      ))}
      {trailing && <col />}
    </colgroup>
  )
}

/**
 * The handle on a header cell's right edge - a focusable splitter: drag, or ←/→ (Shift for bigger steps); double-click
 * fits every column to its content again.
 */
export function ColumnResizer({ sizing, name, label }: { sizing: ColumnSizing; name: string; label: string }) {
  const drag = useRef<{ x: number; width: number } | null>(null)
  const [dragging, setDragging] = useState(false)
  const width = sizing.sized ? sizing.widthOf(name) : undefined

  const onPointerDown = (e: PointerEvent<HTMLSpanElement>) => {
    if (e.button !== 0) return
    e.preventDefault()
    e.stopPropagation()
    const base = sizing.freeze()
    drag.current = { x: e.clientX, width: base[name] ?? sizing.widthOf(name) }
    try {
      // Keeps the drag when the pointer runs ahead of the handle. Refused for a pointer that is not down (synthetic).
      e.currentTarget.setPointerCapture?.(e.pointerId)
    } catch {
      // The drag still works while the pointer stays over the handle.
    }
    setDragging(true)
  }
  const onPointerMove = (e: PointerEvent<HTMLSpanElement>) => {
    if (!drag.current) return
    sizing.setWidth(name, drag.current.width + e.clientX - drag.current.x, false)
  }
  const onPointerUp = (e: PointerEvent<HTMLSpanElement>) => {
    if (!drag.current) return
    sizing.setWidth(name, drag.current.width + e.clientX - drag.current.x, true)
    drag.current = null
    setDragging(false)
  }
  const onKeyDown = (e: KeyboardEvent<HTMLSpanElement>) => {
    if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return
    e.preventDefault()
    e.stopPropagation()
    const base = sizing.freeze()
    const step = (e.shiftKey ? 4 : 1) * STEP * (e.key === 'ArrowLeft' ? -1 : 1)
    sizing.setWidth(name, (base[name] ?? sizing.widthOf(name)) + step, true)
  }

  return (
    <span
      className={`col-resizer${dragging ? ' is-dragging' : ''}`}
      role="separator"
      aria-orientation="vertical"
      aria-label={`Resize ${label}`}
      aria-valuemin={MIN_WIDTH}
      aria-valuemax={MAX_WIDTH}
      aria-valuenow={width}
      tabIndex={0}
      title="Drag to resize. Double-click to fit every column to its content."
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={onPointerUp}
      onPointerCancel={onPointerUp}
      onKeyDown={onKeyDown}
      onClick={(e) => e.stopPropagation()}
      onDoubleClick={(e) => {
        e.stopPropagation()
        sizing.reset()
      }}
    />
  )
}
