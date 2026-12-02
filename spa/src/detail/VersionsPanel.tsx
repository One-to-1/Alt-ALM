import { useEffect, useState } from 'react'
import { fetchVersions, type RecordVersion } from '../api/client.ts'
import { EmptyState } from '../shell/EmptyState.tsx'

interface Props {
  project: string
  collection: string
  entityId: string
}

/**
 * A record's versions in a version-controlled project (P6, #174) - read-only, newest first.
 *
 * Shown only on a record that carries a `vc-status`: on a project without version control ALM answers every
 * versions call with a 500, so the tab is not offered there at all. Check-out and check-in are not offered
 * anywhere - the only version-controlled projects reachable are other teams' live ones, and an untested write
 * sequence on their records is not a feature. The note says so, so nobody hunts for the button.
 */
export function VersionsPanel({ project, collection, entityId }: Props) {
  const [versions, setVersions] = useState<RecordVersion[] | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    setVersions(null)
    setError(null)
    fetchVersions(project, collection, entityId)
      .then((v) => !cancelled && setVersions(v))
      .catch((e: unknown) => !cancelled && setError(e instanceof Error ? e.message : 'The versions could not be read.'))
    return () => {
      cancelled = true
    }
  }, [project, collection, entityId])

  if (error) return <p className="detail-note" role="alert">{error}</p>
  if (versions === null) return <p className="detail-note">Reading versions…</p>
  if (versions.length === 0) {
    return <EmptyState title="No versions yet">This record has not been checked in.</EmptyState>
  }
  return (
    <section className="related-section">
      <table className="related-table">
        <thead>
          <tr>
            <th scope="col">Version</th>
            <th scope="col">Checked in</th>
            <th scope="col">By</th>
            <th scope="col">Comments</th>
            <th scope="col">Status</th>
          </tr>
        </thead>
        <tbody>
          {versions.map((v, i) => (
            <tr key={`${v.number}-${i}`}>
              <td>{v.number || '—'}</td>
              <td>{[v.date, v.time].filter(Boolean).join(' ') || '—'}</td>
              <td>{v.user || '—'}</td>
              <td>{v.comments || '—'}</td>
              <td>{v.status ? v.status.replace(/_/g, ' ') : '—'}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <p className="detail-note">
        Read-only. Check out and check in are done in ALM: Alt-ALM has no version-controlled sandbox to test them
        against.
      </p>
    </section>
  )
}
