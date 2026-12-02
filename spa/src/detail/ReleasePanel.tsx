import { useCallback, useEffect, useState } from 'react'
import type { GridRow, WriteResult } from '../api/client.ts'
import { ApiError, createRecord, fetchGrid } from '../api/client.ts'
import { EmptyState } from '../shell/EmptyState.tsx'
import { InfoTip } from '../shell/InfoTip.tsx'
import { releaseWindowProblem } from './releaseDates.ts'
import { outcomeMessage } from './writeOutcome.ts'
import './RunPanel.css'

/**
 * A release's plan (P3, #140-#142): its cycles, and adding a cycle or a milestone inside its window.
 *
 * Both are children of the RELEASE (`parent-id`), not of a folder, and both need `name`, `start-date` and
 * `end-date` (probe 43). The window is checked here first ({@link releaseWindowProblem}) because ALM refuses a
 * date outside it with a 500. ⚠️ Milestones have no read surface in REST (AlmCollections write-only), so they
 * can be added but not listed — the release's own "Count of milestone" field is the only trace, and this
 * panel says so rather than showing an empty list that would look like "none".
 */
export function ReleasePanel({
  project,
  entityId,
  values,
  writable,
  onChanged,
}: {
  project: string
  entityId: string
  values: Record<string, string[]>
  writable: boolean
  onChanged: () => void
}) {
  const [cycles, setCycles] = useState<GridRow[]>([])
  const [phase, setPhase] = useState<'loading' | 'ready' | 'error'>('loading')
  const releaseStart = values['start-date']?.[0] ?? ''
  const releaseEnd = values['end-date']?.[0] ?? ''
  const milestones = values['milestones-count']?.[0] ?? ''

  const load = useCallback(async () => {
    setPhase('loading')
    try {
      const g = await fetchGrid({
        collection: 'release-cycles',
        project,
        pageSize: 500,
        start: 1,
        sort: 'start-date',
        filters: { 'parent-id': entityId },
      })
      setCycles(g.rows)
      setPhase('ready')
    } catch {
      setPhase('error')
    }
  }, [project, entityId])

  useEffect(() => {
    void load()
  }, [load])

  return (
    <div className="run-panel">
      <div className="run-head">
        <h4>
          Release plan{' '}
          <InfoTip label="release plan">
            The cycles of this release, and adding a cycle or a milestone. Both must fall inside the release’s
            dates; a date on the release’s first or last day is allowed, as in ALM. Milestones cannot be listed —
            ALM’s REST API has no way to read them — so only their count shows.
          </InfoTip>
        </h4>
      </div>
      <p className="run-note">
        Release window: {releaseStart || '—'} to {releaseEnd || '—'}
        {milestones !== '' && <> · {milestones} {milestones === '1' ? 'milestone' : 'milestones'}</>}
      </p>

      {phase === 'loading' && <p className="run-note">Loading…</p>}
      {phase === 'error' && (
        <p className="run-note run-note-error" role="alert">
          Could not load this release’s cycles.
        </p>
      )}
      {phase === 'ready' && cycles.length === 0 && (
        <EmptyState size="inline" title="No cycles in this release yet" />
      )}
      {phase === 'ready' && cycles.length > 0 && (
        <table className="run-table">
          <thead>
            <tr>
              <th scope="col">Cycle</th>
              <th scope="col">Start</th>
              <th scope="col">End</th>
            </tr>
          </thead>
          <tbody>
            {cycles.map((c) => (
              <tr key={c.id}>
                <td>{one(c, 'name')}</td>
                <td className="run-muted">{one(c, 'start-date') || '—'}</td>
                <td className="run-muted">{one(c, 'end-date') || '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      {writable && (
        <PlanAdder
          project={project}
          releaseId={entityId}
          releaseStart={releaseStart}
          releaseEnd={releaseEnd}
          onAdded={() => {
            void load()
            onChanged()
          }}
        />
      )}
    </div>
  )
}

function PlanAdder({
  project,
  releaseId,
  releaseStart,
  releaseEnd,
  onAdded,
}: {
  project: string
  releaseId: string
  releaseStart: string
  releaseEnd: string
  onAdded: () => void
}) {
  const [kind, setKind] = useState<'release-cycles' | 'milestones'>('release-cycles')
  const [name, setName] = useState('')
  const [start, setStart] = useState(releaseStart)
  const [end, setEnd] = useState(releaseEnd)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState<{ tone: string; text: string } | null>(null)

  const problem = name.trim() === '' ? 'A name is required.' : releaseWindowProblem(start, end, releaseStart, releaseEnd)
  const noun = kind === 'release-cycles' ? 'cycle' : 'milestone'

  async function submit(event: React.FormEvent) {
    event.preventDefault()
    if (problem) return
    setBusy(true)
    setMessage(null)
    try {
      const result: WriteResult = await createRecord(project, kind, {
        name: name.trim(),
        'parent-id': releaseId,
        'start-date': start,
        'end-date': end,
      })
      if (result.kind === 'committed') {
        setMessage({ tone: 'success', text: `Added ${noun} ${name.trim()}.` })
        setName('')
      } else {
        const m = outcomeMessage(result)
        setMessage({ tone: m.tone, text: `${m.title}. ${m.body}` })
      }
      if (result.kind === 'committed' || result.kind === 'unknown') onAdded()
    } catch (err) {
      setMessage({ tone: 'error', text: err instanceof ApiError ? err.message : `The ${noun} was not added.` })
    }
    setBusy(false)
  }

  return (
    <form className="run-adder" aria-label="Add a cycle or milestone" onSubmit={(e) => void submit(e)}>
      <div className="run-adder-search">
        <select aria-label="What to add" value={kind} onChange={(e) => setKind(e.target.value as typeof kind)}>
          <option value="release-cycles">Cycle</option>
          <option value="milestones">Milestone</option>
        </select>
        <input aria-label="Name" placeholder="Name" value={name} onChange={(e) => setName(e.target.value)} />
      </div>
      <div className="run-adder-search">
        <label className="run-muted">
          {kind === 'milestones' ? 'Start tracking' : 'Start'}{' '}
          <input type="date" value={start} onChange={(e) => setStart(e.target.value)} />
        </label>
        <label className="run-muted">
          {kind === 'milestones' ? 'Due' : 'End'} <input type="date" value={end} onChange={(e) => setEnd(e.target.value)} />
        </label>
        <button type="submit" className="btn btn-primary" disabled={busy || problem !== null}>
          {busy ? 'Adding…' : `Add ${noun}`}
        </button>
      </div>
      {problem && name.trim() !== '' && (
        <p className="run-note run-note-warning" role="status">
          {problem}
        </p>
      )}
      {message && (
        <p className={`run-note run-note-${message.tone}`} role="status">
          {message.text}
        </p>
      )}
    </form>
  )
}

function one(row: GridRow, field: string): string {
  return row.values[field]?.[0] ?? ''
}
