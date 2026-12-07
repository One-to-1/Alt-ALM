import { useEffect, useRef, useState } from 'react'
import type { GridRow, RelatedTab, RelatedTable, WriteResult } from '../api/client.ts'
import { ApiError, createLink, fetchGrid } from '../api/client.ts'
import { outcomeMessage } from './writeOutcome.ts'
import './LinkPicker.css'
import { InfoTip } from '../shell/InfoTip.tsx'
import { recordNoun } from '../shell/nouns.ts'

interface Props {
  project: string
  /** The open record's collection — the owner end of the link. */
  collection: string
  entityId: string
  tab: RelatedTab
  /** The table being linked into. Its `link` is what makes this component possible at all. */
  table: RelatedTable
  /**
   * Ids in `table.targetCollection` this record is already linked to.
   *
   * ⚠️ Not decoration. ALM refuses a duplicate link with an HTTP **500** (probe 38 — all three link
   * collections, three different messages). Our 5xx rule turns that into `unknown`, verification
   * then finds the row that was already there, and the user is told the write "appears to have
   * taken effect". Nothing is corrupted and no duplicate is created, but the app would be claiming
   * to have done something it did not do. Showing those rows as already linked avoids the question.
   */
  linkedIds: ReadonlySet<string>
  /** Called after a committed link, so the tab can re-read its rows. */
  onLinked: () => void
  onClose: () => void
}

/** How many candidates to show. A picker is for finding one record, not for browsing a module. */
const PAGE_SIZE = 25

type Status = 'idle' | 'loading' | 'ready' | 'error'

/**
 * Choosing the far end of a new link.
 *
 * <p>Searches the target module by name and links the row the user picks. It knows nothing about
 * coverage, traceability or defect links: the tab and table keys go back to the server, which
 * rebuilds the write shape from the same relation metadata it used to draw the tab.
 *
 * <p>⚠️ **Search is by name, and the name column is the only one offered.** ALM's own "Select
 * Tests"/"Select Requirements" dialogs are tree browsers over the whole module, which is a bigger
 * component than this slice. A flat name search finds a known record quickly and, unlike a tree,
 * cannot mislead about where a record sits. What it cannot do is help someone who does not know the
 * name — that is the honest limitation, and it is stated in the empty state rather than hidden.
 */
