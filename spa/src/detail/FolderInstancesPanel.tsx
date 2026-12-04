import { useEffect, useMemo, useState } from 'react'
import type { FolderInstances, LinkTarget } from '../api/client.ts'
import { ApiError, fetchFolderInstances } from '../api/client.ts'
import { EmptyState } from '../shell/EmptyState.tsx'
import { InfoTip } from '../shell/InfoTip.tsx'
import { StatusBadge } from './StatusBadge.tsx'
import './RunPanel.css'

/**
 * A Test Lab folder's test instances: every instance in every test set under it, sub-folders included (user,
 * 2026-12-04). Read-only; each instance and each test set opens as itself. The status counts on top double as a
 * filter, so "what failed anywhere under Regression" is one click.
 */
export function FolderInstancesPanel({
  project,
  folderId,
  onNavigate,
}: {
  project: string
  folderId: string
  onNavigate: (target: LinkTarget) => void
}) {
  const [data, setData] = useState<FolderInstances | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [status, setStatus] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchFolderInstances(project, folderId)
      .then((d) => !cancelled && setData(d))
      .catch((err: unknown) => {
        if (!cancelled) setError(err instanceof ApiError ? (err.detail ?? err.message) : 'Could not load the instances.')
      })
    return () => {
      cancelled = true
    }
  }, [project, folderId])

  const setNames = useMemo(() => new Map((data?.testSets ?? []).map((s) => [s.id, s.name])), [data])
  const counts = useMemo(() => {
    const m = new Map<string, number>()
    for (const i of data?.instances ?? []) m.set(i.status || 'No Run', (m.get(i.status || 'No Run') ?? 0) + 1)
    return [...m.entries()].sort((a, b) => b[1] - a[1])
  }, [data])
  const shown = (data?.instances ?? []).filter((i) => status === null || (i.status || 'No Run') === status)

  return (
    <div className="run-panel">
      <div className="run-head">
        <h4>
          Test instances{' '}
          <InfoTip label="test instances in this folder">
            Every test instance in every test set under this folder, sub-folders included, grouped by test set. Click
            a status to show only those. Open an instance to run it, or its test set to add tests.
          </InfoTip>
        </h4>
      </div>

      {!data && !error && <p className="run-note">Loading…</p>}
      {error && (
        <p className="run-note run-note-error" role="alert">
          {error}
        </p>
      )}

      {data && (
        <>
          <p className="run-note" role="status">
            {data.instances.length.toLocaleString()} {data.instances.length === 1 ? 'instance' : 'instances'} in{' '}
            {data.testSets.length} {data.testSets.length === 1 ? 'test set' : 'test sets'}
            {data.folders > 1 ? `, across ${data.folders} folders` : ''}.
            {data.truncated && ' Only the first part is shown - open a sub-folder to see the rest.'}
          </p>

          {counts.length > 1 && (
            <div className="run-filter" role="group" aria-label="Show instances by status">
              <button
                type="button"
                className={`run-chip${status === null ? ' is-active' : ''}`}
                aria-pressed={status === null}
                onClick={() => setStatus(null)}
              >
                All <span className="run-muted">{data.instances.length}</span>
              </button>
              {counts.map(([s, n]) => (
                <button
                  key={s}
                  type="button"
                  className={`run-chip${status === s ? ' is-active' : ''}`}
                  aria-pressed={status === s}
                  onClick={() => setStatus(status === s ? null : s)}
                >
                  <StatusBadge status={s} /> <span className="run-muted">{n}</span>
                </button>
              ))}
            </div>
          )}

          {data.instances.length === 0 ? (
            <EmptyState size="inline" title={data.testSets.length ? 'No tests in these sets yet' : 'No test sets here'}>
              <p>
                {data.testSets.length
                  ? 'Open a test set and add tests to it.'
                  : 'Create a test set in this folder or one of its sub-folders.'}
              </p>
            </EmptyState>
          ) : (
            <table className="run-table">
              <thead>
                <tr>
                  <th scope="col">Test instance</th>
                  <th scope="col">Test set</th>
                  <th scope="col">Status</th>
                  <th scope="col">Last run</th>
                </tr>
              </thead>
              <tbody>
                {shown.map((i) => (
                  <tr key={i.id}>
                    <td>
                      <button
                        type="button"
                        className="run-link"
                        onClick={() =>
                          onNavigate({ entity: 'test-instance', collection: 'test-instances', id: i.id, name: i.name })
                        }
                      >
                        {i.name || `Instance ${i.id}`}
                      </button>
                    </td>
                    <td>
                      <button
                        type="button"
                        className="run-link"
                        onClick={() =>
                          onNavigate({
                            entity: 'test-set',
                            collection: 'test-sets',
                            id: i.testSetId,
                            name: setNames.get(i.testSetId) ?? '',
                          })
                        }
                      >
                        {setNames.get(i.testSetId) || `Test set ${i.testSetId}`}
                      </button>
                    </td>
                    <td>
                      <StatusBadge status={i.status} />
                    </td>
                    <td className="run-muted">{i.execDate || '—'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </>
      )}
    </div>
  )
}
