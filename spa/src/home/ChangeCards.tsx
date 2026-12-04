import { useCallback, useEffect, useState } from 'react'
import type { HomeChange, HomeChanges, HomeMarker } from '../api/client.ts'
import { ApiError, fetchHomeChanges, fetchHomeMarker, fetchHomeRecent } from '../api/client.ts'
import { InfoTip } from '../shell/InfoTip.tsx'
import { CENSUS_LABELS } from './census.ts'
import { clearMarker, diff, loadMarker, saveMarker, type CollectionDiff } from './changes.ts'

const label = (c: string) => CENSUS_LABELS[c] ?? c

function errorText(err: unknown, fallback: string): string {
  return err instanceof ApiError ? (err.detail ?? err.message) : fallback
}

/**
 * Changes since a check (P7b #2): start a check, run an integration or a migration step, then see what was added,
 * changed and deleted in this project since. Live queries against ALM; the only thing kept is the marker (ids and
 * ALM timestamps), in this browser.
 */
export function ChangesCard({ project }: { project: string }) {
  const [marker, setMarker] = useState<HomeMarker | null>(() => loadMarker(project))
  const [unsaved, setUnsaved] = useState(false)
  const [busy, setBusy] = useState<'marking' | 'checking' | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [result, setResult] = useState<{ at: string; diffs: CollectionDiff[] } | null>(null)

  const start = async () => {
    setBusy('marking')
    setError(null)
    setResult(null)
    try {
      const m = await fetchHomeMarker(project)
      setUnsaved(!saveMarker(m))
      setMarker(m)
    } catch (err) {
      setError(errorText(err, 'The check could not be started.'))
    } finally {
      setBusy(null)
    }
  }

  const check = async () => {
    if (!marker) return
    setBusy('checking')
    setError(null)
    try {
      const fresh = await fetchHomeMarker(project)
      const now = new Map(fresh.collections.map((c) => [c.collection, c]))
      const diffs = await Promise.all(
        marker.collections.map(async (before) => {
          const after = now.get(before.collection) ?? { ...before, ids: [], error: 'not read this time' }
          let since: HomeChanges | null = null
          if (before.mark && before.tracksModified && !before.error) {
            try {
              since = await fetchHomeChanges(project, before.collection, before.mark)
            } catch (err) {
              return { ...diff(before, after, null), error: errorText(err, 'changes could not be read') }
            }
          }
          return diff(before, after, since)
        }),
      )
      setResult({ at: new Date().toISOString(), diffs })
    } catch (err) {
      setError(errorText(err, 'The check could not be run.'))
    } finally {
      setBusy(null)
    }
  }

  const reset = () => {
    clearMarker(project)
    setMarker(null)
    setResult(null)
  }

  const newest = marker?.collections.map((c) => c.mark).filter((m): m is string => !!m).sort().at(-1)

  return (
    <section className="home-card" aria-labelledby="changes-title">
      <div className="home-card-head">
        <h3 id="changes-title">
          Changes since a check{' '}
          <InfoTip label="Changes since a check">
            Start a check, run your integration or migration step, then press Check now: every record added, changed
            or deleted in this project since then, read live from ALM. Added and changed come from ALM’s own
            last-modified time; deleted is what was there at the start and is not now - ALM’s REST API cannot list
            deletions itself. Only ids and times are kept, in this browser.
          </InfoTip>
        </h3>
        <div className="home-card-actions">
          {marker ? (
            <>
              <button type="button" className="btn" onClick={check} disabled={busy !== null}>
                {busy === 'checking' ? 'Checking…' : 'Check now'}
              </button>
              <button type="button" className="btn btn-quiet" onClick={reset} disabled={busy !== null}>
                Start over
              </button>
            </>
          ) : (
            <button type="button" className="btn" onClick={start} disabled={busy !== null}>
              {busy === 'marking' ? 'Starting…' : 'Start a check'}
            </button>
          )}
        </div>
      </div>

      {error && (
        <p className="home-note home-note-error" role="alert">
          {error}
        </p>
      )}
      {unsaved && (
        <p className="home-note" role="status">
          This browser would not keep the check, so it lasts only until the page is reloaded.
        </p>
      )}
      {!marker && !busy && (
        <p className="home-muted home-foot">No check started for this project.</p>
      )}
      {marker && (
        <p className="home-muted home-foot">
          Started {new Date(marker.readAt).toLocaleString()}
          {newest ? ` · newest change then, in ALM’s clock: ${newest}` : ''}.
        </p>
      )}

      {result && <DiffTable diffs={result.diffs} />}
    </section>
  )
}

