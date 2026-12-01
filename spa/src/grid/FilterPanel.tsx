import { useEffect, useId, useMemo, useRef, useState } from 'react'
import type { CrossFilter, GridColumn } from '../api/client.ts'
import { fetchCrossFilters } from '../api/client.ts'
import { Close, FilterIcon } from '../shell/icons.tsx'
import type { GridView } from './viewState.ts'
import { forbiddenCharIn, parseView, serializeView } from './viewState.ts'
import './FilterPanel.css'
import { InfoTip } from '../shell/InfoTip.tsx'

interface Props {
  collection: string
  /** The columns this project's entity has — the fields a filter may name. */
  columns: GridColumn[]
  view: GridView
  onChange: (next: GridView) => void
  /** The project, for the "Related" fields (#155). Without it only this entity's own fields are offered. */
  project?: string | null
}

/** The suffix that turns one alias's conditions into an exclusion (api-ref 4.2, probe 45 d). */
const EXCLUDE = 'inclusive-filter'

/** `alias.field` → [alias, field]; null for an own field. */
function splitKey(key: string): [string, string] | null {
  const dot = key.indexOf('.')
  return dot < 0 ? null : [key.slice(0, dot), key.slice(dot + 1)]
}

/** How a related record is named in the picker: the far end's entity, and the alias when it differs. */
function relatedName(r: CrossFilter): string {
  return r.alias === r.targetEntity ? `Related ${r.targetEntity}` : `Related ${r.targetEntity} (${r.alias})`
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
 *
 * "Related" fields (#155) filter by a linked record — requirements by a covering test's name, say —
 * as `<alias>.<field>`. Every condition on one alias describes the SAME linked record, and "Exclude"
 * inverts that alias as a whole: records with no such link (probe 45 d). The aliases are loaded on
 * first open, per project; failing to load them leaves the own fields working.
 */
export function FilterPanel({ collection, columns, view, onChange, project }: Props) {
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
  const [exclude, setExclude] = useState(false)
  /** The loaded aliases, tagged with the project+collection they were loaded for. */
  const [related, setRelated] = useState<{ key: string; list: CrossFilter[] | null } | null>(null)
  const relatedKey = `${project ?? ''}|${collection}`
  const relatedLoaded = related?.key === relatedKey

  useEffect(() => {
    if (!open || !project || relatedLoaded) return
    let live = true
    fetchCrossFilters(project, collection).then(
      (list) => {
        if (live) setRelated({ key: relatedKey, list })
      },
      () => {
        if (live) setRelated({ key: relatedKey, list: null })
      },
    )
    return () => {
      live = false
    }
  }, [open, project, collection, relatedKey, relatedLoaded])

  const aliases = useMemo(() => (relatedLoaded && related?.list ? related.list : []), [related, relatedLoaded])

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
  const labelOf = (name: string) => {
    const split = splitKey(name)
    if (!split) return columns.find((c) => c.name === name)?.label || name
    const [alias, f] = split
    const r = aliases.find((a) => a.alias === alias)
    const who = r ? relatedName(r) : `Related ${alias}`
    if (f === EXCLUDE) return `${who}: exclude`
    return `${who} › ${r?.columns.find((c) => c.name === f)?.label || f}`
  }
  const active = Object.entries(view.filters)
  const bad = forbiddenCharIn(value)
  const canAdd = field !== '' && value.trim() !== '' && !bad
  const fieldAlias = splitKey(field)?.[0] ?? null

  function add() {
    if (!canAdd) return
    const filters = { ...view.filters, [field]: value.trim() }
    if (fieldAlias) {
      if (exclude) filters[`${fieldAlias}.${EXCLUDE}`] = 'false'
      else delete filters[`${fieldAlias}.${EXCLUDE}`]
    }
    onChange({ ...view, filters })
    setValue('')
    setNote(null)
  }

  function remove(name: string) {
    const rest = { ...view.filters }
    delete rest[name]
    // An exclusion with no condition left on its alias would ask ALM a question nobody posed.
    const alias = splitKey(name)?.[0]
    if (alias && !Object.keys(rest).some((k) => k.startsWith(`${alias}.`) && k !== `${alias}.${EXCLUDE}`)) {
      delete rest[`${alias}.${EXCLUDE}`]
    }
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
    const known = [
      ...columns.map((c) => c.name),
      ...aliases.flatMap((a) => [`${a.alias}.${EXCLUDE}`, ...a.columns.map((c) => `${a.alias}.${c.name}`)]),
    ]
    const result = parseView(pasteText, collection, known)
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
          <div className="filterpanel-head">
            <span className="filterpanel-title">Filters</span>
            <InfoTip label="filters" align="end">
              A record must match every condition. A value is matched exactly, or use * as a wildcard (Log*) or a
              comparison such as &gt;5. A value with spaces is matched as a whole phrase. “Related” fields filter by
              a linked record — for example, requirements by the name of a test that covers them.
            </InfoTip>
          </div>
          {active.length === 0 ? (
            <p className="filterpanel-empty">No field filters. Every condition you add must hold (AND).</p>
          ) : (
            <ul className="filterpanel-list" aria-label="Active filters">
              {active.map(([name, v]) => (
                <li key={name} className="filterpanel-item">
                  <span className="filterpanel-field" title={name}>
                    {labelOf(name)}
                  </span>
                  <code className="filterpanel-value">{splitKey(name)?.[1] === EXCLUDE ? 'no such link' : v}</code>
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
            <select id={`${ids}-field`} value={field} onChange={(e) => {
                const next = e.target.value
                setField(next)
                // The checkbox shows whether this alias is already excluded; adding keeps it in step.
                const alias = splitKey(next)?.[0]
                setExclude(alias ? view.filters[`${alias}.${EXCLUDE}`] === 'false' : false)
              }}
            >
              <option value="">Field…</option>
              {aliases.length === 0 ? (
                filterable.map((c) => (
                  <option key={c.name} value={c.name}>
                    {c.label || c.name}
                  </option>
                ))
              ) : (
                <optgroup label="This record">
                  {filterable.map((c) => (
                    <option key={c.name} value={c.name}>
                      {c.label || c.name}
                    </option>
                  ))}
                </optgroup>
              )}
              {aliases.map((a) => (
                <optgroup key={a.alias} label={relatedName(a)}>
                  {a.columns
                    .filter((c) => c.type !== 'MEMO')
                    .sort((x, y) => (x.label || x.name).localeCompare(y.label || y.name))
                    .map((c) => (
                      <option key={c.name} value={`${a.alias}.${c.name}`}>
                        {c.label || c.name}
                      </option>
                    ))}
                </optgroup>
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
          {fieldAlias && (
            <label className="filterpanel-exclude">
              <input type="checkbox" checked={exclude} onChange={(e) => setExclude(e.target.checked)} />
              <span>
                Exclude — show records with no linked{' '}
                {aliases.find((a) => a.alias === fieldAlias)?.targetEntity ?? fieldAlias} matching the{' '}
                {fieldAlias} conditions
              </span>
            </label>
          )}
          {relatedLoaded && related?.list === null && (
            <p className="filterpanel-note">Related fields could not be loaded; this record’s own fields still work.</p>
          )}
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
            <InfoTip label="copying filter settings" align="end">
              Copy puts these filters and the sort on the clipboard as text. Paste them into the same module in
              another project or browser; any field that project does not have is left out, and named.
            </InfoTip>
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
