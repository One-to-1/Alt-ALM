import { useEffect, useId, useRef, useState, type ReactNode } from 'react'
import { Info } from './icons.tsx'
import './InfoTip.css'

interface Props {
  /** What the tip is about — becomes the button's name, "About <label>". */
  label: string
  /** The explanation. Short: two or three sentences, plain words. */
  children: ReactNode
  /** Which edge of the button the bubble lines up with. `end` near the right side of the screen. */
  align?: 'start' | 'end'
}

/**
 * A toggletip: an ⓘ button that shows a short explanation when clicked.
 *
 * ⚠️ The bubble is `aria-live`, deliberately NOT `role="status"`: a page carries one status message the
 * user is waiting for (a save, a paste), and a dozen idle tips claiming the same role bury it.
 *
 * Click, not hover, so it works on touch screens and with the keyboard, and the text stays up while it
 * is read. The bubble's text is injected into a live region only when opened, so a screen reader
 * announces it on demand instead of reading every tip on the page. Escape or a click elsewhere closes it.
 *
 * Use it for what a control does that its label cannot say — never for something the UI should state
 * outright (an error, a warning about lost data). Those belong on the page, visible without a click.
 */
export function InfoTip({ label, children, align = 'start' }: Props) {
  const [open, setOpen] = useState(false)
  const ref = useRef<HTMLSpanElement>(null)
  const id = useId()

  useEffect(() => {
    if (!open) return
    const onDown = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false)
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        // A tip inside a popover closes first, without closing the popover around it.
        e.stopPropagation()
        setOpen(false)
      }
    }
    document.addEventListener('mousedown', onDown)
    document.addEventListener('keydown', onKey, true)
    return () => {
      document.removeEventListener('mousedown', onDown)
      document.removeEventListener('keydown', onKey, true)
    }
  }, [open])

  return (
    <span className="infotip" ref={ref}>
      <button
        type="button"
        className="infotip-button"
        aria-label={`About ${label}`}
        aria-expanded={open}
        aria-controls={id}
        onClick={(e) => {
          // Inside a <label> or a form, a click must not also toggle a checkbox or submit.
          e.preventDefault()
          e.stopPropagation()
          setOpen((o) => !o)
        }}
      >
        <Info size={0.95} />
      </button>
      <span id={id} aria-live="polite" className={`infotip-bubble infotip-${align}${open ? ' infotip-open' : ''}`}>
        {open ? children : null}
      </span>
    </span>
  )
}
