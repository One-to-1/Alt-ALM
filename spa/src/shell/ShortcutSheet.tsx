import { useEffect, useRef } from 'react'
import { Close } from './icons.tsx'
import './ShortcutSheet.css'

/**
 * The keyboard shortcuts, on "?" (critique 2026-12-04: the keyboard model existed only in the code). One list, the
 * same one the handlers in App and rowKeys.ts implement - change a key there, change it here.
 */
const GROUPS: { title: string; keys: [string[], string][] }[] = [
  {
    title: 'Anywhere',
    keys: [
      [['F6'], 'Next pane: menu, records, preview'],
      [['Shift', 'F6'], 'Previous pane'],
      [['/'], 'Filter by name'],
      [['?'], 'This list'],
    ],
  },
  {
    title: 'Records',
    keys: [
      [['↑', '↓'], 'Previous / next record'],
      [['Page Up', 'Page Down'], 'Ten records up / down'],
      [['Home', 'End'], 'First / last record'],
      [['Enter'], 'Open the record in the preview'],
      [['→', '←'], 'Expand / collapse a folder (tree)'],
    ],
  },
  {
    title: 'Running a test (on a step)',
    keys: [
      [['↑', '↓'], 'Previous / next step'],
      [['P', 'F', 'B', 'N'], 'Passed / Failed / Blocked / N/A, then the next step'],
      [['Ctrl', 'Alt', 'P'], 'Passed - ALM’s own key; Ctrl+Alt+F for Failed. Works while typing the result'],
      [['A'], 'Type the actual result'],
    ],
  },
  {
    title: 'Preview and menu',
    keys: [
      [['Esc'], 'Back to the records'],
      [['Shift', 'Enter'], 'Pin or unpin (on the Menu or Preview button)'],
    ],
  },
]

export function ShortcutSheet({ onClose }: { onClose: () => void }) {
  const closeRef = useRef<HTMLButtonElement | null>(null)
  useEffect(() => {
    const back = document.activeElement instanceof HTMLElement ? document.activeElement : null
    closeRef.current?.focus()
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault()
        e.stopPropagation()
        onClose()
      } else if (e.key === 'Tab') {
        // Modal: the close button is the sheet's only control, so focus stays on it.
        e.preventDefault()
        closeRef.current?.focus()
      }
    }
    document.addEventListener('keydown', onKey, true)
    return () => {
      document.removeEventListener('keydown', onKey, true)
      back?.focus()
    }
  }, [onClose])

  return (
    <div className="shortcuts-scrim" data-pane-popup onPointerDown={(e) => e.target === e.currentTarget && onClose()}>
      <div className="shortcuts" role="dialog" aria-modal="true" aria-labelledby="shortcuts-title">
        <div className="shortcuts-head">
          <h2 id="shortcuts-title">Keyboard shortcuts</h2>
          <button ref={closeRef} type="button" className="btn btn-quiet" onClick={onClose} aria-label="Close">
            <Close />
          </button>
        </div>
        {GROUPS.map((g) => (
          <section key={g.title} className="shortcuts-group">
            <h3>{g.title}</h3>
            <dl>
              {g.keys.map(([keys, what]) => (
                <div key={what} className="shortcuts-row">
                  <dt>
                    {keys.map((k) => (
                      <kbd key={k}>{k}</kbd>
                    ))}
                  </dt>
                  <dd>{what}</dd>
                </div>
              ))}
            </dl>
          </section>
        ))}
      </div>
    </div>
  )
}
