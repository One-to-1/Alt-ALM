import { useCallback, useEffect, useRef, useState } from 'react'
import type { RefObject } from 'react'
import { readString, writeString } from './prefs.ts'

/**
 * A side pane beside the main pane: the menu (left) and the preview (right) (user, 2026-12-04).
 *
 * The main pane is the centre and owns the width. Unpinned, a side pane is a SLIVER - the menu's module icons, the
 * preview's section icons - which expands over the main pane on frosted glass. Pinned (a double-click on its toggle,
 * or Shift+Enter) it is docked at full width, the way the detail pane's own tab rail works (DetailRail).
 *
 * How it was opened decides how it closes, and that is the whole UX:
 * - **peek** - the pointer rested on the sliver. Transient: moving away closes it.
 * - **stick** - a deliberate act: a click on the toggle or inside the pane, keyboard focus, or the app asking
 *   (picking a record opens the preview). It stays until dismissed - Escape, the toggle, or a press elsewhere -
 *   and never because the pointer wandered off. (The first version closed the preview as soon as the pointer
 *   was not over it, right after a record was clicked: "literally un-usable".)
 *
 * A pinned pane that would squeeze the main pane below {@link MAIN_MIN} goes back to being a sliver: the choice is
 * kept (`pinned`), only the layout gives way (`docked`). That is the responsive story - no breakpoints.
 */
export interface SidePane {
  /** The person's choice, persisted. */
  pinned: boolean
  /** Pinned AND there is room: full width in the flow. */
  docked: boolean
  /** Full width on screen - docked, peeking or stuck open. */
  expanded: boolean
  /** Opened deliberately (stays until dismissed) rather than peeked. */
  stuck: boolean
  show: () => void
  hide: () => void
  toggle: () => void
  togglePin: () => void
  paneRef: RefObject<HTMLDivElement | null>
  toggleRef: RefObject<HTMLButtonElement | null>
  onPointerEnter: () => void
  onPointerLeave: () => void
  onFocus: () => void
}

/** The narrowest the main pane may get before a pinned side pane gives way to its sliver. */
export const MAIN_MIN = 520

/** How long the pointer rests on a sliver before it peeks - long enough that crossing it on the way past does not. */
const PEEK_MS = 140
/** Grace after the pointer leaves a peeking pane, so a wobble past its border does not snap it shut. */
const LEAVE_MS = 300

type Open = 'closed' | 'peek' | 'stick'

/** A field the person may be typing into - a pane holding one never closes under them. */
function isEditing(pane: HTMLElement | null): boolean {
  const el = document.activeElement
  if (!pane || !el || !pane.contains(el)) return false
  return el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement || el instanceof HTMLSelectElement
    || (el instanceof HTMLElement && el.isContentEditable)
}

/**
 * @param keepOpenOn a selector for presses outside the pane that must NOT dismiss it - for the preview, the main
 *   pane's record rows: clicking another record switches the preview, it does not close it.
 */
export function useSidePane(
  prefKey: string,
  fits: boolean,
  enabled = true,
  keepOpenOn?: string,
  defaultPinned = false,
): SidePane {
  const [pinned, setPinned] = useState(
    () => readString(prefKey, defaultPinned ? 'yes' : 'no', ['yes', 'no'] as const) === 'yes',
  )
  const [open, setOpen] = useState<Open>('closed')
  const paneRef = useRef<HTMLDivElement | null>(null)
  const toggleRef = useRef<HTMLButtonElement | null>(null)
  const peekTimer = useRef<number | undefined>(undefined)
  const leaveTimer = useRef<number | undefined>(undefined)

  const docked = pinned && fits
  const floating = enabled && !docked

  useEffect(() => writeString(prefKey, pinned ? 'yes' : 'no'), [prefKey, pinned])

  const clearTimers = () => {
    window.clearTimeout(peekTimer.current)
    window.clearTimeout(leaveTimer.current)
  }

  const show = useCallback(() => {
    clearTimers()
    setOpen('stick')
  }, [])
  const hide = useCallback(() => {
    clearTimers()
    setOpen('closed')
  }, [])
  const toggle = useCallback(() => {
    clearTimers()
    setOpen((o) => (o === 'stick' ? 'closed' : 'stick'))
  }, [])
  const togglePin = useCallback(() => {
    clearTimers()
    setPinned((p) => !p)
    setOpen('closed')
  }, [])

  // Dismissal: Escape, or a press anywhere else. A press INSIDE a peeking pane makes it stick - the person is using it.
  useEffect(() => {
    if (!floating || open === 'closed') return
    const onDown = (e: PointerEvent) => {
      const t = e.target as Node | null
      if (!t) return
      if (paneRef.current?.contains(t)) {
        setOpen('stick')
        return
      }
      if (toggleRef.current?.contains(t)) return // the toggle has its own say
      if (t instanceof Element && (t.closest('[data-pane-popup]') || (keepOpenOn && t.closest(keepOpenOn)))) return
      setOpen('closed')
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || e.defaultPrevented) return
      // An editor's own Escape (cancel an edit) comes first; that one is preventDefault-ed or handled inside.
      if (isEditing(paneRef.current)) return
      const hadFocus = paneRef.current?.contains(document.activeElement) ?? false
      setOpen('closed')
      if (hadFocus) toggleRef.current?.focus()
    }
    document.addEventListener('pointerdown', onDown)
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('pointerdown', onDown)
      document.removeEventListener('keydown', onKey)
    }
  }, [floating, open, keepOpenOn])

  useEffect(() => () => clearTimers(), [])

  const onPointerEnter = useCallback(() => {
    window.clearTimeout(leaveTimer.current)
    if (!floating || open !== 'closed') return
    window.clearTimeout(peekTimer.current)
    peekTimer.current = window.setTimeout(() => setOpen((o) => (o === 'closed' ? 'peek' : o)), PEEK_MS)
  }, [floating, open])

  const onPointerLeave = useCallback(() => {
    window.clearTimeout(peekTimer.current)
    // Only a peek closes on leave. A pane opened on purpose stays open wherever the pointer goes.
    if (!floating || open !== 'peek') return
    window.clearTimeout(leaveTimer.current)
    leaveTimer.current = window.setTimeout(() => {
      if (!isEditing(paneRef.current)) setOpen((o) => (o === 'peek' ? 'closed' : o))
    }, LEAVE_MS)
  }, [floating, open])

  // Tabbing into the sliver opens it: what has focus must be on screen.
  const onFocus = useCallback(() => {
    if (floating && open !== 'stick') {
      clearTimers()
      setOpen('stick')
    }
  }, [floating, open])

  return {
    pinned,
    docked,
    expanded: enabled && (docked || open !== 'closed'),
    stuck: open === 'stick',
    show,
    hide,
    toggle,
    togglePin,
    paneRef,
    toggleRef,
    onPointerEnter,
    onPointerLeave,
    onFocus,
  }
}
