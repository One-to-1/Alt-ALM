import { Fragment, useEffect, useId, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import './MenuButton.css'

export interface MenuItem {
  label: string
  onSelect: () => void
  /** Destructive: drawn in the danger colour, after a rule, last. */
  danger?: boolean
  disabled?: boolean
  title?: string
}

/**
 * A button that opens a short menu of actions (critique 2026-12-04: Delete sat beside Edit in the same style, and
 * the record header had grown to five equal buttons). The WAI-ARIA menu-button pattern: Enter/Space/↓ opens on the
 * first item, ↑ on the last, arrows move, Esc closes back onto the button, a press outside closes.
 */
export function MenuButton({
  label,
  icon,
  items,
  className = 'detail-edit',
}: {
  /** The accessible name and tooltip; the button itself shows `icon` when given. */
  label: string
  icon?: ReactNode
  items: MenuItem[]
  className?: string
}) {
  const [open, setOpen] = useState(false)
  const buttonRef = useRef<HTMLButtonElement | null>(null)
  const menuRef = useRef<HTMLDivElement | null>(null)
  const pendingFocus = useRef<'first' | 'last'>('first')
  const menuId = useId()
  // Safe actions first, the destructive ones after a rule - however the caller listed them.
  const ordered = [...items.filter((i) => !i.danger), ...items.filter((i) => i.danger)]

  useEffect(() => {
    if (!open) return
    const list = menuEntries(menuRef.current)
    ;(pendingFocus.current === 'last' ? list[list.length - 1] : list[0])?.focus()
    const onDown = (e: PointerEvent) => {
      const t = e.target as Node
      if (!menuRef.current?.contains(t) && !buttonRef.current?.contains(t)) setOpen(false)
    }
    document.addEventListener('pointerdown', onDown)
    return () => document.removeEventListener('pointerdown', onDown)
  }, [open])

  const openAt = (where: 'first' | 'last') => {
    pendingFocus.current = where
    setOpen(true)
  }

  const close = () => {
    setOpen(false)
    buttonRef.current?.focus()
  }

  if (ordered.length === 0) return null

  return (
    <span className="menubtn">
      <button
        ref={buttonRef}
        type="button"
        className={className}
        aria-haspopup="menu"
        aria-expanded={open}
        aria-controls={open ? menuId : undefined}
        aria-label={label}
        title={label}
        onClick={() => (open ? setOpen(false) : openAt('first'))}
        onKeyDown={(e) => {
          if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
            e.preventDefault()
            openAt(e.key === 'ArrowUp' ? 'last' : 'first')
          }
        }}
      >
        {icon ?? label}
      </button>
      {open && (
        <div
          ref={menuRef}
          id={menuId}
          className="menubtn-menu"
          role="menu"
          aria-label={label}
          data-pane-popup
          onKeyDown={(e) => {
            const list = menuEntries(menuRef.current)
            const i = list.indexOf(document.activeElement as HTMLButtonElement)
            let next: HTMLButtonElement | undefined
            if (e.key === 'ArrowDown') next = list[(i + 1) % list.length]
            else if (e.key === 'ArrowUp') next = list[(i - 1 + list.length) % list.length]
            else if (e.key === 'Home') next = list[0]
            else if (e.key === 'End') next = list[list.length - 1]
            else if (e.key === 'Escape') {
              e.preventDefault()
              e.stopPropagation() // the menu's Esc, not the preview pane's
              close()
              return
            } else if (e.key === 'Tab') {
              setOpen(false)
              return
            } else return
            e.preventDefault()
            next?.focus()
          }}
        >
          {ordered.map((item, index) => (
            <Fragment key={item.label}>
              {item.danger && index > 0 && !ordered[index - 1].danger && (
                <span className="menubtn-rule" role="separator" />
              )}
              <button
                type="button"
                role="menuitem"
                tabIndex={-1}
                className={`menubtn-item${item.danger ? ' is-danger' : ''}`}
                disabled={item.disabled}
                title={item.title}
                onClick={() => {
                  close()
                  item.onSelect()
                }}
              >
                {item.label}
              </button>
            </Fragment>
          ))}
        </div>
      )}
    </span>
  )
}

function menuEntries(menu: HTMLElement | null): HTMLButtonElement[] {
  return Array.from(menu?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]:not(:disabled)') ?? [])
}
