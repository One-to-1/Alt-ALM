import { useCallback, useEffect, useRef, useState } from 'react'
import type { RefObject } from 'react'
import { readString, writeString } from './prefs.ts'

/**
 * A side pane that slides over the main pane, or docks beside it when pinned (user, 2026-12-04).
 *
 * The main pane is the centre of the app and owns the width. The menu (left) and the preview (right) are
 * frosted overlays: resting the pointer at that edge of the window slides one in, leaving it slides it
 * back out, and pinning it - a double-click on its toggle, or Shift+Enter - docks it so it takes its
 * own column again.
 *
 * A pinned pane that would squeeze the main pane below {@link MAIN_MIN} is shown as an overlay anyway:
 * the person's choice is kept (`pinned`), only the layout gives way (`docked`). That is the whole
 * responsive story - at 200% zoom the grid keeps its width instead of collapsing to a sliver.
 */
export interface SidePane {
  /** The person's choice, persisted. */
  pinned: boolean
  /** Pinned AND there is room: the pane takes its own column. */
  docked: boolean
  /** On screen, docked or slid in. */
  shown: boolean
  show: () => void
  hide: () => void
  toggle: () => void
  togglePin: () => void
  paneRef: RefObject<HTMLDivElement | null>
  toggleRef: RefObject<HTMLButtonElement | null>
  onPointerEnter: () => void
  onPointerLeave: () => void
}

/** The narrowest the main pane may get before a pinned side pane gives way and floats instead. */
export const MAIN_MIN = 520

/** How close to the window edge counts as "at the edge", in CSS px. */
const EDGE = 4
/** How long the pointer rests at the edge before the pane comes in - long enough that passing by does not. */
const DWELL_MS = { left: 140, right: 260 }
/** Grace after the pointer leaves a slid-in pane, so a wobble past its border does not snap it shut. */
const LEAVE_MS = 350

/** A field the person may be typing into - a pane holding one never slides away under them. */
function isEditing(pane: HTMLElement | null): boolean {
  const el = document.activeElement
  if (!pane || !el || !pane.contains(el)) return false
  return el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement || el instanceof HTMLSelectElement
    || (el instanceof HTMLElement && el.isContentEditable)
}

export function useSidePane(prefKey: string, side: 'left' | 'right', fits: boolean, enabled = true): SidePane {
  const [pinned, setPinned] = useState(() => readString(prefKey, 'no', ['yes', 'no'] as const) === 'yes')
  const [open, setOpen] = useState(false)
  const paneRef = useRef<HTMLDivElement | null>(null)
  const toggleRef = useRef<HTMLButtonElement | null>(null)
  const leaveTimer = useRef<number | undefined>(undefined)
  const dwellTimer = useRef<number | undefined>(undefined)

  const docked = pinned && fits
  const floating = enabled && !docked

  useEffect(() => writeString(prefKey, pinned ? 'yes' : 'no'), [prefKey, pinned])

  const clearTimers = () => {
    window.clearTimeout(leaveTimer.current)
    window.clearTimeout(dwellTimer.current)
    dwellTimer.current = undefined
  }

  const show = useCallback(() => {
    clearTimers()
    setOpen(true)
  }, [])
  const hide = useCallback(() => {
    clearTimers()
    setOpen(false)
  }, [])
  const toggle = useCallback(() => {
    clearTimers()
    setOpen((o) => !o)
  }, [])
  const togglePin = useCallback(() => {
    clearTimers()
    setPinned((p) => !p)
    // Unpinning slides it away; pinning docks it, where `open` no longer matters.
    setOpen(false)
  }, [])

  // Rest the pointer at the window edge to slide the pane in. A document listener rather than a hot strip
  // over the main pane: the grid's scrollbar lives at the right edge, and a strip there would eat its clicks.
  useEffect(() => {
    if (!floating || open) return
    const onMove = (e: PointerEvent) => {
      const atEdge = e.buttons === 0 && (side === 'left' ? e.clientX <= EDGE : e.clientX >= window.innerWidth - EDGE)
      const body = paneRef.current?.parentElement?.getBoundingClientRect()
      const inBody = !body || (e.clientY >= body.top && e.clientY <= body.bottom)
      if (atEdge && inBody) {
        if (dwellTimer.current === undefined) {
          dwellTimer.current = window.setTimeout(() => {
            dwellTimer.current = undefined
            setOpen(true)
          }, DWELL_MS[side])
        }
      } else if (dwellTimer.current !== undefined) {
        window.clearTimeout(dwellTimer.current)
        dwellTimer.current = undefined
      }
    }
    document.addEventListener('pointermove', onMove)
    return () => {
      document.removeEventListener('pointermove', onMove)
      window.clearTimeout(dwellTimer.current)
      dwellTimer.current = undefined
    }
  }, [floating, open, side])

  // A slid-in pane goes away on Escape or a press anywhere else - except its own toggle, which has its own say.
  useEffect(() => {
    if (!floating || !open) return
    const onDown = (e: PointerEvent) => {
      const t = e.target as Node | null
      if (!t || paneRef.current?.contains(t) || toggleRef.current?.contains(t)) return
      // A popup the pane opened (a menu rendered at the document root) is still the pane's.
      if (t instanceof Element && t.closest('[data-pane-popup]')) return
      setOpen(false)
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || e.defaultPrevented) return
      const hadFocus = paneRef.current?.contains(document.activeElement) ?? false
      setOpen(false)
      if (hadFocus) toggleRef.current?.focus()
    }
    document.addEventListener('pointerdown', onDown)
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('pointerdown', onDown)
      document.removeEventListener('keydown', onKey)
    }
  }, [floating, open])

  useEffect(() => () => clearTimers(), [])

  const onPointerEnter = useCallback(() => window.clearTimeout(leaveTimer.current), [])
  const onPointerLeave = useCallback(() => {
    if (!floating || !open) return
    window.clearTimeout(leaveTimer.current)
    leaveTimer.current = window.setTimeout(() => {
      if (!isEditing(paneRef.current)) setOpen(false)
    }, LEAVE_MS)
  }, [floating, open])

  return {
    pinned,
    docked,
    shown: enabled && (docked || open),
    show,
    hide,
    toggle,
    togglePin,
    paneRef,
    toggleRef,
    onPointerEnter,
    onPointerLeave,
  }
}
