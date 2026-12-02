import { useCallback, useEffect, useRef, useState } from 'react'
import type { GridRow, LinkTarget, WriteResult } from '../api/client.ts'
import { ApiError, addTestToSet, fetchGrid } from '../api/client.ts'
import { EmptyState } from '../shell/EmptyState.tsx'
import { InfoTip } from '../shell/InfoTip.tsx'
import { outcomeMessage } from './writeOutcome.ts'
import { StatusBadge } from './StatusBadge.tsx'
import './RunPanel.css'

/**
 * A test set's Execution Grid (P3, #68-#70): its test instances, and adding tests to it.
 *
 * Each added test becomes one test instance, one request each, so every test gets its own outcome. The
 * instance's type is derived by the BFF from the test's (InstanceService) — this panel never picks one.
 * Tests already in the set are shown as such and cannot be added again: whether ALM accepts a second
 * instance of the same test in one set over REST is UNVERIFIED, and a guess here would create rows.
 */
export function TestSetPanel({
  project,
  entityId,
  writable,
  onNavigate,
  onChanged,
}: {
  project: string
  entityId: string
  writable: boolean
  onNavigate: (target: LinkTarget) => void
  onChanged: () => void
}) {
  const [instances, setInstances] = useState<GridRow[]>([])
  const [phase, setPhase] = useState<'loading' | 'ready' | 'error'>('loading')
  const [adding, setAdding] = useState(false)

  const load = useCallback(async () => {
    setPhase('loading')
    try {
      const g = await fetchGrid({
        collection: 'test-instances',
        project,
        pageSize: 500,
        start: 1,
        sort: 'id',
        filters: { 'cycle-id': entityId },
      })
      setInstances(g.rows)
      setPhase('ready')
    } catch {
      setPhase('error')
    }
  }, [project, entityId])

  useEffect(() => {
    void load()
  }, [load])

  const inSet = new Set(instances.map((i) => one(i, 'test-id')))

  return (
    <div className="run-panel">
      <div className="run-head">
        <h4>
          Execution grid{' '}
          <InfoTip label="execution grid">
            The tests in this test set. Each one is a test instance: open it to run it step by step. Add tests puts
            more tests in the set; their type decides the instance type, as in ALM.
          </InfoTip>
        </h4>
        {writable && !adding && (
          <button type="button" className="btn btn-primary" onClick={() => setAdding(true)}>
            Add tests
          </button>
        )}
      </div>

      {adding && (
        <TestAdder
          project={project}
          testSetId={entityId}
          alreadyIn={inSet}
          onAdded={() => {
            void load()
            onChanged()
          }}
          onClose={() => setAdding(false)}
        />
      )}

      {phase === 'loading' && <p className="run-note">Loading…</p>}
      {phase === 'error' && (
        <p className="run-note run-note-error" role="alert">
          Could not load this test set’s instances.
        </p>
      )}
      {phase === 'ready' && instances.length === 0 && (
        <EmptyState size="inline" title="No tests in this set yet">
          <p>{writable ? 'Add tests to start running them here.' : 'Nothing has been added to it.'}</p>
        </EmptyState>
      )}
      {phase === 'ready' && instances.length > 0 && (
        <table className="run-table">
          <thead>
            <tr>
              <th scope="col">Test instance</th>
              <th scope="col">Status</th>
              <th scope="col">Last run</th>
            </tr>
          </thead>
          <tbody>
            {instances.map((i) => (
              <tr key={i.id}>
                <td>
                  <button
                    type="button"
                    className="run-link"
                    onClick={() =>
                      onNavigate({ entity: 'test-instance', collection: 'test-instances', id: i.id, name: one(i, 'name') })
                    }
                  >
                    {one(i, 'name') || `Instance ${i.id}`}
                  </button>
                </td>
                <td>
                  <StatusBadge status={one(i, 'status')} />
                </td>
                <td className="run-muted">{one(i, 'exec-date') || '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  )
}

function TestAdder({
  project,
  testSetId,
  alreadyIn,
  onAdded,
  onClose,
}: {
  project: string
  testSetId: string
  alreadyIn: ReadonlySet<string>
  onAdded: () => void
  onClose: () => void
}) {
  const [term, setTerm] = useState('')
  const [rows, setRows] = useState<GridRow[] | null>(null)
  const [busy, setBusy] = useState<string | null>(null)
  const [message, setMessage] = useState<{ tone: string; text: string } | null>(null)
  const [error, setError] = useState<string | null>(null)
  const input = useRef<HTMLInputElement>(null)

  useEffect(() => input.current?.focus(), [])

  async function search(event: React.FormEvent) {
    event.preventDefault()
    setError(null)
    try {
      const pattern = term.trim() === '' ? '*' : term.includes('*') ? term.trim() : `*${term.trim()}*`
      const g = await fetchGrid({ collection: 'tests', project, pageSize: 25, start: 1, sort: 'name', filters: { name: pattern } })
      setRows(g.rows)
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Search failed.')
    }
  }

  async function add(row: GridRow) {
    setBusy(row.id)
    setMessage(null)
    try {
      const result: WriteResult = await addTestToSet(project, testSetId, row.id)
      if (result.kind === 'committed') {
        setMessage({ tone: 'success', text: `Added ${one(row, 'name')}.` })
      } else {
        const m = outcomeMessage(result)
        setMessage({ tone: m.tone, text: `${m.title}. ${m.body}` })
      }
      if (result.kind === 'committed' || result.kind === 'unknown') onAdded()
    } catch (err) {
      setMessage({ tone: 'error', text: err instanceof ApiError ? err.message : 'The test was not added.' })
    }
    setBusy(null)
  }

  return (
    <div className="run-adder" role="region" aria-label="Add tests to this test set">
      <form className="run-adder-search" onSubmit={(e) => void search(e)}>
        <input
          ref={input}
          type="search"
          aria-label="Find tests by name"
          placeholder="Find tests by name"
          value={term}
          onChange={(e) => setTerm(e.target.value)}
          onKeyDown={(e) => e.key === 'Escape' && onClose()}
        />
        <button type="submit" className="btn">
          Search
        </button>
        <button type="button" className="btn" onClick={onClose}>
          Done
        </button>
      </form>
      {message && (
        <p className={`run-note run-note-${message.tone}`} role="status">
          {message.text}
        </p>
      )}
      {error && (
        <p className="run-note run-note-error" role="alert">
          {error}
        </p>
      )}
      {rows !== null && rows.length === 0 && <p className="run-note">No tests match.</p>}
      {rows !== null && rows.length > 0 && (
        <ul className="run-adder-list">
          {rows.map((r) => {
            const present = alreadyIn.has(r.id)
            return (
              <li key={r.id}>
                <span className="run-id">#{r.id}</span>
                <span className="run-adder-name">{one(r, 'name')}</span>
                <span className="run-muted">{one(r, 'subtype-id')}</span>
                {present ? (
                  <span className="run-muted">In this set</span>
                ) : (
                  <button type="button" className="btn" disabled={busy !== null} onClick={() => void add(r)}>
                    {busy === r.id ? 'Adding…' : 'Add'}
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

function one(row: GridRow, field: string): string {
  return row.values[field]?.[0] ?? ''
}