function DiffTable({ diffs }: { diffs: CollectionDiff[] }) {
  const moved = diffs.filter((d) => d.added.length || d.deleted.length || d.changed.length || d.error)
  if (moved.length === 0) {
    return (
      <p className="home-note" role="status">
        Nothing was added, changed or deleted since the check started.
        {diffs.some((d) => !d.tracksModified) ? ' (Traces cannot show edits - see below.)' : ''}
      </p>
    )
  }
  return (
    <div className="home-table-wrap">
      <table className="home-table home-diff">
        <thead>
          <tr>
            <th scope="col">Collection</th>
            <th scope="col">Added</th>
            <th scope="col">Changed</th>
            <th scope="col">Deleted</th>
            <th scope="col">Records</th>
          </tr>
        </thead>
        <tbody>
          {moved.map((d) => (
            <tr key={d.collection}>
              <th scope="row">{label(d.collection)}</th>
              {d.error ? (
                <td colSpan={4} className="home-cell-error">
                  {d.error}
                </td>
              ) : (
                <>
                  <td>{d.added.length || '—'}</td>
                  <td>
                    {d.tracksModified ? (d.changed.length || '—') : <span className="home-muted">not tracked</span>}
                    {d.capped && <span className="home-muted"> (first rows only)</span>}
                  </td>
                  <td>{d.deleted.length || '—'}</td>
                  <td className="home-ids">
                    <Ids title="Added" ids={d.added} names={d.names} />
                    <Ids title="Changed" ids={d.changed.map((c) => c.id ?? '')} names={d.names} />
                    <Ids title="Deleted" ids={d.deleted} names={d.names} />
                  </td>
                </>
              )}
            </tr>
          ))}
        </tbody>
      </table>
      {diffs.some((d) => !d.tracksModified) && (
        <p className="home-muted home-foot">
          {diffs
            .filter((d) => !d.tracksModified)
            .map((d) => label(d.collection))
            .join(', ')}
          : ALM keeps no last-modified time, so an edit to an existing one cannot be seen - only additions and
          deletions.
        </p>
      )}
    </div>
  )
}

function Ids({ title, ids, names }: { title: string; ids: string[]; names: Map<string, string> }) {
  if (ids.length === 0) return null
  const shown = ids.slice(0, 50)
  return (
    <details>
      <summary>
        {title} ({ids.length})
      </summary>
      <ul>
        {shown.map((id) => (
          <li key={id}>
            <span className="home-id">{id}</span> {names.get(id) ?? ''}
          </li>
        ))}
        {ids.length > shown.length && <li className="home-muted">…and {ids.length - shown.length} more</li>}
      </ul>
    </details>
  )
}

/** How many rows of each collection the feed asks for, and how many it shows merged. */
const PER_COLLECTION = 10
const SHOWN = 30
const WATCH_MS = 30_000

/**
 * Recent changes (P7b #3): the newest modifications across every module of this project, merged into one list -
 * watch an integration write. Times are ALM’s own (server time), shown as ALM gave them.
 */
export function RecentCard({ project }: { project: string }) {
  const [rows, setRows] = useState<(HomeChange & { collection: string })[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [watch, setWatch] = useState(false)
  const [readAt, setReadAt] = useState<Date | null>(null)

  const load = useCallback(async () => {
    try {
      const all = await fetchHomeRecent(project, PER_COLLECTION)
      const merged = all
        .flatMap((c) => c.rows.map((r) => ({ ...r, collection: c.collection })))
        .sort((a, b) => b.lastModified.localeCompare(a.lastModified))
        .slice(0, SHOWN)
      setRows(merged)
      setError(null)
      setReadAt(new Date())
    } catch (err) {
      setError(errorText(err, 'Recent changes could not be read.'))
    }
  }, [project])

  useEffect(() => {
    void load()
  }, [load])

  useEffect(() => {
    if (!watch) return
    const t = window.setInterval(() => void load(), WATCH_MS)
    return () => window.clearInterval(t)
  }, [watch, load])

  return (
    <section className="home-card" aria-labelledby="recent-title">
      <div className="home-card-head">
        <h3 id="recent-title">
          Recent changes{' '}
          <InfoTip label="Recent changes">
            The most recently modified records in this project, across every module, newest first - read live. Times
            are ALM’s own server time, as ALM reports them. Watch re-reads every 30 seconds while this page is open.
            Traces are missing: ALM keeps no modification time for them.
          </InfoTip>
        </h3>
        <div className="home-card-actions">
          <label className="home-watch">
            <input type="checkbox" checked={watch} onChange={(e) => setWatch(e.target.checked)} /> Watch
          </label>
          <button type="button" className="btn" onClick={() => void load()}>
            Refresh
          </button>
        </div>
      </div>
      {error && (
        <p className="home-note home-note-error" role="alert">
          {error}
        </p>
      )}
      {rows === null && !error && <p className="home-muted home-foot">Reading…</p>}
      {rows && rows.length === 0 && <p className="home-muted home-foot">Nothing in this project has a modification time.</p>}
      {rows && rows.length > 0 && (
        <div className="home-table-wrap">
          <table className="home-table home-feed">
            <thead>
              <tr>
                <th scope="col">Modified (ALM time)</th>
                <th scope="col">Module</th>
                <th scope="col">ID</th>
                <th scope="col">Name</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => (
                <tr key={`${r.collection}:${r.id}`}>
                  <td>{r.lastModified}</td>
                  <td>{label(r.collection)}</td>
                  <td>{r.id}</td>
                  <th scope="row">{r.name ?? <span className="home-muted">—</span>}</th>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {readAt && (
        <p className="home-muted home-foot" aria-live="polite">
          Read {readAt.toLocaleTimeString()}
          {watch ? ' · watching' : ''}.
        </p>
      )}
    </section>
  )
}
