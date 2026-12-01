import { useEffect, useId, useMemo, useRef, useState } from 'react'
import type { GridColumn } from '../api/client.ts'
import { Close, FilterIcon } from '../shell/icons.tsx'
import type { GridView } from './viewState.ts'
import { forbiddenCharIn, parseView, serializeView } from './viewState.ts'
import './FilterPanel.css'

interface Props {
  collection: string
  /** The columns this project's entity has — the fields a filter may name. */
  columns: GridColumn[]
  view: GridView
  onChange: (next: GridView) => void
}

/**
 * The grid's Filter tab (#154) and Copy/Paste Filter Settings (#158).
 *
 * One condition per field, ANDed — what ALM's query grammar takes across fields (a cross-field OR is
 * a documented grammar limit, not something to emulate with several requests here). A value is a
 * literal, or a single word with `*` as a wildcard; the BFF quotes multi-word values so `Not Completed`
 * stays a value instead of becoming `NOT Completed` (probe 26).
 *
 * Memo fields are not offered: they are HTML documents, and an equality test against one matches
 * nothing a user would type.
 */
export function FilterPanel({ collection, columns, view, onChange }: Props) {
  const ids = useId()
  const [open, setOpen] = useState(false)
  const [field, setField] = useState('')
  const [value, setValue] = useState('')
  const [pasting, setPasting] = useState(false)
  const [pasteText, setPasteText] = useState('')
  const [note, setNote] = useState<{ tone: 'info' | 'error'; text: string } | null>(null)
  /** The copied text, shown when the clipboard refused it. */
  const [copyFallback, setCopyFallback] = useState<string | null>(null)
  const ref = useRef<HTMLDivElement>(null)

  // Close on outside click / Escape, as the column picker does.
  useEffect(() => {
    if (!open) return
    const onDown = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false)
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setOpen(false)
    }
    document.addEventListener('mousedown', onDown)
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('mousedown', onDown)
      document.removeEventListener('keydown', onKey)
    }
  }, [open])

  const filterable = useMemo(
    () =>
      columns
        .filter((c) => c.type !== 'MEMO')
        .sort((a, b) => (a.label || a.name).localeCompare(b.label || b.name)),
    [columns],
  )
  const labelOf = (name: string) => columns.find((c) => c.name === name)?.label || name
  const active = Object.entries(view.filters)
  const bad = forbiddenCharIn(value)
  const canAdd = field !== '' && value.trim() !== '' && !bad

  function add() {
    if (!canAdd) return
    onChange({ ...view, filters: { ...view.filters, [field]: value.trim() } })
    setValue('')
    setNote(null)
  }

  function remove(name: string) {
    const rest = { ...view.filters }
    delete rest[name]
    onChange({ ...view, filters: rest })
  }

  async function copy() {
    const text = serializeView(collection, view)
    setCopyFallback(null)
    try {
      await navigator.clipboard.writeText(text)
      setNote({ tone: 'info', text: 'Filter settings copied. Paste them into another Alt-ALM grid of the same module.' })
    } catch {
      // Clipboard writes need a secure context or a permission; the office server may be neither.
      // Show the text instead, selected, so Ctrl+C still works.
      setPasting(false)
      setNote(null)
      setCopyFallback(text)
    }
  }

  function applyPaste() {
    const result = parseView(pasteText, collection, columns.map((c) => c.name))
    if (!result.ok) {
      setNote({ tone: 'error', text: result.reason })
      return
    }
    onChange(result.view)
    setPasting(false)
    setPasteText('')
    setNote(
      result.dropped.length > 0
        ? {
            tone: 'info',
            text: `Applied. Left out ${result.dropped.join(', ')} — this project has no such field.`,
          }
        : null,
    )
  }

  return (
    <div className="filterpanel" ref={ref}>
      <button
        type="button"
        className="btn"
        aria-expanded={open}
        aria-haspopup="dialog"
        onClick={() => setOpen((o) => !o)}
      >
        <FilterIcon />
        Filter
        {active.length > 0 && <span className="filterpanel-count">{active.length}</span>}
      </button>

      {open && (
        <div className="filterpanel-panel" role="dialog" aria-label="Filter this grid">
          {active.length === 0 ? (
            <p className="filterpanel-empty">No field filters. Every condition you add must hold (AND).</p>
          ) : (
            <ul className="filterpanel-list" aria-label="Active filters">
              {active.map(([name, v]) => (
                <li key={name} className="filterpanel-item">
                  <span className="filterpanel-field" title={name}>
                    {labelOf(name)}
                  </span>
                  <code className="filterpanel-value">{v}</code>
                  <button
                    type="button"
                    className="filterpanel-remove"
                    onClick={() => remove(name)}
                    aria-label={`Remove the ${labelOf(name)} filter`}
                  >
                    <Close />
                  </button>
                </li>
              ))}
            </ul>
          )}

          <form
            className="filterpanel-add"
            aria-label="Add a filter"
            onSubmit={(e) => {
              e.preventDefault()
              add()
            }}
          >
            <label className="sr-only" htmlFor={`${ids}-field`}>
              Field
            </label>
            <select id={`${ids}-field`} value={field} onChange={(e) => setField(e.target.value)}>
              <option value="">Field…</option>
              {filterable.map((c) => (
                <option key={c.name} value={c.name}>
                  {c.label || c.name}
                </option>
              ))}
            </select>
            <label className="sr-only" htmlFor={`${ids}-value`}>
              Value
            </label>
            <input
              id={`${ids}-value`}
              value={value}
              placeholder="Value, or word*"
              onChange={(e) => setValue(e.target.value)}
              aria-invalid={bad ? true : undefined}
            />
            <button type="submit" className="btn" disabled={!canAdd}>
              Add
            </button>
          </form>
          {bad && (
            <p className="filterpanel-note filterpanel-note-error">
              ALM’s query language has no way to search for “{bad}”.
            </p>
          )}
          {field !== '' && view.filters[field] !== undefined && !bad && (
            <p className="filterpanel-note">Adding replaces the current {labelOf(field)} filter.</p>
          )}

          <div className="filterpanel-actions">
            <button type="button" className="btn" onClick={() => void copy()}>
              Copy settings
            </button>
            <button
              type="button"
              className="btn"
              aria-expanded={pasting}
              onClick={() => {
                setPasting((p) => !p)
                setNote(null)
              }}
            >
              Paste settings…
            </button>
            {active.length > 0 && (
              <button type="button" className="btn" onClick={() => onChange({ ...view, filters: {} })}>
                Clear all
              </button>
            )}
          </div>

          {pasting && (
            <div className="filterpanel-paste">
              <label htmlFor={`${ids}-paste`}>Paste copied filter settings</label>
              <textarea
                id={`${ids}-paste`}
                value={pasteText}
                onChange={(e) => setPasteText(e.target.value)}
                rows={3}
                autoFocus
              />
              <button type="button" className="btn" onClick={applyPaste} disabled={pasteText.trim() === ''}>
                Apply
              </button>
            </div>
          )}

          {copyFallback !== null && (
            <div className="filterpanel-paste">
              <label htmlFor={`${ids}-copy`}>The browser refused the clipboard — copy this text</label>
              <textarea
                id={`${ids}-copy`}
                value={copyFallback}
                readOnly
                rows={3}
                autoFocus
                onFocus={(e) => e.currentTarget.select()}
              />
            </div>
          )}

          {note && (
            <p
              className={`filterpanel-note${note.tone === 'error' ? ' filterpanel-note-error' : ''}`}
              role={note.tone === 'error' ? 'alert' : 'status'}
            >
              {note.text}
            </p>
          )}
        </div>
      )}
    </div>
  )
}