export function LinkPicker({
  project,
  collection,
  entityId,
  tab,
  table,
  linkedIds,
  onLinked,
  onClose,
}: Props) {
  const [term, setTerm] = useState('')
  const [status, setStatus] = useState<Status>('idle')
  const [rows, setRows] = useState<GridRow[]>([])
  const [error, setError] = useState<string | null>(null)
  const [result, setResult] = useState<WriteResult | null>(null)
  const [linking, setLinking] = useState<string | null>(null)
  const inputRef = useRef<HTMLInputElement>(null)

  useEffect(() => {
    inputRef.current?.focus()
  }, [])

  async function search(event: React.FormEvent) {
    event.preventDefault()
    setStatus('loading')
    setError(null)
    try {
      const response = await fetchGrid({
        collection: table.targetCollection,
        project,
        pageSize: PAGE_SIZE,
        start: 1,
        // An empty term lists the first page rather than refusing: on a small project that IS the
        // answer, and a picker that demands a search before showing anything hides an empty module.
        filters: term.trim() === '' ? {} : { name: term.trim() },
      })
      setRows(response.rows)
      setStatus('ready')
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'The search could not be run.')
      setStatus('error')
    }
  }

  async function link(targetId: string) {
    setLinking(targetId)
    setResult(null)
    const outcome = await createLink(project, collection, entityId, tab.key, table.key, targetId)
    setLinking(null)
    setResult(outcome)
    if (landed(outcome)) {
      onLinked()
    }
  }

  const message = result ? outcomeMessage(result) : null
  // ⚠️ Deliberately NOT `mayWriteAgain`, and the reason is that this component asks a different
  // question from the one that predicate answers.
  //
  // `mayWriteAgain` guards a form that repeats ONE write — a comment box, where the next press
  // re-sends what the last press may already have stored. Here every button is a different write to
  // a different record, so an outcome for test 21 says nothing about whether test 22 may be linked.
  // What must be withheld after an unresolved write is the row it was aimed at, and that is handled
  // by the tab re-reading and showing it as already linked.
  //
  // So the picker locks on exactly one thing: an outcome nobody can resolve. `verified` means the
  // BFF's identity query found the row, which is a KNOWN state — and on this deployment it is the
  // normal one, because ALM answers every coverage create with a 5xx and commits anyway (probes 38
  // and 39). Locking on it would make the picker single-use for its most common target.
  const canLink = result === null || result.kind !== 'unknown' || result.verified

  return (
    <div className="linkpicker" role="dialog" aria-label={`Link to ${table.label}`}>
      <div className="linkpicker-head">
        <h4 className="linkpicker-title">
          Link a {targetNoun(table)}{' '}
          <InfoTip label="linking">
            Creates a link in ALM between this record and the one you pick. Records that are already linked are
            marked. Removing a link later deletes only the link, never either record.
          </InfoTip>
        </h4>
        <button type="button" className="linkpicker-close" onClick={onClose} title="Close">
          ✕
        </button>
      </div>

      <form className="linkpicker-search" onSubmit={search}>
        <input
          ref={inputRef}
          type="search"
          value={term}
          onChange={(e) => setTerm(e.target.value)}
          placeholder={`Search ${recordNoun(table.targetCollection, true)} by name`}
          aria-label={`Search ${recordNoun(table.targetCollection, true)} by name`}
        />
        <button type="submit">Search</button>
      </form>

      {message && (
        <p className={`linkpicker-outcome linkpicker-outcome-${message.tone}`} role="status">
          <strong>{message.title}</strong> {message.body}
        </p>
      )}

      {status === 'loading' && <p className="linkpicker-note">Searching…</p>}

      {status === 'error' && (
        <p className="linkpicker-note linkpicker-error" role="alert">
          {error}
        </p>
      )}

      {status === 'ready' && rows.length === 0 && (
        <p className="linkpicker-note">
          Nothing matched. This searches names only — a record you cannot name here can still be
          opened in its own module.
        </p>
      )}

      {status === 'ready' && rows.length > 0 && (
        <ul className="linkpicker-results">
          {rows.map((row) => {
            const already = linkedIds.has(row.id)
            const name = row.values.name?.[0] ?? ''
            return (
              <li key={row.id} className="linkpicker-result">
                <span className="linkpicker-result-id">{row.id}</span>
                <span className="linkpicker-result-name" title={name}>
                  {name || <em>unnamed</em>}
                </span>
                {already ? (
                  // Not a disabled Link button: "already linked" is a fact about the record, not a
                  // temporarily unavailable action, and a greyed button reads as "try again later".
                  <span className="linkpicker-already">Already linked</span>
                ) : (
                  <button
                    type="button"
                    className="linkpicker-add"
                    disabled={!canLink || linking !== null}
                    onClick={() => void link(row.id)}
                  >
                    {linking === row.id ? 'Linking…' : 'Link'}
                  </button>
                )}
              </li>
            )
          })}
        </ul>
      )}
    </div>
  )
}

/**
 * Whether the link is now on the record — which is not the same as "this write created it".
 *
 * ⚠️ `verified` counts. Probe 39 found that a coverage create on this project answers HTTP 500 and
 * commits, every time, so `committed` alone would mean the tab never refreshed after a successful
 * link: the row would be in ALM, absent from the list on screen, and offered for linking again.
 * The user's question is "is it linked?", and a verified unknown answers it.
 */
function landed(result: WriteResult): boolean {
  return result.kind === 'committed' || (result.kind === 'unknown' && result.verified)
}

/**
 * A readable noun for the far end.
 *
 * From the entity name rather than the table's label: a label is a per-project caption for the
 * *relation* ("Test Coverage"), and "Link a Test Coverage" names the join table instead of the
 * record being chosen.
 */
function targetNoun(table: RelatedTable): string {
  return table.targetEntity.replace(/-/g, ' ')
}
